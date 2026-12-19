package com.fongmi.android.tv.api.source;

import android.text.TextUtils;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.api.config.VodConfig;
import com.fongmi.android.tv.bean.Config;
import com.fongmi.android.tv.bean.Site;
import com.fongmi.android.tv.impl.Callback;
import com.github.catvod.net.OkHttp;
import com.google.gson.JsonObject;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 自主測試：一個倉口一個倉口載入，逐一實際測試每個站點並給分（{@link SiteStatus#score}）。
 *
 * <ul>
 *   <li>結果存成「自測分數」（{@link SiteStatus#recordSelf}），和 ★ 觀看分數、伺服器分數分開；
 *       低於 {@link SiteStatus#SELF_MIN} 或連不上的站點就在換站點清單隱藏。</li>
 *   <li>測試期間暫停自動換倉口、倉口背景檢測、自動更新安裝（{@link #isRunning()}）。</li>
 *   <li>隨時可停止；結束或停止後會載回原本的倉口。</li>
 *   <li>伺服器每晚的模擬器測試也用這一套（ciMode：不載回原倉口，結果另外寫成 JSON 檔）。</li>
 * </ul>
 */
public final class SelfTest {

    public interface Listener {

        /** 主執行緒回呼。 */
        void onProgress(int depot, int depots, String depotName, int site, int sites, String siteName);

        /** 主執行緒回呼：全部完成或已停止（並且已經載回原倉口）。 */
        void onFinish(int tested, int hidden, boolean stopped);
    }

    private static final int THREADS = 3;
    private static final long SITE_TIMEOUT = 45;
    private static final long LOAD_TIMEOUT = 90;

    private static final AtomicBoolean running = new AtomicBoolean(false);
    private static final AtomicBoolean stop = new AtomicBoolean(false);

    private SelfTest() {
    }

    public static boolean isRunning() {
        return running.get();
    }

    private static volatile long endedAt;

    /** 測試中，或剛結束 2 分鐘內（載回原倉口時站點還可能跳視窗）：「測試優先」照樣自動關視窗。 */
    public static boolean isActive() {
        return running.get() || android.os.SystemClock.uptimeMillis() - endedAt < 120_000L && endedAt > 0;
    }

    /**
     * 停止測試。立刻在存檔裡標記「已停止」（Mina 2026-12-16：按鍵停止後卡在「正在停止」，
     * 關掉 App 再開又自動接著測、怎樣都出不去）：之後程式就算被關掉，下次打開也不會再接著測，
     * 只會把原本的倉口換回來。
     */
    public static void stop() {
        stop.set(true);
        // b102（複審）：寫檔 + fsync 移到背景。markStopped 和 saveState 共用同一把鎖，
        // 測試執行緒正在落盤時，主執行緒會卡住（按鍵、文字都慢半拍）。stop 旗標已先設好，之後不會再有 saveState 蓋掉它。
        // b104（issue 13 P2）：記下「按停止時」是哪一輪。背景寫檔晚到、下一輪已經開始時，不能把新一輪標成停止、
        //       也不能取消新一輪的看門狗。
        JsonObject round = state;
        String reason = stopReason;
        new Thread(() -> markStopped(round, reason), "SelfTestStop").start();
    }

    private static synchronized void markStopped(JsonObject round, String reason) {
        if (round == null || state != round) return;
        try {
            state.addProperty("stopped", true);
            state.addProperty("reason", reason);
            state.addProperty("time", System.currentTimeMillis());
            File file = stateFile();
            File tmp = new File(file.getPath() + ".tmp");
            try (FileOutputStream out = new FileOutputStream(tmp)) {
                out.write(state.toString().getBytes(StandardCharsets.UTF_8));
                out.getFD().sync();
            }
            tmp.renameTo(file);
        } catch (Throwable ignored) {
        }
        com.fongmi.android.tv.receiver.SelfTestWatchdog.cancel();
    }

    /** 要測的倉口：目前倉口優先，再來是自動倉口檢測中可用的倉口（分數高到低）。 */
    public static List<String[]> depots() {
        Map<String, String> map = new LinkedHashMap<>();
        Config current = VodConfig.get().getConfig();
        if (!current.isEmpty() && !TextUtils.isEmpty(current.getUrl())) map.put(current.getUrl(), current.getDesc());
        for (SourceHealth item : SourceStore.get().getRanked()) {
            if (!item.isOk() || item.getScore() < SourceManager.MIN_SCORE) continue;
            if (!map.containsKey(item.getUrl())) map.put(item.getUrl(), item.getName());
        }
        List<String[]> items = new ArrayList<>();
        for (Map.Entry<String, String> entry : map.entrySet()) items.add(new String[]{entry.getKey(), entry.getValue()});
        return items;
    }

    /**
     * @param depots {網址, 名稱}
     * @param output ciMode 時把結果寫成這個 JSON 檔（{"depots":{網址:{"scores":{key:分數}}}}），一般使用傳 null
     */
    public static boolean start(List<String[]> depots, File output, boolean ciMode, Listener listener) {
        Config original = VodConfig.get().getConfig();
        depotsOk.set(0);
        depotsFail.set(0);
        countedDepot = -1;
        startedAt = System.currentTimeMillis();
        return run(depots, output, ciMode, listener, 0, new java.util.HashSet<>(), new java.util.HashSet<>(), original.getUrl(), original.getName(), original.getType(), 0, 0, 0);
    }

    // ───── 中途被打斷後接著測 ─────
    // 有些站點程式會直接把整個 App 關掉（System.exit）或把測試畫面關掉，使用者看到的就是「突然跳回首頁」。
    // 所以測試進度隨時寫到檔案：App 重新打開時，如果剛剛還在測，就自動從停下來的地方接著測，
    // 並且把當時正在測的站點（嫌疑犯）跳過。

    private static volatile Listener current;
    private static final AtomicInteger skippedCount = new AtomicInteger();
    private static final int MAX_RESUMES = 80;
    // 2026-12-14：從 3 分鐘放寬到 12 小時 —— 被關掉後不管多久才打開都接著測（另有看門狗鬧鐘自動叫回）
    private static final long RESUME_WINDOW = 12 * 3600 * 1000L;
    private static volatile JsonObject state;
    private static final java.util.Set<String> inflight = java.util.Collections.synchronizedSet(new java.util.LinkedHashSet<>());
    private static final java.util.Set<String> doneKeys = java.util.Collections.synchronizedSet(new java.util.LinkedHashSet<>());

    // 結束畫面的完整統計（接著測時從存檔延續）
    private static final AtomicInteger depotsOk = new AtomicInteger();
    private static final AtomicInteger depotsFail = new AtomicInteger();
    private static volatile int depotsTotal;
    private static volatile long startedAt;

    public static int depotsOk() {
        return depotsOk.get();
    }

    public static int depotsFail() {
        return depotsFail.get();
    }

    public static int depotsTotal() {
        return depotsTotal;
    }

    /** 測試總共花的時間（毫秒，含中途被打斷後接著測）。 */
    public static long elapsed() {
        return startedAt == 0 ? 0 : System.currentTimeMillis() - startedAt;
    }

    // ───── 上次測試的報告（設定 → 自主測試報告）─────
    private static volatile String stopReason = "";

    /** 測試畫面告訴這裡「為什麼停」（使用者按鍵、離開 App…），寫進報告。 */
    public static void setStopReason(String reason) {
        stopReason = reason == null ? "" : reason;
    }

    private static File reportFile() {
        return new File(App.get().getFilesDir(), "selftest_report.json");
    }

    private static void writeReport(boolean completed, int tested, int hidden, String reason) {
        try {
            JsonObject r = new JsonObject();
            r.addProperty("start", startedAt);
            r.addProperty("end", System.currentTimeMillis());
            r.addProperty("completed", completed);
            r.addProperty("depotsTotal", depotsTotal);
            r.addProperty("depotsOk", depotsOk.get());
            r.addProperty("depotsFail", depotsFail.get());
            r.addProperty("tested", tested);
            r.addProperty("hidden", hidden);
            r.addProperty("skipped", skippedCount.get());
            r.addProperty("reason", reason == null ? "" : reason);
            File file = reportFile();
            File tmp = new File(file.getPath() + ".tmp");
            try (FileOutputStream out = new FileOutputStream(tmp)) {
                out.write(r.toString().getBytes(StandardCharsets.UTF_8));
            }
            tmp.renameTo(file);
            // b102：以前在這裡排看門狗——測試「結束」才排、開始時反而沒有。改到 run() 開始存檔後排，結束時由 clearState() 撤銷。
        } catch (Throwable ignored) {
        }
    }

    /** 給設定頁顯示的報告文字。 */
    public static String reportText() {
        java.text.SimpleDateFormat fmt = new java.text.SimpleDateFormat("yyyy/MM/dd HH:mm", java.util.Locale.TAIWAN);
        if (running.get()) return com.fongmi.android.tv.utils.ResUtil.getString(com.fongmi.android.tv.R.string.self_test_report_running, fmt.format(new java.util.Date(startedAt)));
        try {
            File file = reportFile();
            if (!file.exists()) return com.fongmi.android.tv.utils.ResUtil.getString(com.fongmi.android.tv.R.string.self_test_report_none);
            JsonObject r = com.google.gson.JsonParser.parseString(new String(java.nio.file.Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8)).getAsJsonObject();
            long start = r.get("start").getAsLong(), end = r.get("end").getAsLong();
            long minutes = Math.max(1, Math.round((end - start) / 60000.0));
            String time = minutes >= 60 ? com.fongmi.android.tv.utils.ResUtil.getString(com.fongmi.android.tv.R.string.self_test_time_h, minutes / 60, minutes % 60) : com.fongmi.android.tv.utils.ResUtil.getString(com.fongmi.android.tv.R.string.self_test_time_m, minutes);
            boolean completed = r.get("completed").getAsBoolean();
            int tested = r.get("tested").getAsInt(), hidden = r.get("hidden").getAsInt();
            int ok = r.get("depotsOk").getAsInt(), fail = r.get("depotsFail").getAsInt();
            String text = com.fongmi.android.tv.utils.ResUtil.getString(com.fongmi.android.tv.R.string.self_test_report_body,
                    fmt.format(new java.util.Date(start)), fmt.format(new java.util.Date(end)), time,
                    com.fongmi.android.tv.utils.ResUtil.getString(completed ? com.fongmi.android.tv.R.string.self_test_report_done : com.fongmi.android.tv.R.string.self_test_report_stopped),
                    r.get("depotsTotal").getAsInt(), Math.min(ok + fail, r.get("depotsTotal").getAsInt()), Math.min(fail, r.get("depotsTotal").getAsInt()), tested, tested - hidden, hidden, r.get("skipped").getAsInt());
            String reason = r.get("reason").getAsString();
            if (!completed) text += com.fongmi.android.tv.utils.ResUtil.getString(com.fongmi.android.tv.R.string.self_test_report_reason, TextUtils.isEmpty(reason) ? com.fongmi.android.tv.utils.ResUtil.getString(com.fongmi.android.tv.R.string.self_test_reason_unknown) : reason);
            return text;
        } catch (Throwable e) {
            return com.fongmi.android.tv.utils.ResUtil.getString(com.fongmi.android.tv.R.string.self_test_report_none);
        }
    }

    public static void setListener(Listener listener) {
        current = listener;
    }

    /** 被跳過的站點數（會讓 App 關掉的嫌疑站點）。 */
    public static int skipped() {
        return skippedCount.get();
    }

    private static File stateFile() {
        return new File(App.get().getFilesDir(), "selftest_state.json");
    }

    /** 上次測試沒正常結束、而且是 12 小時內才中斷的，就回傳 true：應該自動接著測。 */
    public static boolean shouldResume() {
        if (running.get()) return false;
        JsonObject saved = readState();
        if (saved == null) return false;
        // b102（複審）：存檔能解析但欄位不完整／型別不對時，以前在這裡丟例外（每次回到前景都會呼叫）。
        // 現在欄位壞掉就當「不接著測」，照樣清掉存檔、嘗試換回原本的倉口。
        long time = 0;
        int resumes = MAX_RESUMES;
        boolean stoppedByUser = true;
        try {
            time = saved.get("time").getAsLong();
            resumes = saved.get("resumes").getAsInt();
            stoppedByUser = saved.has("stopped") && saved.get("stopped").getAsBoolean();
        } catch (Throwable ignored) {
        }
        long age = System.currentTimeMillis() - time;
        if (!stoppedByUser && age < RESUME_WINDOW && resumes < MAX_RESUMES) return true;
        // 太久以前中斷的就不接著測了；但測試時換過倉口，要換回原本的倉口（不然首頁、站點看起來像設定被洗掉）
        clearState();
        try {
            depotsTotal = saved.getAsJsonArray("depots").size();
            depotsOk.set(saved.has("depotOk") ? saved.get("depotOk").getAsInt() : 0);
            depotsFail.set(saved.has("depotFail") ? saved.get("depotFail").getAsInt() : 0);
            startedAt = saved.has("started") ? saved.get("started").getAsLong() : saved.get("time").getAsLong();
            skippedCount.set(saved.getAsJsonArray("skip").size() + saved.getAsJsonArray("inflight").size());
            String why = stoppedByUser && saved.has("reason") ? saved.get("reason").getAsString() : "";
            if (TextUtils.isEmpty(why)) why = com.fongmi.android.tv.utils.ResUtil.getString(com.fongmi.android.tv.R.string.self_test_reason_stale);
            writeReport(false, saved.get("tested").getAsInt(), saved.get("hidden").getAsInt(), why);
        } catch (Throwable ignored) {
        }
        try {
            JsonObject orig = saved.getAsJsonObject("orig");
            String url = orig.get("url").getAsString();
            if (!TextUtils.isEmpty(url) && !url.equals(VodConfig.getUrl())) {
                Config config = Config.find(url, orig.get("name").getAsString(), orig.get("type").getAsInt());
                App.post(() -> VodConfig.load(config, new Callback() {
                }));
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    /** 從檔案接著測；沒有可接的就回傳 false。 */
    public static boolean resume(Listener listener) {
        JsonObject saved = readState();
        if (saved == null || running.get()) return false;
        if (saved.has("stopped") && saved.get("stopped").getAsBoolean()) {
            shouldResume();
            return false;
        }
        try {
            List<String[]> depots = new ArrayList<>();
            for (com.google.gson.JsonElement e : saved.getAsJsonArray("depots")) {
                com.google.gson.JsonArray pair = e.getAsJsonArray();
                depots.add(new String[]{pair.get(0).getAsString(), pair.get(1).getAsString()});
            }
            java.util.Set<String> skip = new java.util.HashSet<>();
            for (com.google.gson.JsonElement e : saved.getAsJsonArray("skip")) skip.add(e.getAsString());
            for (com.google.gson.JsonElement e : saved.getAsJsonArray("inflight")) skip.add(e.getAsString());
            java.util.Set<String> done = new java.util.HashSet<>();
            for (com.google.gson.JsonElement e : saved.getAsJsonArray("done")) done.add(e.getAsString());
            JsonObject orig = saved.getAsJsonObject("orig");
            int from = saved.get("d").getAsInt();
            // 這個倉口上次已經算進「測了幾個」：接著測時不要再算一次（舊版會重複算，報告出現「要測 56 個，測了 74 個」）
            int counted = saved.has("counted") ? saved.get("counted").getAsInt() : -1;
            // 倉口載入到一半 App 就被關掉：這個倉口整個跳過
            if (saved.has("loading") && saved.get("loading").getAsBoolean()) {
                from++;
                done.clear();
            }
            countedDepot = counted;
            depotsOk.set(saved.has("depotOk") ? saved.get("depotOk").getAsInt() : 0);
            depotsFail.set(saved.has("depotFail") ? saved.get("depotFail").getAsInt() : 0);
            startedAt = saved.has("started") ? saved.get("started").getAsLong() : System.currentTimeMillis();
            return run(depots, null, false, listener, from, skip, done, orig.get("url").getAsString(), orig.get("name").getAsString(), orig.get("type").getAsInt(), saved.get("tested").getAsInt(), saved.get("hidden").getAsInt(), saved.get("resumes").getAsInt() + 1);
        } catch (Throwable e) {
            clearState();
            return false;
        }
    }

    /** 已經算進 depotsOk/depotsFail 的最後一個倉口序號（接著測時避免重複計算）。 */
    private static volatile int countedDepot = -1;

    private static synchronized void setCounted(int d) {
        countedDepot = d;
        if (state != null) state.addProperty("counted", d);
    }

    private static synchronized void setLoading(boolean loading) {
        if (state != null) state.addProperty("loading", loading);
    }

    private static JsonObject readState() {
        try {
            File file = stateFile();
            if (!file.exists()) return null;
            return com.google.gson.JsonParser.parseString(new String(java.nio.file.Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8)).getAsJsonObject();
        } catch (Throwable e) {
            clearState();
            return null;
        }
    }

    private static void clearState() {
        com.fongmi.android.tv.receiver.SelfTestWatchdog.cancel();
        state = null;
        stateFile().delete();
    }

    /** 同步寫檔（不能用 SharedPreferences.apply：App 被站點直接關掉時還沒寫進去）。 */
    private static synchronized void saveState(int d, int tested, int hidden) {
        if (state == null || stop.get()) return;
        try {
            state.addProperty("d", d);
            state.addProperty("tested", tested);
            state.addProperty("hidden", hidden);
            state.addProperty("time", System.currentTimeMillis());
            state.addProperty("depotOk", depotsOk.get());
            state.addProperty("depotFail", depotsFail.get());
            state.addProperty("started", startedAt);
            com.google.gson.JsonArray a = new com.google.gson.JsonArray();
            synchronized (inflight) {
                for (String k : inflight) a.add(k);
            }
            state.add("inflight", a);
            com.google.gson.JsonArray b = new com.google.gson.JsonArray();
            synchronized (doneKeys) {
                for (String k : doneKeys) b.add(k);
            }
            state.add("done", b);
            File file = stateFile();
            File tmp = new File(file.getPath() + ".tmp");
            try (FileOutputStream out = new FileOutputStream(tmp)) {
                out.write(state.toString().getBytes(StandardCharsets.UTF_8));
                out.getFD().sync();
            }
            tmp.renameTo(file);
        } catch (Throwable ignored) {
        }
    }

    private static boolean run(List<String[]> depots, File output, boolean ciMode, Listener listener, int fromDepot, java.util.Set<String> skip, java.util.Set<String> done, String origUrl, String origName, int origType, int tested0, int hidden0, int resumes) {
        if (!running.compareAndSet(false, true)) return false;
        stop.set(false);
        current = listener;
        depotsTotal = depots.size();
        skippedCount.set(0);
        for (String k : skip) if (!done.contains(k)) skippedCount.incrementAndGet();
        Config original = TextUtils.isEmpty(origUrl) ? Config.vod() : Config.find(origUrl, origName, origType);
        inflight.clear();
        doneKeys.clear();
        doneKeys.addAll(done);
        if (!ciMode) {
            state = new JsonObject();
            com.google.gson.JsonArray list = new com.google.gson.JsonArray();
            for (String[] item : depots) {
                com.google.gson.JsonArray pair = new com.google.gson.JsonArray();
                pair.add(item[0]);
                pair.add(item[1] == null ? "" : item[1]);
                list.add(pair);
            }
            state.add("depots", list);
            com.google.gson.JsonArray skipArray = new com.google.gson.JsonArray();
            for (String k : skip) skipArray.add(k);
            state.add("skip", skipArray);
            JsonObject orig = new JsonObject();
            orig.addProperty("url", origUrl == null ? "" : origUrl);
            orig.addProperty("name", origName == null ? "" : origName);
            orig.addProperty("type", origType);
            state.add("orig", orig);
            state.addProperty("resumes", resumes);
            saveState(fromDepot, tested0, hidden0);
            // 測試開始就排看門狗：中途被站點關掉 App 也會自己叫回來接著測（執行中收到會再排下一次）
            com.fongmi.android.tv.receiver.SelfTestWatchdog.schedule();
        }
        new Thread(() -> {
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);
            AtomicInteger tested = new AtomicInteger(tested0);
            AtomicInteger hidden = new AtomicInteger(hidden0);
            JsonObject result = new JsonObject();
            try {
                for (int d = fromDepot; d < depots.size() && !stop.get(); d++) {
                    String url = depots.get(d)[0];
                    String name = depots.get(d)[1] == null ? "" : depots.get(d)[1];
                    int index = d + 1;
                    int depotIndex = d;
                    if (d != fromDepot) doneKeys.clear();
                    if (!ciMode) {
                        setLoading(true);
                        saveState(d, tested.get(), hidden.get());
                    }
                    App.post(() -> {
                        if (current != null && !stop.get()) current.onProgress(index, depots.size(), name, 0, 0, "");
                    });
                    boolean loaded = load(Config.find(url, name, 0));
                    if (!ciMode) {
                        setLoading(false);
                        saveState(d, tested.get(), hidden.get());
                    }
                    boolean count = d != countedDepot;
                    if (!loaded) {
                        if (count) depotsFail.incrementAndGet();
                        if (!ciMode) {
                            setCounted(d);
                            saveState(d, tested.get(), hidden.get());
                        }
                        continue;
                    }
                    if (count) depotsOk.incrementAndGet();
                    if (!ciMode) {
                        setCounted(d);
                        saveState(d, tested.get(), hidden.get());
                    }
                    String depot = VodConfig.getUrl();
                    List<Site> sites = new ArrayList<>();
                    for (Site site : VodConfig.get().getSites()) {
                        String key = d + ":" + site.getKey();
                        if (!skip.contains(key) && !doneKeys.contains(key)) sites.add(site);
                    }
                    JsonObject scores = new JsonObject();
                    testSites(depot, sites, scores, tested, hidden, (done1, site) -> App.post(() -> {
                        if (current != null && !stop.get()) current.onProgress(index, depots.size(), name, done1, sites.size(), site);
                    }), ciMode ? null : site -> depotIndex + ":" + site.getKey(), () -> saveState(depotIndex, tested.get(), hidden.get()));
                    JsonObject entry = new JsonObject();
                    entry.add("scores", scores);
                    result.add(url, entry);
                    if (output != null) write(output, result);
                }
            } catch (Throwable e) {
                e.printStackTrace();
            } finally {
                boolean stopped = stop.get();
                if (output != null) write(output, result);
                if (!ciMode && !original.isEmpty() && !original.equals(VodConfig.get().getConfig())) load(original);
                if (!ciMode) clearState();
                if (!ciMode) writeReport(!stopped, tested.get(), hidden.get(), stopReason);
                stopReason = "";
                endedAt = android.os.SystemClock.uptimeMillis();
                running.set(false);
                App.post(() -> {
                    // 結束後放掉靜態監聽者，避免一直抓著舊的測試畫面
                    Listener listener1 = current;
                    if (!running.get()) current = null;
                    if (listener1 != null) listener1.onFinish(tested.get(), hidden.get(), stopped);
                });
            }
        }, "SelfTest").start();
        return true;
    }

    private interface Step {
        void onSite(int done, String site);
    }

    private interface KeyOf {
        String key(Site site);
    }

    private static void testSites(String depot, List<Site> sites, JsonObject scores, AtomicInteger tested, AtomicInteger hidden, Step step, KeyOf keyOf, Runnable save) {
        ExecutorService pool = Executors.newFixedThreadPool(THREADS, runnable -> {
            Thread thread = new Thread(runnable, "SelfTestSite");
            thread.setPriority(Thread.MIN_PRIORITY);
            return thread;
        });
        try {
            List<Future<Integer>> futures = new ArrayList<>();
            for (Site site : sites) futures.add(pool.submit(() -> {
                if (stop.get()) return -1;
                String key = keyOf == null ? null : keyOf.key(site);
                if (key != null) {
                    inflight.add(key);
                    save.run();
                }
                // 同時登記到 SpiderGuard：讓程式關掉的站點之後搜尋也會略過
                if (key != null) SpiderGuard.begin(site);
                try {
                    return SiteStatus.score(site, true);
                } finally {
                    if (key != null) SpiderGuard.end(site);
                    if (key != null) {
                        inflight.remove(key);
                        doneKeys.add(key);
                    }
                }
            }));
            for (int i = 0; i < futures.size(); i++) {
                if (stop.get()) break;
                Site site = sites.get(i);
                int score;
                try {
                    score = futures.get(i).get(SITE_TIMEOUT, TimeUnit.SECONDS);
                } catch (java.util.concurrent.TimeoutException e) {
                    futures.get(i).cancel(true);
                    score = 0;
                } catch (Throwable e) {
                    score = 0;
                }
                if (score >= 0 && !stop.get()) {
                    SiteStatus.recordSelf(depot, site, score);
                    scores.addProperty(site.getKey(), score);
                    tested.incrementAndGet();
                    if (score < SiteStatus.SELF_MIN) hidden.incrementAndGet();
                }
                if (save != null && keyOf != null) save.run();
                step.onSite(i + 1, site.getName());
            }
        } finally {
            pool.shutdownNow();
            OkHttp.cancel(SourceChecker.TAG);
        }
    }

    /** 同步載入一個倉口（在背景執行緒呼叫）。 */
    private static boolean load(Config config) {
        if (config == null || config.isEmpty()) return false;
        CountDownLatch latch = new CountDownLatch(1);
        AtomicBoolean ok = new AtomicBoolean(false);
        App.post(() -> VodConfig.load(config, new Callback() {
            @Override
            public void success() {
                ok.set(true);
                latch.countDown();
            }

            @Override
            public void error(String msg) {
                latch.countDown();
            }
        }));
        try {
            latch.await(LOAD_TIMEOUT, TimeUnit.SECONDS);
        } catch (InterruptedException ignored) {
        }
        return ok.get() && !VodConfig.get().getSites().isEmpty();
    }

    private static synchronized void write(File file, JsonObject depots) {
        try {
            JsonObject root = new JsonObject();
            root.addProperty("updated", System.currentTimeMillis());
            root.add("depots", depots);
            File tmp = new File(file.getPath() + ".tmp");
            try (FileOutputStream out = new FileOutputStream(tmp)) {
                out.write(root.toString().getBytes(StandardCharsets.UTF_8));
            }
            tmp.renameTo(file);
        } catch (Throwable e) {
            e.printStackTrace();
        }
    }
}
