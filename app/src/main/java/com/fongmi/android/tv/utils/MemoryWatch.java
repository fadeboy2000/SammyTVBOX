package com.fongmi.android.tv.utils;

import android.app.Activity;
import android.app.ActivityManager;
import android.app.ApplicationExitInfo;
import android.content.Context;
import android.os.Build;
import android.os.Debug;
import android.os.SystemClock;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.api.loader.BaseLoader;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * 記憶體看守與「程式被關掉」紀錄（2026-12-19，Mina：搜尋到一半跳回空白搜尋頁、
 * 在設定裡只是上下移動就跳回首頁）。
 *
 * <p>這兩種現象都是整個程式在前景被關掉、系統只把底下那一頁重建回來。可能的原因有
 * 記憶體不足被系統收掉、站點程式自己結束程式（System.exit）或站點原生程式崩潰。</p>
 *
 * <ul>
 *   <li>每分鐘：記錄一次目前畫面與記憶體用量到 filesDir/heartbeat.json，並釋放閒置的站點
 *       （{@link BaseLoader#trim}）。系統說記憶體不足時（{@link #onTrimMemory}）立刻放。</li>
 *   <li>下次程式啟動：上一次的紀錄還很新、而且當時在前景 ⇒ 判定為「前景被關掉」，
 *       原因（Android 11 以上由系統提供；以下用當時的記憶體狀況推斷）寫進 filesDir/exit_log.txt，
 *       並在第一個畫面出現時用一行提示告訴使用者。</li>
 * </ul>
 */
public final class MemoryWatch {

    private static final String BEAT = "heartbeat.json";
    private static final String LOG = "exit_log.txt";
    private static final long TICK = 60 * 1000L;
    /** 上次紀錄在這段時間內 ⇒ 程式是突然沒了（不是使用者很久以前關的）。 */
    private static final long FRESH = 3 * 60 * 1000L;
    /** 剩餘記憶體低於這個值就當成吃緊（MB）。 */
    private static final long LOW_AVAIL_MB = 200;
    private static final long LOW_RAM_TOTAL_BYTES = 2L * 1024 * 1024 * 1024;

    private static final Runnable tick = MemoryWatch::tick;
    private static final Runnable beatSoon = () -> Task.execute(() -> beat(false));
    private static volatile String pendingNotice;
    private static volatile boolean lastDeathMemory;
    private static Boolean lowRam;

    private MemoryWatch() {
    }

    /** App.onCreate 最早呼叫（要在 SpiderGuard.onProcessStart 之前，才能看到上次進行中的站點檔案）。 */
    public static void onProcessStart() {
        try {
            inspectLastRun();
        } catch (Throwable e) {
            e.printStackTrace();
        }
        App.post(tick, TICK);
    }

    /** 上一次程式是不是因為記憶體不足被關掉（是的話，當時進行中的站點不記點，它們是被連累的）。 */
    public static boolean lastDeathWasMemory() {
        return lastDeathMemory;
    }

    /**
     * 上一次程式結束有沒有可能是站點造成的。系統明確說是別的原因（使用者或盒子強制停止、訊號 9、記憶體不足、
     * 沒有回應……）就回傳 false；舊版系統查不到原因時當成有可能（只影響「改到站點程序裡跑」，沒有副作用）。
     */
    public static boolean lastExitMaybeSpider() {
        String reason = systemReason();
        if (reason == null) return true;
        if (reason.equals("native") || reason.equals("crash") || reason.equals("exit")) return true;
        return reason.startsWith("signal(") && !reason.equals("signal(9)");
    }

    // ---- 待機（2026-12-20，Mina：不管哪一頁，按電源鍵後程式就不正常關閉） -----------------------

    private static final String FATAL = "fatal.txt";
    private static final long FATAL_FRESH = 24 * 60 * 60 * 1000L;
    private static volatile String pendingFatal;

    private static volatile String lastResumed;
    private static volatile String restorePage;

    /**
     * 上次是被電視盒待機時關掉的：回傳當時所在的頁面（VideoActivity／LiveActivity…），只回傳一次。
     * 首頁據此直接回到剛才的影片或直播，效果上等於「待機前的狀態保留下來」（2026-12-21，Mina 影片：
     * 小米盒子按電源鍵待機，醒來回到小米桌面，再開程式是從頭啟動）。
     */
    public static String consumeRestorePage() {
        String page = restorePage;
        restorePage = null;
        return page;
    }

    private static String pageOf(JsonObject last) {
        if (last.has("lastPage")) return last.get("lastPage").getAsString();
        return last.has("page") ? last.get("page").getAsString() : "";
    }

    /** 螢幕現在是不是亮著（待機中回傳 false）。讀不到時當成亮著。 */
    public static boolean isInteractive() {
        try {
            android.os.PowerManager pm = (android.os.PowerManager) App.get().getSystemService(Context.POWER_SERVICE);
            return pm == null || pm.isInteractive();
        } catch (Throwable e) {
            return true;
        }
    }

    // ---- 播放中被關掉（2026-12-20，Mina：看到一半出現站點「拉取 SO」提示、有傳輸，之後黑屏，
    //      一陣子後回到首頁說程式被系統關閉） -------------------------------------------------------
    // 站點在播放途中下載並載入自己的原生程式（.so），可能吃掉大量記憶體或在原生層崩潰，Java 層攔不到。
    // 能做的是事後抓兇手：心跳記下正在播放的站點；播放中程式被關掉 ⇒ 該站點記兩筆播放失敗，
    // 播放評分（★）下降，之後同一部片自動換站時排到後面，不會一直選到它。

    private static volatile String playing;

    /** 起播成功時記下站點 key；離開播放（reset）時傳 null。 */
    public static void setPlaying(String siteKey) {
        String old = playing;
        playing = siteKey;
        if (siteKey != null && !siteKey.equals(old)) Task.execute(() -> beat(false));
    }

    private static boolean isPlayerPage(Activity activity) {
        return activity != null && isPlayerPage(activity.getClass().getSimpleName());
    }

    /** 播放頁（點播）：只有被關掉時停在這裡，才算「播放中被關掉」。 */
    private static boolean isPlayerPage(String page) {
        return "VideoActivity".equals(page);
    }

    /** 系統熄屏（待機）：記一次狀態，並把能放的都放掉，讓程式在待機時小一點、不容易被系統收掉。 */
    public static void onScreenOff() {
        // 直接在這裡寫（不丟到背景）：有些電視盒一待機就把程式關掉，排隊的工作來不及寫
        beat(false);
        try {
            BaseLoader.get().trim(true);
        } catch (Throwable ignored) {
        }
        try {
            // 搜尋用的站點程序整個關掉（沒有在搜尋時）
            com.fongmi.android.tv.api.remote.SpiderRemote.get().shutdown();
        } catch (Throwable ignored) {
        }
        try {
            com.fongmi.android.tv.player.PlayerManager.onLowMemory();
        } catch (Throwable ignored) {
        }
        try {
            com.bumptech.glide.Glide.get(App.get()).clearMemory();
        } catch (Throwable ignored) {
        }
    }

    public static void onScreenOn() {
        Task.execute(() -> beat(false));
        // 醒來後 20 秒檢查：熄屏時本程式在前景、程式也還活著，卻一直沒回到畫面上 ⇒ 被移到後面或頁面被結束了。
        // 上傳流水帳（E109），才知道是誰把它弄走的。
        wakeAt = SystemClock.elapsedRealtime();
        App.removeCallbacks(wakeCheck);
        App.post(wakeCheck, 20_000);
    }

    private static volatile long wakeAt;
    private static volatile long resumedAt;
    private static final Runnable wakeCheck = () -> {
        try {
            if (!BootSession.screenOffInFront()) return;
            if (resumedAt >= wakeAt) return;
            if (!isInteractive()) return;
            com.fongmi.android.tv.utils.problem.ProblemLog.reportText(com.fongmi.android.tv.utils.problem.ErrorCode.WAKE_NOT_FRONT,
                    "life trace:\n" + LifeTrace.text(), "lastPage", lastResumed == null ? "" : lastResumed);
        } catch (Throwable ignored) {
        }
    };

    /** 程式要閃退了（SpiderCrashGuard 最後一關）：把錯誤寫下來，下次開啟時顯示。 */
    public static void onFatal(Thread thread, Throwable error) {
        try {
            java.io.StringWriter writer = new java.io.StringWriter();
            error.printStackTrace(new java.io.PrintWriter(writer));
            Activity activity = App.activity();
            String time = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(new Date());
            String text = "Build: " + com.fongmi.android.tv.BuildConfig.VERSION_NAME + "\nTime: " + time
                    + "\nScreen: " + (isInteractive() ? "on" : "off (standby)")
                    + "\nPage: " + (activity == null ? "(background)" : activity.getClass().getSimpleName())
                    + "\nThread: " + thread.getName() + "\n\n" + writer;
            write(new File(App.get().getFilesDir(), FATAL), text, false);
        } catch (Throwable ignored) {
        }
    }

    /** 第一個畫面出現時呼叫：有「剛才被關掉」的提示就顯示一次。 */
    public static void onActivityResumed(Activity activity) {
        lastResumed = activity.getClass().getSimpleName();
        resumedAt = SystemClock.elapsedRealtime();
        String fatal = pendingFatal;
        if (fatal != null) {
            pendingFatal = null;
            pendingNotice = null;
            App.post(() -> showFatal(activity, fatal), 800);
            return;
        }
        String notice = pendingNotice;
        if (notice == null) return;
        pendingNotice = null;
        App.post(() -> Notify.show(notice), 800);
    }

    /** 畫面離開時稍後補記一次（讓紀錄知道已經不在前景）。 */
    public static void onActivityPaused() {
        App.post(beatSoon, 2000);
    }

    /** App.onTrimMemory：系統說記憶體不足就先放閒置站點。 */
    public static void onTrimMemory(int level) {
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) BaseLoader.get().trim(true);
    }

    public static boolean isLowRamDevice() {
        if (lowRam != null) return lowRam;
        try {
            ActivityManager am = (ActivityManager) App.get().getSystemService(Context.ACTIVITY_SERVICE);
            ActivityManager.MemoryInfo info = new ActivityManager.MemoryInfo();
            am.getMemoryInfo(info);
            lowRam = info.totalMem > 0 && info.totalMem < LOW_RAM_TOTAL_BYTES;
        } catch (Throwable e) {
            lowRam = false;
        }
        return lowRam;
    }

    private static void tick() {
        App.post(tick, TICK);
        Task.execute(() -> {
            boolean pressure = beat(true);
            BaseLoader.get().trim(pressure);
        });
    }

    /** 寫一次紀錄。@return 現在記憶體是否吃緊 */
    private static synchronized boolean beat(boolean fromTick) {
        try {
            ActivityManager am = (ActivityManager) App.get().getSystemService(Context.ACTIVITY_SERVICE);
            ActivityManager.MemoryInfo info = new ActivityManager.MemoryInfo();
            am.getMemoryInfo(info);
            Runtime rt = Runtime.getRuntime();
            long javaUsed = (rt.totalMemory() - rt.freeMemory()) >> 20;
            long javaMax = rt.maxMemory() >> 20;
            long nativeUsed = Debug.getNativeHeapAllocatedSize() >> 20;
            long avail = info.availMem >> 20;
            Activity activity = App.activity();
            int[] spiders = BaseLoader.get().counts();
            JsonObject object = new JsonObject();
            object.addProperty("time", System.currentTimeMillis());
            object.addProperty("up", SystemClock.elapsedRealtime());
            object.addProperty("fg", activity != null);
            boolean screen = isInteractive();
            object.addProperty("screen", screen);
            // 熄屏那一刻本程式在前景（按電源鍵時正開著這個程式）
            object.addProperty("standbyFg", !screen && BootSession.screenOffInFront());
            try {
                Debug.MemoryInfo mi = new Debug.MemoryInfo();
                Debug.getMemoryInfo(mi);
                object.addProperty("pss", mi.getTotalPss() >> 10);
            } catch (Throwable ignored) {
            }
            object.addProperty("page", activity == null ? "" : activity.getClass().getSimpleName());
            // 最後一個顯示過的頁面（待機時頁面已暫停，page 會是空的；要還原就靠這個）
            if (lastResumed != null) object.addProperty("lastPage", lastResumed);
            // 只有正在播放頁時才記「正在播放的站點」：離開播放頁後 playing 可能還留著，
            // 以前在搜尋頁被關掉也會怪到剛才播放的站點、提示「已調低這個站點的優先順序」（Mina 2026-12-22）
            String play = playing;
            if (play != null && isPlayerPage(activity)) object.addProperty("playing", play);
            object.addProperty("java", javaUsed);
            object.addProperty("javaMax", javaMax);
            object.addProperty("native", nativeUsed);
            object.addProperty("avail", avail);
            object.addProperty("total", info.totalMem >> 20);
            object.addProperty("low", info.lowMemory);
            int threads = ThreadWatch.count();
            object.addProperty("threads", threads);
            // 執行緒太多也算吃緊（b116 pthread_create 閃退）：放掉閒置站點，並記一次是誰開的。
            if (threads > ThreadWatch.HIGH) ThreadWatch.dump("high thread count on tick");
            object.addProperty("jar", spiders[0]);
            object.addProperty("js", spiders[1]);
            object.addProperty("py", spiders[2]);
            write(new File(App.get().getFilesDir(), BEAT), object.toString(), false);
            return info.lowMemory || avail < LOW_AVAIL_MB || javaUsed * 100 > javaMax * 85 || threads > ThreadWatch.HIGH;
        } catch (Throwable e) {
            return false;
        }
    }

    /** 上次閃退的錯誤內容：可複製，方便傳給開發者（電視上沒辦法選取長文字）。 */
    private static void showFatal(Activity activity, String text) {
        try {
            if (activity.isFinishing() || activity.isDestroyed()) return;
            new androidx.appcompat.app.AlertDialog.Builder(activity)
                    .setTitle("上次程式出錯關閉")
                    .setMessage(text)
                    .setPositiveButton(com.fongmi.android.tv.R.string.crash_details_copy, (dialog, which) -> Util.copy(text))
                    .setNegativeButton(com.fongmi.android.tv.R.string.crash_details_close, null)
                    .show();
        } catch (Throwable e) {
            e.printStackTrace();
        }
    }

    private static void inspectFatal() {
        try {
            File file = new File(App.get().getFilesDir(), FATAL);
            if (!file.exists()) return;
            String text = new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
            boolean fresh = System.currentTimeMillis() - file.lastModified() < FATAL_FRESH;
            file.delete();
            appendLog("fatal: " + text.replace('\n', ' '));
            boolean background = text.contains("Screen: off") || text.contains("Page: (background)");
            if (fresh) com.fongmi.android.tv.utils.problem.ProblemLog.reportText(background ? com.fongmi.android.tv.utils.problem.ErrorCode.APP_CRASH_BACKGROUND : com.fongmi.android.tv.utils.problem.ErrorCode.APP_CRASH, text, "kind", firstLine(text));
            // 前景閃退已經有錯誤畫面；只有待機或背景時的閃退（沒有畫面、程式直接不見）才在下次開啟時顯示
            if (fresh && (text.contains("Screen: off") || text.contains("Page: (background)"))) pendingFatal = text;
        } catch (Throwable ignored) {
        }
    }

    private static void inspectLastRun() throws Exception {
        inspectFatal();
        File file = new File(App.get().getFilesDir(), BEAT);
        if (!file.exists()) return;
        String text = new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
        file.delete();
        JsonObject last = JsonParser.parseString(text).getAsJsonObject();
        long age = System.currentTimeMillis() - last.get("time").getAsLong();
        if (age < 0 || age > FATAL_FRESH) return;
        boolean fg = last.has("fg") && last.get("fg").getAsBoolean();
        boolean standby = last.has("standbyFg") && last.get("standbyFg").getAsBoolean();
        String time = new SimpleDateFormat("MM-dd HH:mm:ss", Locale.US).format(new Date());
        // issue 13 b127 複審 P2：待機和前景共用同一個退出過濾。先看系統記錄的上次結束是不是「強制停止」
        // （reason 10／11），是的話兩條路都不當成「被系統殺掉」：
        //   • 當時在前景（或熄屏那一刻在前景）：小米盒子按電源鍵當下就把前景程式強制停止（b129 E108，
        //     連熄屏通知都還沒送出），記 E108，開啟時回到剛才的頁面；「待機」字樣只在有熄屏證據時才說。
        //   • 不在前景：使用者自己去設定裡停的（CI 的 am force-stop 也是），不提示也不上傳。
        if (forceStoppedSince(last.get("time").getAsLong())) {
            if (!fg && !standby) {
                appendLog(time + " stopped by user");
                return;
            }
            restorePage = pageOf(last);
            appendLog(time + " force-stopped in foreground standby=" + standby + " desc=" + systemDescription() + " last=" + text);
            com.fongmi.android.tv.utils.problem.ProblemLog.reportText(com.fongmi.android.tv.utils.problem.ErrorCode.FORCE_STOPPED_FG, "last heartbeat: " + text + "\nsystem desc: " + systemDescription() + "\n\nlife trace:\n" + LifeTrace.text(), "kind", standby ? "standby" : "fg-no-screen-off", "lastPage", restorePage);
            String hint = restoreHint(restorePage);
            if (standby) pendingNotice = "剛才待機時程式被關閉了" + hint;
            else if (!hint.isEmpty()) pendingNotice = "上次程式被盒子關閉" + hint;
            return;
        }
        // 待機中被關掉：熄屏那一刻在前景，而且這段期間沒有正常結束。待機可能很久，所以不看 FRESH，看一天內。
        if (standby && pendingFatal == null) {
            String reason = systemReason();
            appendLog(time + " killed in standby reason=" + reason + " last=" + text);
            com.fongmi.android.tv.utils.problem.ProblemLog.reportText(com.fongmi.android.tv.utils.problem.ErrorCode.KILLED_STANDBY, "last heartbeat: " + text + "\nsystem desc: " + systemDescription() + "\n\nlife trace:\n" + LifeTrace.text(), "reason", String.valueOf(reason));
            restorePage = pageOf(last);
            pendingNotice = "剛才待機時程式被系統關閉" + (last.has("avail") ? "（當時剩 " + last.get("avail").getAsLong() + "MB，程式用 " + (last.has("pss") ? last.get("pss").getAsLong() + "MB" : "?") + "）" : "") + restoreHint(restorePage);
            return;
        }
        if (age > FRESH || !fg) return;
        String reason = systemReason();
        long avail = last.has("avail") ? last.get("avail").getAsLong() : -1;
        boolean lowNow = last.has("low") && last.get("low").getAsBoolean();
        boolean inflight = new File(App.get().getFilesDir(), "spider_inflight.json").exists();
        String kind;
        if (reason != null) kind = reason;
        else if (lowNow || (avail >= 0 && avail < LOW_AVAIL_MB)) kind = "memory?";
        else if (inflight) kind = "spider?";
        else kind = "unknown";
        // 強制停止已在上面處理；這裡保險再擋一次（systemReason 與 forceStoppedSince 時間窗不同）
        if (kind.equals("reason10") || kind.equals("reason11")) {
            appendLog(time + " stopped by user reason=" + kind);
            return;
        }
        // 只有系統明確說是記憶體不足才算（推測的「memory?」不算），避免把站點的錯誤一律當成被連累
        lastDeathMemory = kind.equals("memory");
        // 系統原因和站點歸因分開（issue 13 b127 複審 P2）：記憶體不足、訊號（含 signal(9) 被系統殺）、ANR、
        // 不明原因都是系統層面的，不扣站點分；只有可能是站點造成的（native／crash／站點執行中）才算一次嫌疑，
        // 同一站 24 小時內第二次才扣分（一次 failure，不再一次扣兩筆）。
        String lastPageName = last.has("page") ? last.get("page").getAsString() : "";
        String play = last.has("playing") && isPlayerPage(lastPageName) ? last.get("playing").getAsString() : null;
        boolean penalized = false;
        if (play != null && !play.isEmpty() && siteSuspect(kind)) penalized = strike(play);
        appendLog(time + " killed=" + kind + " inflight=" + inflight + " penalized=" + penalized + " last=" + text);
        String code = kind.equals("memory") ? com.fongmi.android.tv.utils.problem.ErrorCode.KILLED_MEMORY : kind.equals("anr") ? com.fongmi.android.tv.utils.problem.ErrorCode.APP_ANR : com.fongmi.android.tv.utils.problem.ErrorCode.KILLED_FOREGROUND;
        String inflightText = "";
        try {
            File spider = new File(App.get().getFilesDir(), "spider_inflight.json");
            if (spider.exists()) inflightText = new String(Files.readAllBytes(spider.toPath()), StandardCharsets.UTF_8);
        } catch (Throwable ignored) {
        }
        com.fongmi.android.tv.utils.problem.ProblemLog.reportText(code, "last heartbeat: " + text + (inflightText.isEmpty() ? "" : "\nspiders in flight: " + inflightText) + "\nsystem desc: " + systemDescription() + "\n\nlife trace:\n" + LifeTrace.text() + systemTrace(),
                "kind", kind, "lastPage", last.has("page") ? last.get("page").getAsString() : "", "playing", play == null ? "" : play, "penalized", String.valueOf(penalized));
        if (play != null && !play.isEmpty()) com.fongmi.android.tv.utils.problem.ProblemLog.report(com.fongmi.android.tv.utils.problem.ErrorCode.VOD_KILLED_PLAYING, null, "site", play, "kind", kind);
        pendingNotice = notice(kind, avail) + (penalized ? siteName(play) : "");
    }

    private static final long STRIKE_WINDOW = 24 * 60 * 60 * 1000L;

    /** 這種結束原因可能是站點造成的嗎？系統層面的原因（記憶體、訊號、ANR、不明）一律不算。 */
    private static boolean siteSuspect(String kind) {
        return kind.equals("native") || kind.equals("crash") || kind.equals("exit") || kind.equals("spider?");
    }

    /** 記一次嫌疑；同一站 24 小時內已有一次 ⇒ 扣分一次並清掉紀錄，回傳 true。 */
    private static boolean strike(String site) {
        String key = "kill_strike_" + site;
        long now = System.currentTimeMillis();
        long prev = com.github.catvod.utils.Prefers.getLong(key, 0);
        if (prev > 0 && now - prev < STRIKE_WINDOW) {
            com.github.catvod.utils.Prefers.remove(key);
            com.fongmi.android.tv.api.source.SiteScore.failure(site);
            return true;
        }
        com.github.catvod.utils.Prefers.put(key, now);
        return false;
    }

    private static String firstLine(String text) {
        int i = text.indexOf("\n\n");
        String rest = i >= 0 ? text.substring(i + 2) : text;
        int j = rest.indexOf('\n');
        return j >= 0 ? rest.substring(0, j) : rest;
    }

    /** 「（播放「站名」時，已調低這個站點的優先順序）」；找不到站點名稱就只寫 key。 */
    private static String siteName(String key) {
        String name = key;
        try {
            com.fongmi.android.tv.bean.Site site = com.fongmi.android.tv.api.config.VodConfig.get().getSite(key);
            if (site != null && site.getName() != null && !site.getName().isEmpty()) name = site.getName();
        } catch (Throwable ignored) {
        }
        return "（播放「" + name + "」時，已調低這個站點的優先順序）";
    }

    private static String notice(String kind, long avail) {
        if (kind.equals("memory")) return "剛才記憶體不足，程式被系統關閉後重新開啟" + (avail >= 0 ? "（當時剩 " + avail + "MB）" : "");
        if (kind.startsWith("memory")) return "剛才程式被關閉後重新開啟（可能是記憶體不足" + (avail >= 0 ? "，當時剩 " + avail + "MB" : "") + "）";
        if (kind.startsWith("signal")) return "剛才程式被系統關閉，已重新開啟";
        if (kind.startsWith("spider") || kind.equals("exit")) return "剛才站點程式讓 App 關閉，已重新開啟";
        if (kind.equals("native")) return "剛才站點或播放元件出錯，App 已重新開啟";
        return "剛才 App 意外關閉，已重新開啟";
    }

    /**
     * 系統記錄的「主程式」上一次結束（2026-12-22 起搜尋站點在另一個程序 :spider 裡跑，
     * 那個程序被站點弄掛也會留紀錄；只取主程式自己的，免得把站點程序的結束誤當成 App 被關）。
     */
    @androidx.annotation.RequiresApi(Build.VERSION_CODES.R)
    private static ApplicationExitInfo lastMainExit() {
        ActivityManager am = (ActivityManager) App.get().getSystemService(Context.ACTIVITY_SERVICE);
        List<ApplicationExitInfo> list = am.getHistoricalProcessExitReasons(App.get().getPackageName(), 0, 16);
        if (list == null) return null;
        String main = App.get().getPackageName();
        for (ApplicationExitInfo info : list) if (main.equals(info.getProcessName())) return info;
        return null;
    }

    /**
     * Android 11 以上：原生崩潰（tombstone）或 ANR 時系統留下的追蹤內容，最多 60KB。
     * 這是找出「哪個站點的原生程式把 App 弄掛」最直接的資料；Android 9 的盒子沒有。
     */
    private static String systemTrace() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return "";
        try {
            ApplicationExitInfo info = lastMainExit();
            if (info == null) return "";
            if (System.currentTimeMillis() - info.getTimestamp() > FRESH) return "";
            StringBuilder sb = new StringBuilder("\nsystem exit: reason=").append(info.getReason()).append(" status=").append(info.getStatus()).append(" desc=").append(info.getDescription()).append('\n');
            try (java.io.InputStream in = info.getTraceInputStream()) {
                if (in == null) return sb.toString();
                byte[] buf = new byte[60 * 1024];
                int n = 0, r;
                while (n < buf.length && (r = in.read(buf, n, buf.length - n)) > 0) n += r;
                boolean text = info.getReason() == ApplicationExitInfo.REASON_ANR;
                sb.append("--- system trace ---\n");
                if (text) sb.append(new String(buf, 0, n, StandardCharsets.UTF_8));
                else sb.append(printable(buf, n));
            }
            return sb.toString();
        } catch (Throwable e) {
            return "";
        }
    }

    /** 原生崩潰的 tombstone 是 protobuf：只留可讀的字串（函式庫路徑、函式名、訊號），不用解析也看得懂。 */
    private static String printable(byte[] buf, int n) {
        StringBuilder sb = new StringBuilder();
        StringBuilder run = new StringBuilder();
        for (int i = 0; i < n; i++) {
            int c = buf[i] & 0xff;
            if (c >= 0x20 && c < 0x7f) {
                run.append((char) c);
            } else {
                if (run.length() >= 6) sb.append(run).append('\n');
                run.setLength(0);
            }
        }
        if (run.length() >= 6) sb.append(run).append('\n');
        return sb.toString();
    }

    private static String restoreHint(String page) {
        if ("VideoActivity".equals(page)) return "，已回到剛才的影片";
        if ("LiveActivity".equals(page)) return "，已回到剛才的直播";
        return "";
    }

    /** 系統對上一次結束的文字說明（例如是誰要求停止的），診斷用；沒有就空字串。 */
    private static String systemDescription() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return "";
        try {
            ApplicationExitInfo info = lastMainExit();
            if (info == null) return "";
            return "reason=" + info.getReason() + " status=" + info.getStatus() + " importance=" + info.getImportance() + " desc=" + info.getDescription();
        } catch (Throwable e) {
            return "";
        }
    }

    /** Android 11 以上：系統記錄的上一次結束原因。 */
    /** 系統記錄的上一次結束是「強制停止」（使用者要求／被其他程式停止），而且發生在 since 之後。 */
    private static boolean forceStoppedSince(long since) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return false;
        try {
            ApplicationExitInfo info = lastMainExit();
            if (info == null) return false;
            if (info.getTimestamp() < since - 5000) return false;
            int reason = info.getReason();
            return reason == ApplicationExitInfo.REASON_USER_REQUESTED || reason == ApplicationExitInfo.REASON_USER_STOPPED;
        } catch (Throwable e) {
            return false;
        }
    }

    private static String systemReason() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null;
        try {
            ApplicationExitInfo info = lastMainExit();
            if (info == null) return null;
            if (System.currentTimeMillis() - info.getTimestamp() > FRESH) return null;
            switch (info.getReason()) {
                case ApplicationExitInfo.REASON_LOW_MEMORY:
                    return "memory";
                case ApplicationExitInfo.REASON_CRASH_NATIVE:
                    return "native";
                case ApplicationExitInfo.REASON_EXIT_SELF:
                    return "exit";
                case ApplicationExitInfo.REASON_CRASH:
                    return "crash";
                case ApplicationExitInfo.REASON_ANR:
                    return "anr";
                case ApplicationExitInfo.REASON_SIGNALED:
                    // 低記憶體殺手在部分機型是用訊號直接殺，會記成 SIGNALED
                    // issue 13 P2：訊號本身不能證明是記憶體不足（使用者強制停止、系統更新也會），只記原訊號，不當成記憶體不足
                    return "signal(" + info.getStatus() + ")";
                default:
                    return "reason" + info.getReason();
            }
        } catch (Throwable e) {
            return null;
        }
    }

    private static void appendLog(String line) {
        try {
            File file = new File(App.get().getFilesDir(), LOG);
            boolean append = file.exists() && file.length() < 32 * 1024;
            write(file, line + "\n", append);
        } catch (Throwable ignored) {
        }
    }

    private static void write(File file, String text, boolean append) throws Exception {
        try (FileOutputStream out = new FileOutputStream(file, append)) {
            out.write(text.getBytes(StandardCharsets.UTF_8));
        }
    }
}
