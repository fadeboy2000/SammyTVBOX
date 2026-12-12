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

    public static void stop() {
        stop.set(true);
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
        if (!running.compareAndSet(false, true)) return false;
        stop.set(false);
        Config original = VodConfig.get().getConfig();
        new Thread(() -> {
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);
            AtomicInteger tested = new AtomicInteger();
            AtomicInteger hidden = new AtomicInteger();
            JsonObject result = new JsonObject();
            try {
                for (int d = 0; d < depots.size() && !stop.get(); d++) {
                    String url = depots.get(d)[0];
                    String name = depots.get(d)[1] == null ? "" : depots.get(d)[1];
                    int index = d + 1;
                    App.post(() -> listener.onProgress(index, depots.size(), name, 0, 0, ""));
                    if (!load(Config.find(url, name, 0))) continue;
                    String depot = VodConfig.getUrl();
                    List<Site> sites = new ArrayList<>(VodConfig.get().getSites());
                    JsonObject scores = new JsonObject();
                    testSites(depot, sites, scores, tested, hidden, (done, site) -> App.post(() -> listener.onProgress(index, depots.size(), name, done, sites.size(), site)));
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
                running.set(false);
                App.post(() -> listener.onFinish(tested.get(), hidden.get(), stopped));
            }
        }, "SelfTest").start();
        return true;
    }

    private interface Step {
        void onSite(int done, String site);
    }

    private static void testSites(String depot, List<Site> sites, JsonObject scores, AtomicInteger tested, AtomicInteger hidden, Step step) {
        ExecutorService pool = Executors.newFixedThreadPool(THREADS, runnable -> {
            Thread thread = new Thread(runnable, "SelfTestSite");
            thread.setPriority(Thread.MIN_PRIORITY);
            return thread;
        });
        try {
            List<Future<Integer>> futures = new ArrayList<>();
            for (Site site : sites) futures.add(pool.submit(() -> stop.get() ? -1 : SiteStatus.score(site, true)));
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
