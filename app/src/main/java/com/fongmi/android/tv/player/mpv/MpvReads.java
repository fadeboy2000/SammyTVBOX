package com.fongmi.android.tv.player.mpv;

import android.os.Looper;
import android.os.SystemClock;

import androidx.annotation.Keep;
import androidx.annotation.Nullable;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.player.PlayStats;

import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

import is.xyz.mpv.MPVLib;

/**
 * MPV 屬性讀取的中繼站（2026-12-30，issue 13：小米盒子 5 Max 壓測有 5 次「沒有回應」，
 * 堆疊都停在主執行緒等 MPV 核心回答屬性：3 次是音效支援 audio-out-params/format，2 次是停止播放前的 idle-active）。
 *
 * <p>MPV 的讀取要等核心忙完手上的事才會回答；核心正在開檔、換音訊輸出或收檔時可能要好幾秒，
 * 超過 5 秒系統就判定程式沒有回應。原則：<b>開始載入影片之後，主執行緒一律不等核心</b>，只看這裡記下的最後一次值。</p>
 *
 * <ul>
 *   <li>編譯時 {@code PatchMpvAarTask} 把 {@code MpvClient} 裡的 {@code MPVLib.getPropertyXxx} 改成呼叫這裡
 *       （播放器套件只有編譯好的檔案，沒有原始碼）；改不到會直接編譯失敗。</li>
 *   <li>其他執行緒（MPV 自己的事件執行緒）照舊直接讀，順便更新記下的值。</li>
 *   <li>音訊與畫面輸出改變時，在 MPV 的事件執行緒先讀好，再輪到播放器套件通知主執行緒，所以主執行緒看到的是新值。</li>
 *   <li>換片（START_FILE）時清掉上一部的值，不會拿舊片的結果用在新片上；還沒有值就回傳 null，播放器套件本來就會處理。</li>
 *   <li>{@code idle-active} 固定回傳 null：播放器套件會改用自己記錄的播放狀態決定要不要送停止命令，不必問核心。</li>
 * </ul>
 *
 * <p>也在這裡看連線問題（2026-12-30 實機壓力測試在模擬器上抓到的）：伺服器回 503 時，MPV 的 HLS 會一段接一段跳過，
 * 每段只花幾毫秒，十幾秒就把整部片跳完，看起來像「播完了」，還會自動跳下一集。所以連續跳過好幾段、
 * 而且位置真的往前跳或直接到結尾時，回報成斷線並附上跳過之前的位置，由播放頁回到那裡重新連線。
 * 單獨缺一兩段、或伺服器明確說沒有這段（404）照舊跳過。</p>
 */
@Keep
public final class MpvReads {

    private static final String AUDIO_FORMAT = "audio-out-params/format";
    private static final String AUDIO_CHANNELS = "audio-params/channel-count";
    private static final String VIDEO_OUTPUT = "current-vo";
    private static final String POSITION = "time-pos";
    private static final String STARTUP = "vo";
    /** 字幕樣式的原始值：播放中關掉自訂樣式時，播放器套件要拿它還原。剛啟動、核心閒著時一次讀好。 */
    private static final String[] SUBTITLES = {"sub-pos", "sub-scale", "sub-scale-signs", "sub-color", "sub-back-color", "sub-border-style", "sub-outline-color", "sub-outline-size", "sub-shadow-offset", "sub-ass-override", "secondary-sub-pos", "secondary-sub-ass-override"};
    private static final Map<String, String> subtitles = new ConcurrentHashMap<>();

    /** 這一次啟動的 MPV 已經開始載入影片：主執行緒只能看記下的值。 */
    private static volatile boolean cached;
    @Nullable
    private static volatile String audioFormat;
    @Nullable
    private static volatile Integer audioChannels;
    @Nullable
    private static volatile String videoOutput;
    @Nullable
    private static volatile Double position;
    /** 畫面輸出換了（主執行緒收到通知後重新套用畫質設定）。 */
    @Nullable
    private static volatile Runnable videoOutputListener;

    private static final java.util.regex.Pattern HTTP_ERROR = java.util.regex.Pattern.compile("HTTP error (\\d{3})");
    /** 連續跳過幾段才算斷線。 */
    private static final int LOST_SEGMENTS = 3;
    /** 位置一次往前跳超過幾秒算是少了內容（正常播放時位置每次只前進一點點）。 */
    private static final double GAP_SECONDS = 1.5;
    /** 一共少了幾秒才算真的跳過一大段。 */
    private static final double LOST_SECONDS = 15;
    @Nullable
    private static volatile java.util.function.LongConsumer lostListener;
    private static volatile boolean trouble;

    static void setLostListener(java.util.function.LongConsumer listener) {
        lostListener = listener;
    }

    static void clearLostListener(java.util.function.LongConsumer listener) {
        if (lostListener == listener) lostListener = null;
    }

    static boolean hadNetworkTrouble() {
        return trouble;
    }

    static {
        // 比播放器套件自己的觀察者早註冊，同一個事件先到這裡
        Observer observer = new Observer();
        MPVLib.addObserver(observer);
        MPVLib.addLogObserver(observer);
    }

    private MpvReads() {
    }

    static void setVideoOutputListener(@Nullable Runnable listener) {
        videoOutputListener = listener;
    }

    static void clearVideoOutputListener(Runnable listener) {
        if (videoOutputListener == listener) videoOutputListener = null;
    }

    // ---- 播放器套件呼叫的入口（名稱與參數要和 MPVLib 一樣） -------------------------------------

    @Nullable
    public static Integer getPropertyInt(String name) {
        if (waitForbidden()) return AUDIO_CHANNELS.equals(name) ? audioChannels : null;
        Integer value = MPVLib.getPropertyInt(name);
        if (AUDIO_CHANNELS.equals(name)) audioChannels = value;
        return value;
    }

    @Nullable
    public static Boolean getPropertyBoolean(String name) {
        return waitForbidden() ? null : MPVLib.getPropertyBoolean(name);
    }

    @Nullable
    public static String getPropertyString(String name) {
        if (!waitForbidden()) {
            if (STARTUP.equals(name) && !cached) readSubtitles();
            return MPVLib.getPropertyString(name);
        }
        if (AUDIO_FORMAT.equals(name)) return audioFormat;
        if (VIDEO_OUTPUT.equals(name)) return videoOutput;
        return subtitles.get(name);
    }

    @Nullable
    public static Double getPropertyDouble(String name) {
        if (waitForbidden()) return POSITION.equals(name) ? position : number(subtitles.get(name));
        Double value = MPVLib.getPropertyDouble(name);
        if (POSITION.equals(name)) position = value;
        return value;
    }

    @Nullable
    public static byte[] getPropertyByteArray(String name) {
        return waitForbidden() ? null : MPVLib.getPropertyByteArray(name);
    }

    private static void readSubtitles() {
        subtitles.clear();
        for (String name : SUBTITLES) {
            String value = MPVLib.getPropertyString(name);
            if (value != null) subtitles.put(name, value);
        }
    }

    @Nullable
    private static Double number(@Nullable String value) {
        try {
            return value == null ? null : Double.valueOf(value);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** 剛啟動、還沒載入影片時核心是閒著的，主執行緒可以直接讀（啟動時要讀 vo、hwdec）。 */
    private static boolean waitForbidden() {
        return cached && Looper.myLooper() == Looper.getMainLooper();
    }

    private static final class Observer implements MPVLib.EventObserver, MPVLib.LogObserver {

        private long statsAt;
        // 以下只在 MPV 的事件執行緒讀寫
        /** 目前應該播到的位置（秒）；拖動時是目標位置。 */
        @Nullable
        private Double expected;
        private boolean seeking;
        private boolean missing;
        private int skipped;
        /** 第一次少了內容的位置、到目前為止少了幾秒、最後一次少了內容之後的位置。 */
        private double lostFrom;
        private double lostTotal;
        private double lostEnd;

        @Override
        public void logMessage(String prefix, int level, String text) {
            if (text == null) return;
            if (text.contains("failed too many times, skipping")) {
                if (!missing) skipped++;
                return;
            }
            boolean curl = "curl".equals(prefix);
            if (!curl) return;
            java.util.regex.Matcher matcher = HTTP_ERROR.matcher(text);
            if (matcher.find()) {
                int code = Integer.parseInt(matcher.group(1));
                missing = code < 500 && code != 408 && code != 425 && code != 429;
                trouble |= !missing;
            } else if (text.contains("transfer failed") && !text.contains("Failed writing received data")) {
                // 一段只收到一部分：後半段會被跳過
                missing = false;
                trouble = true;
                if (text.contains("partial file")) skipped++;
            }
        }

        private void track(double value) {
            Double before = expected;
            expected = value;
            if (seeking || before == null) return;
            if (value - before < GAP_SECONDS) {
                // 順順播了一分鐘：前面少的那一點不再計較
                if (lostTotal > 0 && value - lostEnd > 60) forget();
                return;
            }
            if (lostTotal == 0) lostFrom = before;
            lostTotal += value - before;
            lostEnd = value;
            if (lostTotal < LOST_SECONDS) return;
            if (skipped >= LOST_SEGMENTS) lost(lostFrom);
            else forget();
        }

        private void forget() {
            skipped = 0;
            lostTotal = 0;
        }

        private void lost(double seconds) {
            forget();
            java.util.function.LongConsumer listener = lostListener;
            if (listener != null) App.post(() -> {
                if (lostListener == listener) listener.accept(Math.round(seconds * 1000));
            });
        }

        @Override
        public void event(int id) {
            switch (id) {
                case MPVLib.MpvEvent.MPV_EVENT_START_FILE -> {
                    clear();
                    cached = true;
                    expected = null;
                    seeking = false;
                    missing = false;
                    trouble = false;
                    forget();
                }
                case MPVLib.MpvEvent.MPV_EVENT_SHUTDOWN -> {
                    clear();
                    videoOutput = null;
                    cached = false;
                }
                case MPVLib.MpvEvent.MPV_EVENT_SEEK -> {
                    seeking = true;
                    expected = null;
                    lostTotal = 0;
                }
                case MPVLib.MpvEvent.MPV_EVENT_AUDIO_RECONFIG -> {
                    audioChannels = MPVLib.getPropertyInt(AUDIO_CHANNELS);
                    audioFormat = MPVLib.getPropertyString(AUDIO_FORMAT);
                }
                case MPVLib.MpvEvent.MPV_EVENT_VIDEO_RECONFIG, MPVLib.MpvEvent.MPV_EVENT_FILE_LOADED, MPVLib.MpvEvent.MPV_EVENT_PLAYBACK_RESTART -> {
                    readVideoOutput();
                    if (id == MPVLib.MpvEvent.MPV_EVENT_PLAYBACK_RESTART) {
                        seeking = false;
                        PlayStats.firstFrame();
                        readStats(true);
                    }
                }
            }
        }

        private void readVideoOutput() {
            String value = MPVLib.getPropertyString(VIDEO_OUTPUT);
            if (Objects.equals(value, videoOutput)) return;
            videoOutput = value;
            Runnable listener = videoOutputListener;
            if (listener != null) App.post(listener);
        }

        /** 實機壓力測試時才讀，在 MPV 自己的事件執行緒，最多每 5 秒一次。 */
        private void readStats(boolean now) {
            if (!PlayStats.enabled) return;
            long time = SystemClock.elapsedRealtime();
            if (!now && time - statsAt < 5000) return;
            statsAt = time;
            String hwdec = MPVLib.getPropertyString("hwdec-current");
            PlayStats.decoder = hwdec == null || hwdec.isEmpty() || "no".equals(hwdec) ? "MPV 軟解" : "MPV " + hwdec;
            Integer output = MPVLib.getPropertyInt("frame-drop-count");
            Integer decoder = MPVLib.getPropertyInt("decoder-frame-drop-count");
            PlayStats.dropped = (output == null ? 0 : output) + (decoder == null ? 0 : decoder);
            Double sync = MPVLib.getPropertyDouble("avsync");
            PlayStats.avMs = sync == null ? null : Math.round(sync * 1000);
        }

        private void clear() {
            audioFormat = null;
            audioChannels = null;
            position = null;
        }

        @Override
        public void eventProperty(String name) {
        }

        @Override
        public void eventProperty(String name, long value) {
        }

        @Override
        public void eventProperty(String name, boolean value) {
        }

        @Override
        public void eventProperty(String name, String value) {
        }

        @Override
        public void eventProperty(String name, double value) {
            if (!POSITION.equals(name)) return;
            position = value;
            track(value);
            readStats(false);
        }

        @Override
        public void eventEndFile(int reason, int error, @Nullable String message) {
            // reason 0 = 播到結尾
            if (reason == 0 && expected != null && skipped >= LOST_SEGMENTS) lost(lostTotal > 0 ? lostFrom : expected);
        }
    }
}
