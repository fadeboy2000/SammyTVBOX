package com.fongmi.android.tv.api.source;

import android.app.Activity;
import android.app.ActivityManager;
import android.app.ApplicationExitInfo;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.media.MediaCodecInfo;
import android.media.MediaCodecList;
import android.os.Build;
import android.os.Debug;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.PowerManager;
import android.os.Process;
import android.os.SystemClock;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Display;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.PixelCopy;
import android.view.SurfaceView;
import android.view.TextureView;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.FrameLayout;
import android.widget.TextView;

import androidx.core.content.ContextCompat;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.BuildConfig;
import com.fongmi.android.tv.R;
import com.fongmi.android.tv.api.SiteApi;
import com.fongmi.android.tv.api.config.VodConfig;
import com.fongmi.android.tv.api.remote.SpiderRemote;
import com.fongmi.android.tv.bean.Config;
import com.fongmi.android.tv.bean.History;
import com.fongmi.android.tv.bean.Result;
import com.fongmi.android.tv.bean.Site;
import com.fongmi.android.tv.db.AppDatabase;
import com.fongmi.android.tv.event.RefreshEvent;
import com.fongmi.android.tv.impl.Callback;
import com.fongmi.android.tv.player.PlayStats;
import com.fongmi.android.tv.player.PlayerManager;
import com.fongmi.android.tv.player.mpv.MpvPlayerEngine;
import com.fongmi.android.tv.server.Server;
import com.fongmi.android.tv.server.process.StressMedia;
import com.fongmi.android.tv.server.process.StressMedia.Fault;
import com.fongmi.android.tv.service.PlaybackService;
import com.fongmi.android.tv.setting.DecodeSetting;
import com.fongmi.android.tv.setting.PlayerSetting;
import com.fongmi.android.tv.utils.MemoryWatch;
import com.fongmi.android.tv.utils.OpenPages;
import com.fongmi.android.tv.utils.RemoteKey;
import com.fongmi.android.tv.utils.ResUtil;
import com.fongmi.android.tv.utils.problem.ErrorCode;
import com.fongmi.android.tv.utils.problem.ProblemLog;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.TreeMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 實機壓力測試（設定 → 實機壓力測試；2026-12-30 Mina：自主測試拆成「站點連線測試」與「實機壓力測試」，
 * 後者照 issue 13 的建議）。
 *
 * <p>模擬器測不到的東西在這裡測：硬體解碼、4K／HDR、反覆進出播放頁、切換播放器與解碼、斷線與 503 後能不能自己接回來、
 * 切換站點與倉口、長時間播放的記憶體、待機喚醒。</p>
 *
 * <p>原則（都來自 issue 13）：</p>
 * <ul>
 *   <li>高頻率的動作只對程式自己的試片（{@link StressMedia}）做，不打第三方站點；站點與倉口只做低頻率的切換。</li>
 *   <li>「有在播」要同時看到播放位置持續前進；拿得到畫面時再確認畫面真的在變。標籤變了不算。</li>
 *   <li>沒有東西可以測、故障沒有真的碰到、裝置不支援 ⇒「未驗證」，不能算通過。</li>
 *   <li>結束（含按鍵停止、程式中途被關掉）一定還原使用者的播放器、解碼、倉口、首頁站點與觀看紀錄。</li>
 * </ul>
 */
public final class DeviceStress {

    /** 測試份量：進出次數、切換次數、每種故障輪數、站點數、倉口數、長時間播放（分鐘）、組合播放（秒）。 */
    public enum Plan {
        SHORT(15, 16, 1, 5, 2, 4, 25),
        STANDARD(50, 50, 2, 20, 5, 45, 60),
        LONG(50, 50, 3, 50, 10, 480, 120),
        STANDBY(0, 0, 0, 0, 0, 0, 0),
        /** 只給模擬器驗證用，畫面上不會出現。 */
        CI(6, 8, 1, 2, 1, 2, 15);

        final int opens, switches, faults, sites, depots, minutes, seconds;

        Plan(int opens, int switches, int faults, int sites, int depots, int minutes, int seconds) {
            this.opens = opens;
            this.switches = switches;
            this.faults = faults;
            this.sites = sites;
            this.depots = depots;
            this.minutes = minutes;
            this.seconds = seconds;
        }
    }

    public interface Listener {

        void onProgress(String text);

        void onFinish(String report);
    }

    private static final String VIDEO = "VideoActivity";
    private static final int EXO = PlayerSetting.ENGINE_EXO, MPV = PlayerSetting.ENGINE_MPV;
    private static final String OK = "ok", BAD = "bad", SKIP = "skip";
    /** 開片後多久還沒動就算失敗。 */
    private static final long START_LIMIT = 30_000L;

    private static final AtomicBoolean running = new AtomicBoolean();
    private static final AtomicBoolean recovered = new AtomicBoolean();
    private static volatile boolean stop;
    private static volatile String stopReason = "";
    private static volatile Listener listener;
    private static volatile String progress = "";
    private static volatile boolean ci;

    // 這一次測試的資料（只有測試執行緒寫）
    private static Plan plan;
    private static JsonObject state;
    private static JsonArray stages;
    private static int stageIndex, stageTotal;
    private static int serial;
    private static long started;
    private static History watched;
    /** 待機測試時螢幕關著是正常的。 */
    private static volatile boolean standby;
    /** 正在等使用者按電源鍵：提示放大到畫面中間（2027-01-02 實機測試時左上角的小字沒有人注意到）。 */
    private static volatile boolean asking;
    private static volatile long screenOffAt, screenOnAt;

    private static final List<Sample> samples = Collections.synchronizedList(new ArrayList<>());
    private static volatile long stallMax;
    private static volatile int stallCount;
    private static volatile String stallStack = "";

    private record Sample(long time, int main, int others, long java, long nativeHeap, int threads, long available, int thermal) {
    }

    private static final class Stopped extends RuntimeException {
    }

    private interface Body {
        void run(Stage stage) throws Exception;
    }

    private static final class Stage {
        String status = OK;
        final StringBuilder text = new StringBuilder();

        void line(String format, Object... args) {
            if (text.length() > 0) text.append('\n');
            text.append("・").append(args.length == 0 ? format : String.format(Locale.TAIWAN, format, args));
        }

        void bad(String format, Object... args) {
            status = BAD;
            line("【有問題】" + format, args);
        }

        /** 沒有真的測到；已經有問題時不蓋掉。 */
        void skip(String format, Object... args) {
            if (!BAD.equals(status)) status = SKIP;
            line("【未驗證】" + format, args);
        }
    }

    private DeviceStress() {
    }

    // ---- 對外 -----------------------------------------------------------------------------------

    public static boolean isRunning() {
        return running.get();
    }

    public static String progress() {
        return progress;
    }

    public static void setListener(Listener value) {
        listener = value;
    }

    public static void clearListener(Listener value) {
        if (listener == value) listener = null;
    }

    /** 主執行緒呼叫。站點連線測試正在跑時不能開始。 */
    public static boolean start(Plan value, Listener target) {
        if (SelfTest.isRunning() || !running.compareAndSet(false, true)) return false;
        listener = target;
        plan = value;
        ci = value == Plan.CI;
        stop = false;
        stopReason = "";
        progress = "";
        started = System.currentTimeMillis();
        stages = new JsonArray();
        stageIndex = 0;
        serial = (int) (started / 1000 % 1_000_000) * 1000;
        samples.clear();
        stallMax = 0;
        stallCount = 0;
        stallStack = "";
        standby = false;
        watched = null;
        PlayStats.reset();
        PlayStats.enabled = true;
        saveOriginal();
        new Thread(DeviceStress::run, "DeviceStress").start();
        thread("DeviceStressMemory", DeviceStress::sampleLoop);
        thread("DeviceStressMain", DeviceStress::watchMain);
        return true;
    }

    /** 模擬器驗證：先載入測試倉口、放一部片（讓「最近看過的影片」有東西），再開始。背景執行緒呼叫。 */
    public static void prepareCi(String url) {
        try {
            if (url.isEmpty()) return;
            android.util.Log.i("DeviceStress", "ci depot " + load(url, "CI"));
            Site site = VodConfig.get().getSite("ci_mock");
            com.fongmi.android.tv.bean.Vod vod = SiteApi.homeContent(site).getList().get(0);
            StressTest.open(StressTest.intent(VIDEO).putExtra("key", site.getKey()).putExtra("id", vod.getId()).putExtra("name", vod.getName()));
            SystemClock.sleep(20_000);
            closeVideo();
        } catch (Throwable e) {
            e.printStackTrace();
        }
    }

    public static void stop(String reason) {
        if (!running.get() || stop) return;
        stopReason = reason;
        stop = true;
        report(ResUtil.getString(R.string.device_stress_stopping));
    }

    /** 給設定頁顯示的報告文字。 */
    public static String reportText() {
        if (running.get()) return ResUtil.getString(R.string.device_stress_report_running);
        String main = read(reportFile(false)), sleep = read(reportFile(true));
        if (main.isEmpty() && sleep.isEmpty()) return ResUtil.getString(R.string.device_stress_report_none);
        return main.isEmpty() ? sleep : sleep.isEmpty() ? main : main + "\n\n────────\n\n" + sleep;
    }

    // ---- 流程 -----------------------------------------------------------------------------------

    private static void run() {
        BroadcastReceiver screen = watchScreen();
        try {
            StressMedia.open();
            if (plan == Plan.STANDBY) {
                stageTotal = 2;
                stage("裝置", DeviceStress::device);
                stage("待機喚醒", DeviceStress::standby);
            } else {
                stageTotal = 9;
                stage("裝置", DeviceStress::device);
                stage("播放器與解碼組合（1080p）", DeviceStress::matrix);
                stage("4K HDR 硬體解碼", DeviceStress::uhd);
                stage("反覆進出播放頁", DeviceStress::reopen);
                stage("播放中切換播放器、解碼、暫停、快轉", DeviceStress::switching);
                stage("網路異常後恢復", DeviceStress::network);
                stage("最近看過的影片", DeviceStress::film);
                stage("切換站點與倉口", DeviceStress::depots);
                stage("長時間播放", DeviceStress::longPlay);
            }
        } catch (Stopped ignored) {
        } catch (Throwable e) {
            stopReason = "測試程式本身出錯：" + e;
            stop = true;
        } finally {
            try {
                App.get().unregisterReceiver(screen);
            } catch (Throwable ignored) {
            }
            finish();
        }
    }

    private static void stage(String name, Body body) {
        check();
        stageIndex++;
        Stage stage = new Stage();
        state.addProperty("stage", name);
        state.addProperty("stageAt", System.currentTimeMillis());
        saveState();
        report(name);
        long cpu = Process.getElapsedCpuTime(), time = SystemClock.elapsedRealtime();
        long stalls = stallCount;
        Runnable done = () -> {
            long wall = Math.max(1, SystemClock.elapsedRealtime() - time);
            if (stageIndex > 1) stage.line("花了 %s，主程式平均用掉 %d%% 的處理器", span(wall), (Process.getElapsedCpuTime() - cpu) * 100 / wall / Math.max(1, Runtime.getRuntime().availableProcessors()));
            if (stallCount > stalls) stage.line("畫面停頓超過 1.5 秒：%d 次", stallCount - stalls);
            JsonObject item = new JsonObject();
            item.addProperty("name", name);
            item.addProperty("status", stage.status);
            item.addProperty("text", stage.text.toString());
            stages.add(item);
            state.add("stages", stages);
            saveState();
        };
        try {
            body.run(stage);
        } catch (Stopped e) {
            stage.skip("做到一半停止");
            done.run();
            throw e;
        } catch (Throwable e) {
            stage.bad("測試途中出錯：%s", e);
        }
        StressMedia.setFault(Fault.NONE);
        done.run();
    }

    private static void finish() {
        report(ResUtil.getString(R.string.device_stress_restoring));
        StressMedia.close();
        closeVideo();
        PlayStats.enabled = false;
        restore(state);
        cleanHistory();
        String text = buildReport(stop ? stopReason : "", state, stages, false);
        saveReport(text, plan == Plan.STANDBY);
        stateFile().delete();
        running.set(false);
        Listener target = listener;
        App.post(() -> {
            hideBanner(App.activity());
            releaseBack();
            if (target != null) target.onFinish(text);
        });
    }

    private static void check() {
        if (stop) throw new Stopped();
    }

    private static long awaySince;

    /** 睡一下，同時看有沒有要停、使用者是不是離開了程式。 */
    private static void nap(long ms) {
        long end = SystemClock.elapsedRealtime() + ms;
        do {
            check();
            boolean dark = !MemoryWatch.isInteractive();
            boolean away = !standby && !ci && (dark || App.activity() == null);
            if (!away) awaySince = 0;
            else if (awaySince == 0) awaySince = SystemClock.elapsedRealtime();
            else if (SystemClock.elapsedRealtime() - awaySince > 30_000) {
                stop(ResUtil.getString(dark ? R.string.device_stress_reason_dark : R.string.device_stress_reason_leave));
                throw new Stopped();
            }
            SystemClock.sleep(Math.max(1, Math.min(200, end - SystemClock.elapsedRealtime())));
        } while (SystemClock.elapsedRealtime() < end);
        check();
    }

    private static void report(String text) {
        progress = stageTotal == 0 || stop ? text : ResUtil.getString(R.string.device_stress_progress, stageIndex, stageTotal, text);
        App.post(() -> {
            Activity activity = App.activity();
            if (activity != null) showBanner(activity);
            Listener target = listener;
            if (target != null && running.get()) target.onProgress(progress);
        });
    }

    private static void step(String text) {
        JsonElement name = state.get("stage");
        report((name == null ? "" : name.getAsString() + "\n") + text);
    }

    // ---- 1 裝置 ---------------------------------------------------------------------------------

    private static void device(Stage stage) {
        ActivityManager am = (ActivityManager) App.get().getSystemService(Context.ACTIVITY_SERVICE);
        ActivityManager.MemoryInfo memory = new ActivityManager.MemoryInfo();
        am.getMemoryInfo(memory);
        stage.line("%s %s，Android %s，程式 %s", Build.MANUFACTURER, Build.MODEL, Build.VERSION.RELEASE, BuildConfig.VERSION_NAME);
        stage.line("記憶體 %d MB，可用 %d MB，Java 上限 %d MB，%d 核心", memory.totalMem >> 20, memory.availMem >> 20, Runtime.getRuntime().maxMemory() >> 20, Runtime.getRuntime().availableProcessors());
        for (String[] type : new String[][]{{"video/avc", "H.264"}, {"video/hevc", "HEVC"}, {"video/x-vnd.on2.vp9", "VP9"}, {"video/av01", "AV1"}}) {
            stage.line("%s 硬體解碼：%s", type[1], hardware(type[0]));
        }
        try {
            Display display = App.get().getSystemService(android.hardware.display.DisplayManager.class).getDisplay(Display.DEFAULT_DISPLAY);
            Display.Mode mode = display.getMode();
            int[] hdr = display.getHdrCapabilities() == null ? new int[0] : display.getHdrCapabilities().getSupportedHdrTypes();
            stage.line("螢幕 %d×%d %.0f Hz，HDR：%s", mode.getPhysicalWidth(), mode.getPhysicalHeight(), mode.getRefreshRate(), hdr.length == 0 ? "不支援" : hdrNames(hdr));
        } catch (Throwable ignored) {
        }
    }

    private static String hdrNames(int[] types) {
        List<String> names = new ArrayList<>();
        for (int type : types) names.add(type == Display.HdrCapabilities.HDR_TYPE_DOLBY_VISION ? "Dolby Vision" : type == Display.HdrCapabilities.HDR_TYPE_HDR10 ? "HDR10" : type == Display.HdrCapabilities.HDR_TYPE_HLG ? "HLG" : "HDR10+");
        return TextUtils.join("、", names);
    }

    private static String hardware(String mime) {
        StringBuilder text = new StringBuilder();
        for (MediaCodecInfo info : new MediaCodecList(MediaCodecList.REGULAR_CODECS).getCodecInfos()) {
            if (!isHardware(info, mime)) continue;
            try {
                MediaCodecInfo.VideoCapabilities video = info.getCapabilitiesForType(mime).getVideoCapabilities();
                if (text.length() > 0) text.append("、");
                text.append(info.getName()).append(video.isSizeSupported(3840, 2160) ? "（到 4K）" : "（沒有 4K）");
            } catch (Throwable ignored) {
            }
        }
        return text.length() == 0 ? "沒有" : text.toString();
    }

    private static boolean isHardware(MediaCodecInfo info, String mime) {
        if (info.isEncoder() || !Arrays.asList(info.getSupportedTypes()).contains(mime)) return false;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) return info.isHardwareAccelerated() && !info.isAlias();
        String name = info.getName().toLowerCase(Locale.ROOT);
        return !name.startsWith("omx.google.") && !name.startsWith("c2.android.") && !name.contains(".sw.") && !name.contains("ffmpeg");
    }

    private static boolean supportsUhd() {
        for (MediaCodecInfo info : new MediaCodecList(MediaCodecList.REGULAR_CODECS).getCodecInfos()) {
            try {
                if (!isHardware(info, "video/hevc")) continue;
                MediaCodecInfo.CodecCapabilities caps = info.getCapabilitiesForType("video/hevc");
                if (!caps.getVideoCapabilities().areSizeAndRateSupported(3840, 2160, 30)) continue;
                for (MediaCodecInfo.CodecProfileLevel level : caps.profileLevels) {
                    if (level.profile == MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10 || level.profile == MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10HDR10) return true;
                }
            } catch (Throwable ignored) {
            }
        }
        return false;
    }

    // ---- 2、3 組合 ------------------------------------------------------------------------------

    private static int[] engines() {
        return MpvPlayerEngine.isAvailable() ? new int[]{EXO, MPV} : new int[]{EXO};
    }

    private static void matrix(Stage stage) throws Exception {
        for (int engine : engines()) for (boolean hard : new boolean[]{true, false}) combo(stage, "hd", engine, hard);
        if (engines().length == 1) stage.skip("這台沒有 MPV 播放器");
    }

    private static void uhd(Stage stage) throws Exception {
        if (!supportsUhd()) {
            stage.skip("這台沒有能解 4K 10 位元 HEVC 的硬體解碼器");
            return;
        }
        for (int engine : engines()) combo(stage, "uhd", engine, true);
        stage.line("顏色對不對、有沒有真的輸出 HDR，程式看不出來，請看電視顯示的訊號");
    }

    private static void combo(Stage stage, String clip, int engine, boolean hard) throws Exception {
        String name = label(engine) + (hard ? " 硬解" : " 軟解");
        step(name);
        long start = open(clip, engine, 120);
        if (start < 0) {
            stage.bad("%s：放不出來（%s）", name, playerState());
            closeVideo();
            return;
        }
        long first = PlayStats.firstFrameAt == 0 ? -1 : PlayStats.firstFrameAt - openedAt;
        if (!hard) {
            // EXO 要打開「影片優先用軟體解碼」才會真的換成軟體解碼器，測完還原
            DecodeSetting.putVideoPrefer(true);
            StressTest.onMain(() -> {
                PlayerManager player = player();
                if (player != null) player.toggleDecode();
                return null;
            });
            if (!waitPlaying(START_LIMIT)) {
                stage.bad("%s：切過去之後不動了（%s）", name, playerState());
                closeVideo();
                return;
            }
        }
        DecodeSetting.putVideoPrefer(state.get("videoPrefer").getAsBoolean());
        int dropped = PlayStats.dropped, underruns = PlayStats.underruns;
        long cpu = Process.getElapsedCpuTime();
        long time = SystemClock.elapsedRealtime();
        int frames = rendered();
        Watch watch = watch(plan.seconds * 1000L);
        frames = frames < 0 ? -1 : Math.max(0, rendered() - frames);
        int lost = Math.max(0, PlayStats.dropped - dropped);
        long wall = SystemClock.elapsedRealtime() - time;
        Boolean moving = picture();
        String text = String.format(Locale.TAIWAN, "%s：%s起播 %.1f 秒%s，%d 秒內播了 %d 秒，解碼器 %s，掉幀 %d，聲音中斷 %d 次%s，處理器 %d%%，主程式 %d MB，%s",
                name, hard ? "" : "（先硬解起播再切換）", start / 1000f, first < 0 ? "" : String.format(Locale.TAIWAN, "（首幀 %.1f 秒）", first / 1000f), wall / 1000, watch.played / 1000,
                PlayStats.decoder.isEmpty() ? "不明" : PlayStats.decoder, Math.max(0, PlayStats.dropped - dropped), Math.max(0, PlayStats.underruns - underruns),
                PlayStats.avMs == null ? "" : engine == EXO ? "，影格提早 " + PlayStats.avMs + " 毫秒" : "，影音差 " + PlayStats.avMs + " 毫秒",
                (Process.getElapsedCpuTime() - cpu) * 100 / Math.max(1, wall) / Runtime.getRuntime().availableProcessors(), mainPss() >> 10, moving == null ? "程式讀不到這台的畫面" + (frames < 0 ? "" : "（播放器送出 " + frames + " 張）") + "，請看電視上有沒有在動" : moving ? "畫面有在動" : "畫面沒有變化");
        if (watch.engineLost(engine)) stage.bad("%s（實際變成 %s）", text, label(watch.engine));
        else if (watch.played < wall * 8 / 10 || Boolean.FALSE.equals(moving)) stage.bad("%s", text);
        else if (watch.played > 0 && lost * 1000L > watch.played * 5) stage.bad("%s，掉幀太多，會看到一頓一頓的", text);
        else if (isSoftware(PlayStats.decoder) == hard) stage.skip("%s，但實際用的是%s體解碼器", text, hard ? "軟" : "硬");
        else if (moving == null) stage.skip("%s", text);
        else stage.line("%s", text);
        closeVideo();
    }

    private static boolean isSoftware(String decoder) {
        if (decoder.startsWith("MPV ")) return decoder.endsWith("軟解");
        for (String mime : new String[]{"video/avc", "video/hevc"}) if (hardware(mime).contains(decoder + "（")) return false;
        return !decoder.isEmpty();
    }

    // ---- 4 進出 ---------------------------------------------------------------------------------

    private static void reopen(Stage stage) throws Exception {
        List<Long> starts = new ArrayList<>();
        int failed = 0, stuck = 0;
        int before = -1;
        for (int i = 0; i < plan.opens; i++) {
            step(ResUtil.getString(R.string.device_stress_round, i + 1, plan.opens));
            int[] engines = engines();
            long start = open("hd", engines[i % engines.length], 30);
            if (start < 0) failed++;
            else starts.add(start);
            nap(1500);
            closeVideo();
            if (OpenPages.alive(VIDEO) > 0) stuck++;
            // 前面幾次在載入播放器和字型，記憶體本來就會增加；跑過三分之一再開始比
            if (i == plan.opens / 3) before = mainPss();
        }
        nap(3000);
        System.gc();
        nap(2000);
        int pages = OpenPages.alive(VIDEO), players = PlayerManager.alive(), after = mainPss();
        if (failed > 0) stage.bad("%d 次裡有 %d 次放不出來", plan.opens, failed);
        else stage.line("%d 次都有放出來", plan.opens);
        if (!starts.isEmpty()) {
            Collections.sort(starts);
            stage.line("按下到開始播：中間值 %.1f 秒，95%% 在 %.1f 秒內，最久 %.1f 秒", starts.get(starts.size() / 2) / 1000f, starts.get(Math.min(starts.size() - 1, starts.size() * 95 / 100)) / 1000f, starts.get(starts.size() - 1) / 1000f);
        }
        if (pages > 0 || players > 1) stage.bad("離開後還留著 %d 個播放頁、%d 個播放器", pages, players);
        else stage.line("離開後播放頁都有關掉（關比較慢：%d 次），留下的播放器 %d 個", stuck, players);
        memoryLine(stage, "主程式記憶體", before, after);
    }

    // ---- 5 切換 ---------------------------------------------------------------------------------

    private static void switching(Stage stage) throws Exception {
        Random random = new Random(started);
        int unseen = 0;
        Map<String, int[]> counts = new TreeMap<>();
        List<String> problems = new ArrayList<>();
        if (open("hd", EXO, 240) < 0) {
            stage.bad("試片放不出來（%s）", playerState());
            return;
        }
        boolean mpv = engines().length > 1;
        for (int i = 0; i < plan.switches; i++) {
            int kind = mpv ? i % 4 : 1 + i % 3;
            String name = new String[]{"切換播放器", "切換軟硬解", "暫停再播", "快轉"}[kind];
            step(ResUtil.getString(R.string.device_stress_round, i + 1, plan.switches) + "　" + name);
            int[] count = counts.computeIfAbsent(name, key -> new int[2]);
            count[0]++;
            int wanted = StressTest.onMain(() -> player() == null ? EXO : player().getEngine());
            if (kind == 0) wanted = wanted == EXO ? MPV : EXO;
            int engine = wanted;
            long target = (2 + random.nextInt(200)) * 60_000L;
            StressTest.onMain(() -> {
                PlayerManager player = player();
                if (player == null) return null;
                switch (kind) {
                    case 0 -> player.setEngine(engine);
                    case 1 -> player.toggleDecode();
                    case 2 -> player.pause();
                    default -> player.seekTo(target);
                }
                return null;
            });
            if (kind == 2) {
                nap(1500);
                StressTest.onMain(() -> {
                    if (player() != null) player().play();
                    return null;
                });
            }
            boolean ok = waitPlaying(25_000);
            Integer actual = StressTest.onMain(() -> player() == null ? -1 : player().getEngine());
            Boolean moving = ok ? picture() : null;
            if (ok && moving == null) unseen++;
            if (ok && actual != null && actual == engine && !Boolean.FALSE.equals(moving)) continue;
            count[1]++;
            if (problems.size() < 5) problems.add("第 " + (i + 1) + " 次" + name + "：" + (!ok ? "25 秒內沒有繼續播" : actual == null || actual != engine ? "播放器沒有切過去" : "位置有前進但畫面沒變") + "（" + playerState() + "）");
            if (!ok) {
                closeVideo();
                if (open("hd", engine, 240) < 0) {
                    problems.add("重新開片也放不出來，提早結束");
                    break;
                }
            }
        }
        for (Map.Entry<String, int[]> item : counts.entrySet()) {
            if (item.getValue()[1] > 0) stage.bad("%s：%d 次，失敗 %d 次", item.getKey(), item.getValue()[0], item.getValue()[1]);
            else stage.line("%s：%d 次都接著播", item.getKey(), item.getValue()[0]);
        }
        if (unseen > 0) stage.line("其中 %d 次程式讀不到這台的畫面，只確認播放位置有前進", unseen);
        for (String problem : problems) stage.line("%s", problem);
        closeVideo();
    }

    // ---- 6 網路異常 -----------------------------------------------------------------------------

    private static void network(Stage stage) throws Exception {
        for (int round = 0; round < plan.faults; round++) for (int engine : engines()) {
            startFault(stage, engine, Fault.BUSY, "起播時伺服器忙碌（503）");
            startFault(stage, engine, Fault.DROP, "起播時一直斷線");
            playFault(stage, engine, Fault.BUSY, "播放中伺服器忙碌（503）");
            playFault(stage, engine, Fault.DROP, "播放中一直斷線");
            playFault(stage, engine, Fault.SLOW, "播放中網路很慢");
        }
    }

    private static void startFault(Stage stage, int engine, Fault fault, String title) throws Exception {
        String name = label(engine) + " " + title;
        step(name);
        StressMedia.setFault(fault);
        launch("hd", engine, 120);
        nap(10_000);
        int hits = StressMedia.failed();
        judge(stage, name, hits, 10, 0);
        closeVideo();
    }

    private static final long FAULT_AT = 120 * 60_000L;

    private static void playFault(Stage stage, int engine, Fault fault, String title) throws Exception {
        String name = label(engine) + " " + title;
        step(name);
        if (open("hd", engine, 240) < 0) {
            stage.bad("%s：故障前就放不出來（%s）", name, playerState());
            closeVideo();
            return;
        }
        nap(2000);
        StressMedia.setFault(fault);
        // 播放器會先下載一大段放著，跳到還沒下載的地方才會真的碰到故障
        StressTest.onMain(() -> {
            if (player() != null) player().seekTo(FAULT_AT);
            return null;
        });
        nap(12_000);
        judge(stage, name, StressMedia.failed(), 12, FAULT_AT);
        closeVideo();
    }

    /** 恢復正常後，看它能不能自己接回來（不按任何鍵）。 */
    private static void judge(Stage stage, String name, int hits, int seconds, long target) throws Exception {
        StressMedia.setFault(Fault.NONE);
        long time = SystemClock.elapsedRealtime();
        boolean ok = waitPlaying(75_000);
        long took = SystemClock.elapsedRealtime() - time;
        long away = (position() - target) / 1000 - seconds - took / 1000;
        if (hits == 0) stage.skip("%s：故障沒有真的碰到", name);
        else if (ok && Math.abs(away) > 30) stage.bad("%s %d 秒：恢復後有接著播，但位置差了 %d 秒", name, seconds, away);
        else if (ok) stage.line("%s %d 秒（擋掉 %d 個請求）：恢復後 %.1f 秒自己接著播", name, seconds, hits, took / 1000f);
        else stage.bad("%s %d 秒（擋掉 %d 個請求）：恢復後 75 秒還是不動（%s）", name, seconds, hits, playerState());
    }

    // ---- 7 使用者自己的影片 ---------------------------------------------------------------------

    /** 同一部片用兩個播放器各放一小段。只放一部、不重複，對站點和平常看片一樣。 */
    private static void film(Stage stage) throws Exception {
        History item = null;
        for (History history : History.get()) {
            if (history.getCid() != VodConfig.getCid() || StressMedia.isMine(history.getKey()) || SiteApi.PUSH.equals(history.getSiteKey())) continue;
            if (VodConfig.get().getSite(history.getSiteKey()).isEmpty()) continue;
            item = history;
            break;
        }
        if (item == null) {
            stage.skip("目前的倉口沒有看過的影片可以測");
            return;
        }
        watched = item;
        for (int engine : engines()) {
            String name = label(engine);
            step(item.getVodName() + "　" + name);
            setEngine(engine);
            PlayStats.reset();
            History film = item;
            openedAt = SystemClock.elapsedRealtime();
            StressTest.open(StressTest.intent(VIDEO).putExtra("key", film.getSiteKey()).putExtra("id", film.getVodId()).putExtra("name", film.getVodName()).putExtra("pic", film.getVodPic()));
            boolean ok = StressTest.waitActivity(VIDEO, 10_000) && waitPlaying(90_000);
            if (!ok) {
                stage.skip("%s：%s 90 秒內沒有放出來，可能是站點的問題（%s）", item.getVodName(), name, playerState());
            } else {
                long start = SystemClock.elapsedRealtime() - openedAt;
                long length = Math.max(plan.seconds, 30) * 1000L;
                Watch watch = watch(length);
                String text = String.format(Locale.TAIWAN, "%s：%s 起播 %.0f 秒，%d 秒內播了 %d 秒，解碼器 %s，掉幀 %d", item.getVodName(), name, start / 1000f, length / 1000, watch.played / 1000, PlayStats.decoder, PlayStats.dropped);
                if (watch.played < length / 2) stage.bad("%s", text);
                else stage.line("%s", text);
            }
            closeVideo();
        }
        restoreWatched();
    }

    // ---- 8 站點與倉口 ---------------------------------------------------------------------------

    private static void depots(Stage stage) throws Exception {
        sites(stage);
        List<String[]> items = SelfTest.depots();
        String current = VodConfig.getUrl() == null ? "" : VodConfig.getUrl();
        if (ci) items.add(new String[]{current + "?b=1", "CI 2"});
        items.removeIf(item -> item[0].equals(current));
        if (items.isEmpty()) stage.skip("沒有其他可用的倉口可以切換");
        int ok = 0, total = Math.min(plan.depots, items.size());
        List<String> errors = new ArrayList<>();
        for (int i = 0; i < total; i++) {
            String[] item = items.get(i);
            step(ResUtil.getString(R.string.device_stress_depot, i + 1, total, item[1]));
            long time = SystemClock.elapsedRealtime();
            String error = load(item[0], item[1]);
            int count = VodConfig.get().getSites().size();
            if (error == null && count > 0 && item[0].equals(VodConfig.getUrl())) ok++;
            else errors.add(item[1] + "：" + (error == null ? "載入後沒有站點" : error) + "（" + (SystemClock.elapsedRealtime() - time) / 1000 + " 秒）");
            nap(5000);
        }
        if (total > 0) {
            // 倉口是別人的，載不進來不一定是程式的問題；全部都載不進來才算
            if (ok == 0) stage.bad("切換 %d 個倉口都沒有成功", total);
            else stage.line("切換倉口 %d 個，成功 %d 個", total, ok);
            for (String error : errors.subList(0, Math.min(3, errors.size()))) stage.line("沒成功：%s", error);
        }
        String error = current.isEmpty() ? null : load(current, state.get("depotName").getAsString());
        if (error != null) stage.bad("換回原本的倉口失敗：%s", error);
        else stage.line("已換回原本的倉口");
    }

    private static void sites(Stage stage) throws Exception {
        List<Site> all = new ArrayList<>(VodConfig.get().getSites());
        List<Site> visible = SiteStatus.visible(all, VodConfig.get().getHome().getKey());
        stage.line("目前倉口 %d 個站點，隱藏 %d 個（內容是空的、連不上或分數太低）", all.size(), all.size() - visible.size());
        if (visible.isEmpty()) {
            stage.skip("沒有站點可以切換");
            return;
        }
        Site home = VodConfig.get().getHome();
        int saved = 0, content = 0, empty = 0, late = 0, total = Math.min(plan.sites, visible.size());
        for (int i = 0; i < total; i++) {
            Site site = visible.get((int) ((long) i * visible.size() / total));
            step(ResUtil.getString(R.string.device_stress_site, i + 1, total, site.getName()));
            StressTest.onMain(() -> {
                VodConfig.get().setHomeAuto(site);
                return null;
            });
            Config config = Config.find(VodConfig.getUrl(), 0);
            if (site.getKey().equals(VodConfig.get().getHome().getKey()) && config != null && site.getKey().equals(config.getHome())) saved++;
            FutureTask<Result> task = new FutureTask<>(() -> SpiderRemote.inBackground(() -> SiteApi.homeContent(site)));
            new Thread(task, "DeviceStressSite").start();
            try {
                Result result = task.get(20, TimeUnit.SECONDS);
                if (SiteStatus.isEmpty(result)) empty++;
                else content++;
            } catch (java.util.concurrent.TimeoutException e) {
                task.cancel(true);
                late++;
            } catch (Exception e) {
                empty++;
            }
            nap(2000);
        }
        StressTest.onMain(() -> {
            VodConfig.get().setHomeAuto(home);
            return null;
        });
        if (saved < total) stage.bad("切換站點 %d 次，只有 %d 次有真的換過去並存起來", total, saved);
        else stage.line("切換站點 %d 次都有換過去並存起來", total);
        stage.line("首頁有內容 %d 個，沒內容或讀取失敗 %d 個，超過 20 秒 %d 個（看站點狀況，不列入判斷）", content, empty, late);
    }

    // ---- 9 長時間播放 ---------------------------------------------------------------------------

    private static void longPlay(Stage stage) throws Exception {
        int[] engines = engines();
        for (int e = 0; e < engines.length; e++) {
            // 使用者平常用的播放器放主要的時間，另一個放短一點
            int engine = e == 0 ? originalEngine() : 1 - originalEngine();
            int minutes = e == 0 ? plan.minutes : Math.max(2, plan.minutes / 8);
            if (engine == MPV && engines.length == 1) continue;
            longPlay(stage, engine, minutes);
        }
    }

    private static void longPlay(Stage stage, int engine, int minutes) throws Exception {
        String name = label(engine);
        if (open("hd", engine, minutes + 30) < 0) {
            stage.bad("%s：放不出來（%s）", name, playerState());
            closeVideo();
            return;
        }
        long begin = SystemClock.elapsedRealtime(), end = begin + minutes * 60_000L;
        long played = 0, worst = 0;
        int reopened = 0;
        int dropped = PlayStats.dropped;
        while (SystemClock.elapsedRealtime() < end) {
            step(ResUtil.getString(R.string.device_stress_long, name, (SystemClock.elapsedRealtime() - begin) / 60_000, minutes));
            Watch watch = watch(Math.max(1000, Math.min(60_000, end - SystemClock.elapsedRealtime())));
            played += watch.played;
            worst = Math.max(worst, watch.stall);
            if (watch.played > 0) continue;
            // 整整一分鐘沒有前進：記一次，重新開片繼續，不讓後面的時間都白費
            reopened++;
            closeVideo();
            if (reopened > 5 || open("hd", engine, minutes + 30) < 0) break;
        }
        long wall = SystemClock.elapsedRealtime() - begin;
        String text = String.format(Locale.TAIWAN, "%s：%s內播了 %s，最長停頓 %d 秒，掉幀 %d，解碼器 %s", name, span(wall), span(played), worst / 1000, Math.max(0, PlayStats.dropped - dropped), PlayStats.decoder);
        if (reopened > 0) stage.bad("%s，整段停住 %d 次", text, reopened);
        else if (played < wall * 95 / 100) stage.bad("%s", text);
        else stage.line("%s", text);
        trend(stage, name, begin, minutes);
        closeVideo();
    }

    /** issue 13 的比法：最後 15 分鐘的中間值，對第 16～30 分鐘的中間值。時間不夠長時改比前後三分之一，只供參考。 */
    private static void trend(Stage stage, String name, long begin, int minutes) {
        long minute = 60_000L, end = SystemClock.elapsedRealtime();
        boolean full = minutes >= 45;
        long third = (end - begin) / 3;
        List<Sample> early = full ? between(begin + 15 * minute, begin + 30 * minute) : between(begin + Math.min(minute, third / 2), begin + third);
        List<Sample> late = full ? between(end - 15 * minute, end) : between(end - third, end);
        if (early.isEmpty() || late.isEmpty()) {
            stage.skip("%s：記憶體取樣不夠，看不出變化", name);
            return;
        }
        int a = median(early), b = median(late);
        Sample last = late.get(late.size() - 1);
        String text = String.format(Locale.TAIWAN, "%s 記憶體（%s）：主程式 %d → %d MB，全部程序 %d MB，Java %d MB，原生 %d MB，執行緒 %d，系統可用 %d MB%s", name, full ? "第 16～30 分鐘對最後 15 分鐘" : "前段對後段，時間短只供參考",
                a >> 10, b >> 10, last.main + last.others >> 10, last.java >> 20, last.nativeHeap >> 20, last.threads, last.available >> 20, last.thermal > 0 ? "，溫度狀態 " + last.thermal : "");
        if (full && b - a > Math.max(40 << 10, a * 15 / 100)) stage.bad("%s，一直在增加", text);
        else stage.line("%s", text);
    }

    private static List<Sample> between(long from, long to) {
        List<Sample> items = new ArrayList<>();
        synchronized (samples) {
            for (Sample sample : samples) if (sample.time >= from && sample.time <= to) items.add(sample);
        }
        return items;
    }

    private static int median(List<Sample> items) {
        List<Integer> values = new ArrayList<>();
        for (Sample item : items) values.add(item.main);
        Collections.sort(values);
        return values.get(values.size() / 2);
    }

    // ---- 待機喚醒 -------------------------------------------------------------------------------

    private static void standby(Stage stage) throws Exception {
        standby = true;
        for (int engine : engines()) {
            String name = label(engine);
            if (open("hd", engine, 120) < 0) {
                stage.bad("%s：待機前就放不出來（%s）", name, playerState());
                closeVideo();
                continue;
            }
            screenOffAt = screenOnAt = 0;
            state.addProperty("standby", true);
            saveState();
            asking = true;
            step(ResUtil.getString(R.string.device_stress_standby, name));
            boolean asleep = await(180_000, () -> screenOffAt > 0);
            asking = false;
            if (!asleep) {
                stage.skip("%s：3 分鐘內沒有收到待機（沒有按電源鍵，或這台不會通知程式）", name);
                closeVideo();
                continue;
            }
            if (!await(30 * 60_000L, () -> screenOnAt > screenOffAt)) {
                stage.skip("%s：待機後 30 分鐘都沒有喚醒", name);
                closeVideo();
                continue;
            }
            long slept = screenOnAt - screenOffAt;
            step(ResUtil.getString(R.string.device_stress_waking));
            boolean back = StressTest.waitActivity(VIDEO, 20_000);
            boolean ok = back && waitPlaying(15_000);
            boolean pressed = false;
            if (back && !ok) {
                // 喚醒後停在暫停是正常的，幫忙按一下播放再看
                pressed = true;
                StressTest.onMain(() -> {
                    if (player() != null) player().play();
                    return null;
                });
                ok = waitPlaying(40_000);
            }
            Boolean moving = ok ? picture() : null;
            String text = String.format(Locale.TAIWAN, "%s：待機 %d 秒後喚醒", name, slept / 1000);
            if (!back) stage.bad("%s，沒有回到播放頁（目前是 %s）", text, StressTest.top().isEmpty() ? "別的程式" : StressTest.top());
            else if (!ok) stage.bad("%s，有回到播放頁但播不動（%s）", text, playerState());
            else if (Boolean.FALSE.equals(moving)) stage.bad("%s，聲音有繼續但畫面沒變", text);
            else stage.line("%s，%s", text, (pressed ? "回到播放頁，按播放後接著播" : "自己接著播") + (moving == null ? "（程式讀不到這台的畫面，請看電視上有沒有在動）" : ""));
            closeVideo();
        }
        state.remove("standby");
        standby = false;
    }

    private interface Condition {
        boolean met();
    }

    private static boolean await(long limit, Condition condition) {
        long end = SystemClock.elapsedRealtime() + limit;
        while (SystemClock.elapsedRealtime() < end) {
            if (condition.met()) return true;
            nap(500);
        }
        return condition.met();
    }

    private static BroadcastReceiver watchScreen() {
        BroadcastReceiver receiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                if (Intent.ACTION_SCREEN_OFF.equals(intent.getAction())) screenOffAt = SystemClock.elapsedRealtime();
                else screenOnAt = SystemClock.elapsedRealtime();
            }
        };
        IntentFilter filter = new IntentFilter(Intent.ACTION_SCREEN_OFF);
        filter.addAction(Intent.ACTION_SCREEN_ON);
        ContextCompat.registerReceiver(App.get(), receiver, filter, ContextCompat.RECEIVER_EXPORTED);
        return receiver;
    }

    // ---- 播放工具 -------------------------------------------------------------------------------

    private static volatile long openedAt;

    private static String label(int engine) {
        return engine == MPV ? "MPV" : "EXO";
    }

    private static PlayerManager player() {
        PlaybackService service = Server.get().getService();
        PlayerManager player = service == null ? null : service.player();
        return player == null || player.isReleased() ? null : player;
    }

    private static void setEngine(int engine) throws Exception {
        StressTest.onMain(() -> {
            PlayerSetting.putEngine(engine);
            return null;
        });
    }

    /** 打開試片，不等它播。 */
    private static void launch(String clip, int engine, int minutes) throws Exception {
        check();
        setEngine(engine);
        PlayStats.reset();
        String url = StressMedia.url(clip, ++serial, minutes);
        String title = ResUtil.getString(R.string.device_stress);
        openedAt = SystemClock.elapsedRealtime();
        StressTest.open(StressTest.intent(VIDEO).putExtra("key", SiteApi.PUSH).putExtra("id", url).putExtra("name", title));
        StressTest.waitActivity(VIDEO, 10_000);
    }

    /** 打開試片並等它真的播；回傳花了多少毫秒，-1 = 沒有播。 */
    private static long open(String clip, int engine, int minutes) throws Exception {
        launch(clip, engine, minutes);
        if (!waitPlaying(START_LIMIT)) return -1;
        return movedAt - openedAt;
    }

    private static void closeVideo() {
        for (int i = 0; i < 20 && OpenPages.alive(VIDEO) > 0; i++) {
            try {
                StressTest.onMain(() -> {
                    Activity activity = App.activity();
                    if (activity != null && VIDEO.equals(activity.getClass().getSimpleName()) && !activity.isFinishing()) activity.finish();
                    return null;
                });
            } catch (Exception ignored) {
            }
            SystemClock.sleep(500);
        }
    }

    private static volatile long movedAt;

    private static long position() {
        try {
            Long value = StressTest.onMain(() -> player() == null || !VIDEO.equals(StressTest.top()) ? -1L : player().getPosition());
            return value == null ? -1 : value;
        } catch (Exception e) {
            return -1;
        }
    }

    /** 播放位置連續三次都往前才算在播（切換或快轉時的跳動不算）。 */
    private static boolean waitPlaying(long limit) {
        long end = SystemClock.elapsedRealtime() + limit;
        long last = -1, first = 0;
        int good = 0;
        while (SystemClock.elapsedRealtime() < end) {
            long now = position();
            long step = now - last;
            if (last >= 0 && now >= 0 && step > 100 && step < 2000) {
                if (good++ == 0) first = SystemClock.elapsedRealtime();
                if (good >= 3) {
                    movedAt = PlayStats.firstFrameAt > openedAt ? Math.min(first, PlayStats.firstFrameAt) : first;
                    return true;
                }
            } else {
                good = 0;
            }
            last = now;
            nap(400);
        }
        return false;
    }

    private static final class Watch {
        long played, stall;
        int engine;

        boolean engineLost(int wanted) {
            return engine >= 0 && engine != wanted;
        }
    }

    /** 盯著看一段時間：播放位置一共前進多少、最久多久沒動。 */
    private static Watch watch(long length) throws Exception {
        Watch watch = new Watch();
        long start = SystemClock.elapsedRealtime(), end = start + length, movedAt = start;
        long last = position();
        while (SystemClock.elapsedRealtime() < end) {
            nap(Math.min(1000, Math.max(100, end - SystemClock.elapsedRealtime())));
            long now = position(), time = SystemClock.elapsedRealtime();
            long step = now - last;
            if (last >= 0 && now >= 0 && step > 0 && step < 10_000) {
                watch.played += step;
                movedAt = time;
            }
            watch.stall = Math.max(watch.stall, time - movedAt);
            last = now;
        }
        Integer engine = StressTest.onMain(() -> player() == null ? -1 : player().getEngine());
        watch.engine = engine == null ? -1 : engine;
        return watch;
    }

    private static String playerState() {
        try {
            String text = StressTest.onMain(() -> {
                PlayerManager player = player();
                if (player == null) return "沒有播放器，畫面 " + StressTest.top();
                String name = switch (player.getPlaybackState()) {
                    case androidx.media3.common.Player.STATE_BUFFERING -> "緩衝中";
                    case androidx.media3.common.Player.STATE_READY -> player.isPlaying() ? "播放中" : "暫停";
                    case androidx.media3.common.Player.STATE_ENDED -> "播完";
                    default -> "停止";
                };
                return label(player.getEngine()) + " " + name + " " + player.getPosition() / 1000 + " 秒";
            });
            return text == null ? "主畫面沒有回應" : text;
        } catch (Exception e) {
            return String.valueOf(e.getMessage());
        }
    }

    // ---- 畫面有沒有在動 -------------------------------------------------------------------------

    /**
     * 隔 0.7 秒抓兩張影片畫面比較：true 有變、false 沒變、null 讀不到（有些機型的硬體圖層不給讀）。
     *
     * <p>小米盒子（Amlogic）用 EXO 硬解時，每次抓到的都是同一張舊畫面（2026-12-31 實機測試），看起來像停格。
     * 所以抓到的沒變、但播放器這段時間一直有新的影格送到畫面 ⇒ 算「讀不到」，不能說畫面停住。</p>
     */
    private static Boolean picture() {
        try {
            long time = SystemClock.elapsedRealtime();
            int frames = rendered();
            for (int i = 0; i < 3; i++) {
                int[] a = capture();
                nap(700);
                int[] b = capture();
                if (a == null || b == null) return null;
                int changed = 0;
                boolean flat = true;
                for (int p = 0; p < a.length; p++) {
                    if (a[p] != a[0] || b[p] != b[0]) flat = false;
                    if (Math.abs(Color.red(a[p]) - Color.red(b[p])) + Math.abs(Color.green(a[p]) - Color.green(b[p])) + Math.abs(Color.blue(a[p]) - Color.blue(b[p])) > 40) changed++;
                }
                if (changed > a.length / 200) return true;
                // 整片同一個顏色：可能是這台不給讀硬體圖層，不能說畫面沒動
                if (flat && i == 2) return null;
            }
            // 每秒至少 10 張才算有持續送出
            return frames >= 0 && (rendered() - frames) * 1000L >= (SystemClock.elapsedRealtime() - time) * 10 ? null : false;
        } catch (Stopped e) {
            throw e;
        } catch (Throwable e) {
            return null;
        }
    }

    /** EXO 送到畫面的張數，-1 = 不知道。 */
    private static int rendered() {
        java.util.function.IntSupplier supplier = PlayStats.rendered;
        return supplier == null ? -1 : supplier.getAsInt();
    }

    private static int[] capture() throws Exception {
        View view = StressTest.onMain(() -> App.activity() == null ? null : video(App.activity().getWindow().getDecorView()));
        if (view == null) return null;
        Bitmap bitmap = Bitmap.createBitmap(160, 90, Bitmap.Config.ARGB_8888);
        if (view instanceof TextureView texture) {
            if (StressTest.onMain(() -> texture.getBitmap(bitmap)) == null) return null;
        } else {
            HandlerThread thread = new HandlerThread("DeviceStressCopy");
            thread.start();
            try {
                CountDownLatch latch = new CountDownLatch(1);
                AtomicReference<Integer> code = new AtomicReference<>(-1);
                PixelCopy.request((SurfaceView) view, bitmap, result -> {
                    code.set(result);
                    latch.countDown();
                }, new Handler(thread.getLooper()));
                if (!latch.await(3, TimeUnit.SECONDS) || code.get() != PixelCopy.SUCCESS) return null;
            } finally {
                thread.quitSafely();
            }
        }
        int[] pixels = new int[160 * 90];
        bitmap.getPixels(pixels, 0, 160, 0, 0, 160, 90);
        bitmap.recycle();
        return pixels;
    }

    private static View video(View view) {
        if (view.getVisibility() != View.VISIBLE) return null;
        if ((view instanceof SurfaceView || view instanceof TextureView) && view.getWidth() > 50) return view;
        if (view instanceof ViewGroup group) for (int i = 0; i < group.getChildCount(); i++) {
            View found = video(group.getChildAt(i));
            if (found != null) return found;
        }
        return null;
    }

    // ---- 記憶體、停頓 ---------------------------------------------------------------------------

    private static void thread(String name, Runnable body) {
        Thread thread = new Thread(body, name);
        thread.setDaemon(true);
        thread.start();
    }

    private static int mainPss() {
        Debug.MemoryInfo info = new Debug.MemoryInfo();
        Debug.getMemoryInfo(info);
        return info.getTotalPss();
    }

    /** 每 15 秒一筆；8 小時約兩千筆。站點程序的數字系統會限制更新頻率（Android 10 以上約 5 分鐘一次）。 */
    private static void sampleLoop() {
        ActivityManager am = (ActivityManager) App.get().getSystemService(Context.ACTIVITY_SERVICE);
        PowerManager power = (PowerManager) App.get().getSystemService(Context.POWER_SERVICE);
        while (running.get()) {
            try {
                int others = 0;
                List<ActivityManager.RunningAppProcessInfo> list = am.getRunningAppProcesses();
                if (list != null) for (ActivityManager.RunningAppProcessInfo item : list) {
                    if (item.pid == Process.myPid()) continue;
                    Debug.MemoryInfo[] info = am.getProcessMemoryInfo(new int[]{item.pid});
                    if (info.length > 0) others += info[0].getTotalPss();
                }
                ActivityManager.MemoryInfo memory = new ActivityManager.MemoryInfo();
                am.getMemoryInfo(memory);
                Runtime runtime = Runtime.getRuntime();
                File[] tasks = new File("/proc/self/task").listFiles();
                samples.add(new Sample(SystemClock.elapsedRealtime(), mainPss(), others, runtime.totalMemory() - runtime.freeMemory(), Debug.getNativeHeapAllocatedSize(), tasks == null ? Thread.activeCount() : tasks.length, memory.availMem,
                        Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q ? power.getCurrentThermalStatus() : 0));
            } catch (Throwable ignored) {
            }
            for (int i = 0; i < 15 && running.get(); i++) SystemClock.sleep(1000);
        }
    }

    private static void watchMain() {
        while (running.get()) {
            CountDownLatch latch = new CountDownLatch(1);
            long start = SystemClock.uptimeMillis();
            App.post(latch::countDown);
            try {
                if (!latch.await(1500, TimeUnit.MILLISECONDS)) {
                    StringBuilder stack = new StringBuilder();
                    for (StackTraceElement e : android.os.Looper.getMainLooper().getThread().getStackTrace()) {
                        if (stack.length() > 1500) break;
                        stack.append(e).append('\n');
                    }
                    while (running.get() && !latch.await(1, TimeUnit.SECONDS)) ;
                    long took = SystemClock.uptimeMillis() - start;
                    stallCount++;
                    if (took > stallMax) {
                        stallMax = took;
                        stallStack = stack.toString();
                    }
                }
                Thread.sleep(300);
            } catch (InterruptedException e) {
                return;
            }
        }
    }

    private static void memoryLine(Stage stage, String name, int before, int after) {
        if (before < 0) return;
        stage.line("%s：%d → %d MB", name, before >> 10, after >> 10);
        if (plan.opens < 15) return; // 次數太少，看不出有沒有一直增加
        if (after - before > Math.max(60 << 10, before * 30 / 100)) stage.bad("%s增加太多，可能沒有釋放", name);
    }

    // ---- 還原與中斷 -----------------------------------------------------------------------------

    private static File stateFile() {
        return new File(App.get().getFilesDir(), "device_stress_state.json");
    }

    private static File reportFile(boolean standby) {
        return new File(App.get().getFilesDir(), standby ? "device_stress_standby.txt" : "device_stress_report.txt");
    }

    private static int originalEngine() {
        return state.get("engine").getAsInt();
    }

    private static void saveOriginal() {
        state = new JsonObject();
        state.addProperty("started", started);
        state.addProperty("plan", plan.name());
        state.addProperty("engine", PlayerSetting.getEngine());
        state.addProperty("render", PlayerSetting.getRender());
        state.addProperty("tunnel", DecodeSetting.isTunnel());
        state.addProperty("videoPrefer", DecodeSetting.isVideoPrefer());
        Config config = VodConfig.get().getConfig();
        state.addProperty("depot", config.getUrl() == null ? "" : config.getUrl());
        state.addProperty("depotName", config.getName() == null ? "" : config.getName());
        state.addProperty("depotType", config.getType());
        state.addProperty("home", VodConfig.get().getHome().getKey());
    }

    private static void restore(JsonObject saved) {
        try {
            PlayerSetting.putEngine(saved.get("engine").getAsInt());
            PlayerSetting.putRender(saved.get("render").getAsInt());
            DecodeSetting.putTunnel(saved.get("tunnel").getAsBoolean());
            DecodeSetting.putVideoPrefer(saved.get("videoPrefer").getAsBoolean());
        } catch (Throwable e) {
            e.printStackTrace();
        }
        restoreWatched();
        try {
            String url = saved.get("depot").getAsString(), home = saved.get("home").getAsString();
            if (url.isEmpty()) return;
            boolean moved = !url.equals(VodConfig.getUrl());
            if (moved) load(url, saved.get("depotName").getAsString(), saved.get("depotType").getAsInt());
            Site site = VodConfig.get().getSite(home);
            if (site.isEmpty() || !moved && home.equals(VodConfig.get().getHome().getKey())) return;
            StressTest.onMain(() -> {
                VodConfig.get().setHomeAuto(site);
                RefreshEvent.home();
                return null;
            });
        } catch (Throwable e) {
            e.printStackTrace();
        }
    }

    /** 測試時放過的那部片，觀看位置放回原本的地方。 */
    private static void restoreWatched() {
        History item = watched;
        watched = null;
        if (item == null) return;
        SystemClock.sleep(1500);
        try {
            AppDatabase.get().getHistoryDao().insertOrUpdate(item);
        } catch (Throwable e) {
            e.printStackTrace();
        }
    }

    /** 試片不要留在觀看紀錄裡。 */
    private static void cleanHistory() {
        try {
            for (History item : AppDatabase.get().getHistoryDao().findAll()) if (StressMedia.isMine(item.getKey())) AppDatabase.get().getHistoryDao().delete(item.getCid(), item.getKey());
            RefreshEvent.history();
        } catch (Throwable e) {
            e.printStackTrace();
        }
    }

    private static String load(String url, String name) throws Exception {
        return load(url, name, 0);
    }

    private static String load(String url, String name, int type) throws Exception {
        CountDownLatch latch = new CountDownLatch(1);
        AtomicReference<String> error = new AtomicReference<>("超過 60 秒");
        App.post(() -> VodConfig.load(Config.find(url, name, type), new Callback() {
            @Override
            public void success() {
                error.set(null);
                latch.countDown();
            }

            @Override
            public void error(String msg) {
                error.set(TextUtils.isEmpty(msg) ? "載入失敗" : msg);
                latch.countDown();
            }
        }));
        latch.await(60, TimeUnit.SECONDS);
        return error.get();
    }

    /**
     * 程式重新打開時呼叫：上次測試沒做完、程式就不見了 ⇒ 還原設定，並把做到哪裡、系統說的原因寫成報告。
     * 不自動接著測：一打開又自己跑起來，使用者會以為壞了。
     */
    public static void recover() {
        if (running.get() || !recovered.compareAndSet(false, true)) return;
        new Thread(() -> {
            File file = stateFile();
            if (!file.exists()) return;
            try {
                // 等目前的倉口先載入完，再換回原本的
                for (int i = 0; i < 60 && VodConfig.get().isLoading(); i++) SystemClock.sleep(500);
                if (running.get()) return;
                JsonObject saved = JsonParser.parseString(read(file)).getAsJsonObject();
                file.delete();
                restore(saved);
                cleanHistory();
                boolean sleep = Plan.STANDBY.name().equals(saved.get("plan").getAsString());
                JsonArray items = saved.has("stages") ? saved.getAsJsonArray("stages") : new JsonArray();
                JsonObject item = new JsonObject();
                item.addProperty("name", saved.has("stage") ? saved.get("stage").getAsString() : "開始");
                item.addProperty("status", BAD);
                item.addProperty("text", "・【有問題】" + (saved.has("standby") ? "待機時程式被關掉" : "做到一半程式被關掉") + "。系統記錄的原因：" + mainExit(saved.get("started").getAsLong())
                        + (saved.has("standby") ? "\n・如果是按電源鍵後盒子自己把程式關掉，這是盒子的行為，程式擋不了" : ""));
                items.add(item);
                saveReport(buildReport(ResUtil.getString(R.string.device_stress_reason_killed), saved, items, true), sleep);
            } catch (Throwable e) {
                file.delete();
                e.printStackTrace();
            }
        }, "DeviceStressRecover").start();
    }

    private static String mainExit(long since) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return "這個 Android 版本沒有記錄";
        String main = App.get().getPackageName();
        for (ApplicationExitInfo info : exits(since)) if (main.equals(info.getProcessName())) return reason(info) + (info.getDescription() == null ? "" : "（" + info.getDescription() + "）");
        return "沒有記錄（可能是斷電或重開機）";
    }

    @androidx.annotation.RequiresApi(Build.VERSION_CODES.R)
    private static List<ApplicationExitInfo> exits(long since) {
        List<ApplicationExitInfo> items = new ArrayList<>();
        try {
            ActivityManager am = (ActivityManager) App.get().getSystemService(Context.ACTIVITY_SERVICE);
            for (ApplicationExitInfo info : am.getHistoricalProcessExitReasons(App.get().getPackageName(), 0, 64)) if (info.getTimestamp() >= since) items.add(info);
        } catch (Throwable ignored) {
        }
        return items;
    }

    @androidx.annotation.RequiresApi(Build.VERSION_CODES.R)
    private static String reason(ApplicationExitInfo info) {
        return switch (info.getReason()) {
            case ApplicationExitInfo.REASON_ANR -> "沒有回應";
            case ApplicationExitInfo.REASON_CRASH -> "程式錯誤";
            case ApplicationExitInfo.REASON_CRASH_NATIVE -> "原生程式錯誤";
            case ApplicationExitInfo.REASON_LOW_MEMORY -> "記憶體不足";
            case ApplicationExitInfo.REASON_SIGNALED -> "被終止（訊號 " + info.getStatus() + "）";
            case ApplicationExitInfo.REASON_EXIT_SELF -> "自己結束";
            case ApplicationExitInfo.REASON_USER_REQUESTED -> "強制停止或從最近使用清單關掉";
            case ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "用掉太多資源";
            case ApplicationExitInfo.REASON_DEPENDENCY_DIED -> "相依的程序結束";
            default -> "其他（代碼 " + info.getReason() + "）";
        };
    }

    // ---- 報告 -----------------------------------------------------------------------------------

    private static String buildReport(String why, JsonObject saved, JsonArray items, boolean killed) {
        SimpleDateFormat format = new SimpleDateFormat("yyyy/MM/dd HH:mm", Locale.TAIWAN);
        long begin = saved.get("started").getAsLong();
        Plan plan = Plan.valueOf(saved.get("plan").getAsString());
        int ok = 0, bad = 0, skip = 0;
        for (JsonElement element : items) {
            if (element.getAsJsonObject().get("name").getAsString().equals("裝置")) continue;
            String status = element.getAsJsonObject().get("status").getAsString();
            if (OK.equals(status)) ok++;
            else if (BAD.equals(status)) bad++;
            else skip++;
        }
        StringBuilder text = new StringBuilder();
        text.append(ResUtil.getString(R.string.device_stress)).append("：").append(planName(plan)).append('\n');
        text.append("開始：").append(format.format(new Date(begin)));
        if (!killed) text.append("，花了 ").append(span(System.currentTimeMillis() - begin));
        text.append('\n').append("結果：通過 ").append(ok).append(" 項，有問題 ").append(bad).append(" 項，未驗證 ").append(skip).append(" 項");
        if (!why.isEmpty()) text.append("\n沒有做完：").append(why);
        for (JsonElement element : items) {
            JsonObject item = element.getAsJsonObject();
            String status = item.get("status").getAsString();
            text.append("\n\n").append(item.get("name").getAsString());
            if (!item.get("name").getAsString().equals("裝置")) text.append("：").append(OK.equals(status) ? "通過" : BAD.equals(status) ? "有問題" : "未驗證");
            text.append('\n').append(item.get("text").getAsString());
        }
        if (!killed) text.append(summary(begin));
        text.append("\n\n這次沒有測到：");
        if (plan != Plan.STANDBY) text.append("\n・待機喚醒（要按電源鍵，請另外選「待機喚醒」測試）");
        text.append("\n・從完全關閉到打開首頁的時間（程式沒辦法自己重開自己，要用電腦連線量）");
        text.append("\n・直播切台（要連別人的直播來源，不適合反覆切換）");
        text.append("\n・聲音聽起來、顏色看起來對不對（要人看）");
        return text.toString();
    }

    private static String summary(long begin) {
        StringBuilder text = new StringBuilder("\n\n整體");
        int main = 0, all = 0, threads = 0, thermal = 0;
        long java = 0, nativeHeap = 0, available = Long.MAX_VALUE;
        synchronized (samples) {
            for (Sample item : samples) {
                main = Math.max(main, item.main);
                all = Math.max(all, item.main + item.others);
                threads = Math.max(threads, item.threads);
                thermal = Math.max(thermal, item.thermal);
                java = Math.max(java, item.java);
                nativeHeap = Math.max(nativeHeap, item.nativeHeap);
                available = Math.min(available, item.available);
            }
        }
        if (main > 0) text.append(String.format(Locale.TAIWAN, "\n・記憶體最高：主程式 %d MB，全部程序 %d MB，Java %d MB，原生 %d MB；系統可用最低 %d MB\n・執行緒最多 %d 條，溫度狀態最高 %d（0 是正常，3 以上會降速）", main >> 10, all >> 10, java >> 20, nativeHeap >> 20, available >> 20, threads, thermal));
        text.append(stallCount == 0 ? "\n・畫面沒有停頓超過 1.5 秒" : String.format(Locale.TAIWAN, "\n・畫面停頓超過 1.5 秒 %d 次，最久 %.1f 秒%s", stallCount, stallMax / 1000f, stallMax >= 5000 ? "（有問題：超過 5 秒，系統會當成沒有回應）" : ""));
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Map<String, Integer> counts = new TreeMap<>();
            for (ApplicationExitInfo info : exits(begin)) {
                String process = info.getProcessName().replace(App.get().getPackageName(), "");
                counts.merge((process.isEmpty() ? "主程式" : "站點程序 " + process) + " " + reason(info), 1, Integer::sum);
            }
            if (counts.isEmpty()) text.append("\n・測試中沒有程序被關掉");
            else for (Map.Entry<String, Integer> item : counts.entrySet()) text.append("\n・").append(item.getKey()).append(" ").append(item.getValue()).append(" 次").append(item.getKey().contains("訊號 9") && item.getKey().startsWith("站點") ? "（閒置時程式自己收掉來省記憶體也算在內）" : "");
        }
        return text.toString();
    }

    public static String planName(Plan plan) {
        return switch (plan) {
            case SHORT -> ResUtil.getString(R.string.device_stress_short);
            case STANDARD -> ResUtil.getString(R.string.device_stress_standard);
            case LONG -> ResUtil.getString(R.string.device_stress_overnight);
            case STANDBY -> ResUtil.getString(R.string.device_stress_sleep);
            case CI -> "模擬器驗證";
        };
    }

    private static String span(long ms) {
        long seconds = ms / 1000;
        if (seconds < 100) return seconds + " 秒";
        long minutes = Math.round(seconds / 60.0);
        return minutes < 60 ? minutes + " 分鐘" : minutes / 60 + " 小時 " + minutes % 60 + " 分鐘";
    }

    private static void saveReport(String text, boolean standby) {
        write(reportFile(standby), text);
        ProblemLog.reportText(ErrorCode.DEVICE_STRESS, stallStack.isEmpty() ? text : text + "\n\n最久那次停頓時主執行緒在做：\n" + stallStack, "kind", String.valueOf(System.currentTimeMillis()));
        if (!ci) return;
        try {
            File dir = App.get().getExternalFilesDir(null);
            write(new File(dir, "device_stress.txt"), text + "\n\n" + stallStack);
            write(new File(dir, "device_stress.done"), "");
        } catch (Throwable ignored) {
        }
    }

    private static void saveState() {
        write(stateFile(), state.toString());
    }

    private static void write(File file, String text) {
        try {
            File temp = new File(file.getPath() + ".tmp");
            try (FileOutputStream out = new FileOutputStream(temp)) {
                out.write(text.getBytes(StandardCharsets.UTF_8));
                out.getFD().sync();
            }
            temp.renameTo(file);
        } catch (Throwable e) {
            e.printStackTrace();
        }
    }

    private static String read(File file) {
        try {
            return file.exists() ? new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8) : "";
        } catch (Throwable e) {
            return "";
        }
    }

    // ---- 疊在畫面上的說明、按鍵停止 -------------------------------------------------------------

    private static final String BANNER = "device_stress_banner";

    /** App.onActivityResumed 呼叫：測試中的每一頁都要看得到「正在測試」，按任何鍵都能停。 */
    public static void onResumed(Activity activity) {
        if (!running.get()) {
            recover();
            return;
        }
        showBanner(activity);
        Window window = activity.getWindow();
        catchBack(activity);
        if (!(window.getCallback() instanceof Keys)) window.setCallback(new Keys(window.getCallback()));
    }

    private static void showBanner(Activity activity) {
        if (!running.get() || activity instanceof com.fongmi.android.tv.ui.activity.DeviceStressActivity) return;
        ViewGroup root = (ViewGroup) activity.getWindow().getDecorView();
        TextView view = root.findViewWithTag(BANNER);
        if (view == null) {
            view = new TextView(activity);
            view.setTag(BANNER);
            view.setTextColor(Color.WHITE);
            view.setBackgroundColor(0xB0000000);
            view.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
            int pad = Math.round(12 * activity.getResources().getDisplayMetrics().density);
            view.setPadding(pad, pad, pad, pad);
            view.setKeepScreenOn(true);
            FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.START);
            params.setMargins(pad * 2, pad * 2, pad * 2, 0);
            root.addView(view, params);
        }
        boolean big = asking;
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, big ? 32 : 16);
        view.setGravity(big ? Gravity.CENTER : Gravity.START);
        FrameLayout.LayoutParams params = (FrameLayout.LayoutParams) view.getLayoutParams();
        params.gravity = big ? Gravity.CENTER : Gravity.TOP | Gravity.START;
        view.setLayoutParams(params);
        view.setText(big ? ResUtil.getString(R.string.device_stress_ask, progress.substring(progress.lastIndexOf('\n') + 1)) : ResUtil.getString(R.string.device_stress_banner, progress));
    }

    /** Android 13 以上的返回鍵不一定會經過按鍵分派（小米盒子 5 Max 是 Android 14），另外攔。主執行緒。 */
    private static final Map<Activity, Runnable> backs = new java.util.WeakHashMap<>();

    public static void catchBack(Activity activity) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU || !running.get() || backs.containsKey(activity)) return;
        android.window.OnBackInvokedCallback callback = () -> stop(ResUtil.getString(R.string.self_test_reason_key, "BACK"));
        android.window.OnBackInvokedDispatcher dispatcher = activity.getOnBackInvokedDispatcher();
        dispatcher.registerOnBackInvokedCallback(android.window.OnBackInvokedDispatcher.PRIORITY_OVERLAY, callback);
        backs.put(activity, () -> dispatcher.unregisterOnBackInvokedCallback(callback));
    }

    private static void releaseBack() {
        for (Runnable release : new ArrayList<>(backs.values())) release.run();
        backs.clear();
    }

    private static void hideBanner(Activity activity) {
        if (activity == null) return;
        ViewGroup root = (ViewGroup) activity.getWindow().getDecorView();
        View view = root.findViewWithTag(BANNER);
        if (view != null) root.removeView(view);
    }

    /** 測試中收到按鍵：是遙控器就停止測試，並把按鍵吃掉。回傳 true = 已處理。 */
    public static boolean onKey(KeyEvent event) {
        if (!running.get()) return false;
        int code = event.getKeyCode();
        if (!RemoteKey.isRemote(code)) return false;
        if (event.getAction() == KeyEvent.ACTION_DOWN && RemoteKey.isReal(event)) stop(ResUtil.getString(R.string.self_test_reason_key, KeyEvent.keyCodeToString(code).replace("KEYCODE_", "")));
        return true;
    }

    /** 站點視窗、播放頁自己的按鍵處理都在這之後，不用每一頁各改一次。 */
    @android.annotation.SuppressLint("RestrictedApi")
    private static final class Keys extends androidx.appcompat.view.WindowCallbackWrapper {

        Keys(Window.Callback base) {
            super(base);
        }

        @Override
        public boolean dispatchKeyEvent(KeyEvent event) {
            return onKey(event) || super.dispatchKeyEvent(event);
        }

        @Override
        public boolean dispatchTouchEvent(MotionEvent event) {
            if (!running.get()) return super.dispatchTouchEvent(event);
            if (event.getAction() == MotionEvent.ACTION_UP && !ci) stop(ResUtil.getString(R.string.self_test_reason_touch));
            return true;
        }
    }
}
