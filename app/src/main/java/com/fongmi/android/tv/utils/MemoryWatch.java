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

    /** 第一個畫面出現時呼叫：有「剛才被關掉」的提示就顯示一次。 */
    public static void onActivityResumed(Activity activity) {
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
            object.addProperty("page", activity == null ? "" : activity.getClass().getSimpleName());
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

    private static void inspectLastRun() throws Exception {
        File file = new File(App.get().getFilesDir(), BEAT);
        if (!file.exists()) return;
        String text = new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
        file.delete();
        JsonObject last = JsonParser.parseString(text).getAsJsonObject();
        long age = System.currentTimeMillis() - last.get("time").getAsLong();
        if (age < 0 || age > FRESH || !last.get("fg").getAsBoolean()) return;
        String reason = systemReason();
        long avail = last.has("avail") ? last.get("avail").getAsLong() : -1;
        boolean lowNow = last.has("low") && last.get("low").getAsBoolean();
        boolean inflight = new File(App.get().getFilesDir(), "spider_inflight.json").exists();
        String kind;
        if (reason != null) kind = reason;
        else if (lowNow || (avail >= 0 && avail < LOW_AVAIL_MB)) kind = "memory?";
        else if (inflight) kind = "spider?";
        else kind = "unknown";
        // 只有系統明確說是記憶體不足才算（推測的「memory?」不算），避免把站點的錯誤一律當成被連累
        lastDeathMemory = kind.equals("memory");
        String time = new SimpleDateFormat("MM-dd HH:mm:ss", Locale.US).format(new Date());
        appendLog(time + " killed=" + kind + " inflight=" + inflight + " last=" + text);
        pendingNotice = notice(kind, avail);
    }

    private static String notice(String kind, long avail) {
        if (kind.equals("memory")) return "剛才記憶體不足，程式被系統關閉後重新開啟" + (avail >= 0 ? "（當時剩 " + avail + "MB）" : "");
        if (kind.startsWith("memory")) return "剛才程式被關閉後重新開啟（可能是記憶體不足" + (avail >= 0 ? "，當時剩 " + avail + "MB" : "") + "）";
        if (kind.startsWith("signal")) return "剛才程式被系統關閉，已重新開啟";
        if (kind.startsWith("spider") || kind.equals("exit")) return "剛才站點程式讓 App 關閉，已重新開啟";
        if (kind.equals("native")) return "剛才站點或播放元件出錯，App 已重新開啟";
        return "剛才 App 意外關閉，已重新開啟";
    }

    /** Android 11 以上：系統記錄的上一次結束原因。 */
    private static String systemReason() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null;
        try {
            ActivityManager am = (ActivityManager) App.get().getSystemService(Context.ACTIVITY_SERVICE);
            List<ApplicationExitInfo> list = am.getHistoricalProcessExitReasons(App.get().getPackageName(), 0, 1);
            if (list == null || list.isEmpty()) return null;
            ApplicationExitInfo info = list.get(0);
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
