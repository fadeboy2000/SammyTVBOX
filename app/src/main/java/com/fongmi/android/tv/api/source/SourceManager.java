package com.fongmi.android.tv.api.source;

import android.app.Activity;
import android.text.TextUtils;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.R;
import com.fongmi.android.tv.api.config.VodConfig;
import com.fongmi.android.tv.bean.Config;
import com.fongmi.android.tv.impl.Callback;
import com.fongmi.android.tv.utils.Notify;
import com.fongmi.android.tv.utils.ResUtil;
import com.fongmi.android.tv.utils.Task;
import com.github.catvod.net.OkHttp;
import com.github.catvod.utils.Prefers;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 自動倉口：定期檢測、評分、失效時自動切換。
 * <p>
 * 切換規則：
 * 1. 目前倉口載入失敗 → VodConfig 立即改用分數最高的健康倉口（failover）。
 * 2. 目前倉口連續 2 次定期檢測失敗 → 若在首頁就立即切換，否則下次開啟 App 時切換。
 * 3. 尚未設定任何倉口 → 檢測完成後自動載入分數最高的倉口。
 */
public class SourceManager {

    public static final int MIN_SCORE = 40;
    /** 總倉口：伺服器每天把所有健康倉口的站點去重複、評分後合成的一份（scripts/merge_depots.py）。 */
    public static final String MERGED_URL = "https://raw.githubusercontent.com/fadeboy2000/SammyTVBOX/sources/merged.json";
    public static final String MERGED_NAME = "總倉口（全部站點）";
    private static final String KEY_MERGED_ADOPTED = "source_merged_adopted_v1";
    public static final int FAIL_STREAK = 2;

    private static final String KEY_PENDING = "source_auto_pending";
    /** 已有可用倉口時，開 App 後至少等 3 分鐘才做背景檢測，避免剛開啟就搶網路與 CPU（盒子會卡）。 */
    private static final long FIRST_DELAY = TimeUnit.MINUTES.toMillis(3);
    /** 正在看片時延後檢測。 */
    private static final long BUSY_DELAY = TimeUnit.MINUTES.toMillis(5);
    private static final long FIRST_RUN_DELAY = TimeUnit.SECONDS.toMillis(3);
    private static final int THREADS = 2;

    public interface Listener {

        void onProgress(int done, int total);

        void onFinish();
    }

    private final List<Listener> listeners = new CopyOnWriteArrayList<>();
    private final AtomicBoolean running = new AtomicBoolean(false);
    private final Runnable periodic = this::onPeriodic;
    /** 站點首頁檢查（SiteStatus）：開 App 3 分鐘後跑一次，之後每 6 小時看一下（同一倉口 24 小時內只檢查一次）。 */
    private final Runnable sitePeriodic = this::onSitePeriodic;
    private static final long SITE_INTERVAL = TimeUnit.HOURS.toMillis(6);
    private volatile ExecutorService pool;
    private volatile int done;
    private volatile int total;

    public static SourceManager get() {
        return Loader.INSTANCE;
    }

    public void start() {
        // 只給 CI 模擬器用：adb shell setprop debug.sammytv.noauto 1 → 不自動找倉口、不背景檢查站點
        // （真實倉口裡有些站點程式偵測到模擬器會直接結束 App，畫面測試改用固定的假倉口）。一般裝置沒有這個值。
        if (ciNoAuto()) return;
        long remain = SourceSetting.getIntervalMillis() - (System.currentTimeMillis() - SourceSetting.getLastCheck());
        // 第一次安裝（從未檢測過）時盡快開始，讓空白的 App 自己找到可用倉口。
        boolean firstRun = SourceSetting.getLastCheck() == 0;
        schedule(firstRun ? FIRST_RUN_DELAY : Math.max(FIRST_DELAY, remain));
        App.removeCallbacks(sitePeriodic);
        App.post(sitePeriodic, FIRST_DELAY);
    }

    private static boolean ciNoAuto() {
        try {
            Class<?> props = Class.forName("android.os.SystemProperties");
            return "1".equals(props.getMethod("get", String.class).invoke(null, "debug.sammytv.noauto"));
        } catch (Throwable e) {
            return false;
        }
    }

    private void onSitePeriodic() {
        App.removeCallbacks(sitePeriodic);
        if (isWatching() || running.get()) {
            App.post(sitePeriodic, BUSY_DELAY);
            return;
        }
        refreshSites();
        App.post(sitePeriodic, SITE_INTERVAL);
    }

    /** 背景低優先更新站點首頁紀錄（伺服器 sites.json + 本機檢查目前倉口）。 */
    public static void refreshSites() {
        Task.execute(() -> {
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);
            try {
                SiteStatus.refresh();
            } catch (Throwable e) {
                e.printStackTrace();
            }
        });
    }

    public void reschedule() {
        start();
    }

    private void schedule(long delay) {
        App.removeCallbacks(periodic);
        App.post(periodic, delay);
    }

    private void onPeriodic() {
        // 看片中（或有倉口可用時剛開 App）不檢測：背景同時下載、解析上百個倉口會讓播放和選單卡頓
        if (isWatching() && !VodConfig.get().getConfig().isEmpty()) {
            schedule(BUSY_DELAY);
            return;
        }
        if (SourceSetting.isEnabled() && SourceSetting.isCheckDue()) checkAll(true);
        schedule(SourceSetting.getIntervalMillis());
    }

    public boolean isRunning() {
        return running.get();
    }

    public int getDone() {
        return done;
    }

    public int getTotal() {
        return total;
    }

    public void addListener(Listener listener) {
        if (!listeners.contains(listener)) listeners.add(listener);
    }

    public void removeListener(Listener listener) {
        listeners.remove(listener);
    }

    /**
     * @param auto true 表示背景排程觸發，完成後會依規則自動切換倉口。
     */
    public void checkAll(boolean auto) {
        if (!running.compareAndSet(false, true)) return;
        done = 0;
        total = 0;
        Task.execute(() -> {
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);
            try {
                runChecks(auto);
            } catch (Throwable e) {
                e.printStackTrace();
            } finally {
                SourceSetting.putLastCheck(System.currentTimeMillis());
                running.set(false);
                App.post(this::notifyFinish);
                // 順便更新「首頁空白站點」紀錄（獨立背景工作，不拖住倉口檢測的完成狀態）。
                refreshSites();
                if (auto && SourceSetting.isEnabled()) App.post(this::evaluateCurrent);
            }
        });
    }

    public void cancel() {
        ExecutorService executor = pool;
        if (executor != null) executor.shutdownNow();
        OkHttp.cancel(SourceChecker.TAG);
    }

    private void runChecks(boolean auto) throws InterruptedException {
        AtomicBoolean quick = new AtomicBoolean(!auto || !SourceSetting.isEnabled() || !VodConfig.get().getConfig().isEmpty());
        List<SourceCatalog.Candidate> candidates = SourceCatalog.collect();
        total = candidates.size();
        App.post(this::notifyProgress);
        if (candidates.isEmpty()) return;
        ExecutorService executor = pool = Executors.newFixedThreadPool(THREADS);
        AtomicInteger counter = new AtomicInteger();
        for (SourceCatalog.Candidate item : candidates) {
            executor.execute(() -> {
                android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);
                SourceHealth.Result result = SourceChecker.check(item.url());
                SourceHealth health = SourceStore.get().obtain(item.url(), item.name(), item.origin());
                health.apply(result);
                // 目前沒有任何倉口時，不等全部檢測完，第一個合格的就先載入。
                if (health.isOk() && health.getScore() >= MIN_SCORE && quick.compareAndSet(false, true)) App.post(() -> {
                    if (VodConfig.get().getConfig().isEmpty()) switchTo(health);
                });
                done = counter.incrementAndGet();
                App.post(this::notifyProgress);
            });
        }
        executor.shutdown();
        executor.awaitTermination(10, TimeUnit.MINUTES);
        pool = null;
        SourceStore.get().save();
    }

    private void notifyProgress() {
        for (Listener listener : listeners) listener.onProgress(done, total);
    }

    private void notifyFinish() {
        for (Listener listener : listeners) listener.onFinish();
    }

    /**
     * 分數最高、可用、且不在排除清單中的倉口。
     */
    public SourceHealth pickBest(Collection<String> exclude) {
        for (SourceHealth item : SourceStore.get().getRanked()) {
            if (!item.isOk() || item.getScore() < MIN_SCORE) continue;
            if (exclude != null && exclude.contains(item.getUrl())) continue;
            return item;
        }
        return null;
    }

    public List<SourceHealth> failoverCandidates(String failedUrl, int max) {
        List<SourceHealth> items = new ArrayList<>();
        Set<String> exclude = new HashSet<>();
        exclude.add(failedUrl);
        for (SourceHealth item : SourceStore.get().getRanked()) {
            if (items.size() >= max) break;
            if (!item.isOk() || item.getScore() < MIN_SCORE || exclude.contains(item.getUrl())) continue;
            items.add(item);
        }
        return items;
    }

    /**
     * 多倉清單依檢測分數排序（穩定排序）：有分數且可用的在前，沒有資料的維持原順序。
     */
    public List<Config> sortByScore(List<Config> configs) {
        List<Config> items = new ArrayList<>(configs);
        items.sort((a, b) -> Integer.compare(score(b), score(a)));
        return items;
    }

    private int score(Config config) {
        SourceHealth health = SourceStore.get().find(config.getUrl());
        return health == null || !health.isOk() ? -1 : health.getScore();
    }

    public void onLoadFailed(Config config, Throwable e) {
        if (config == null || config.isEmpty()) return;
        String msg = e == null || e.getMessage() == null ? ResUtil.getString(R.string.source_error_download) : e.getMessage();
        SourceStore.get().obtain(config.getUrl(), config.getName(), SourceCatalog.ORIGIN_HISTORY).apply(SourceHealth.Result.fail(0, msg));
        SourceStore.get().save();
    }

    /**
     * App 啟動時呼叫：若上次背景檢測判定目前倉口失效，改用已選好的替代倉口。
     */
    public Config resolveStartup(Config config) {
        String pending = Prefers.getString(KEY_PENDING);
        if (TextUtils.isEmpty(pending)) return config;
        Prefers.remove(KEY_PENDING);
        if (!SourceSetting.isEnabled() || pending.equals(config.getUrl())) return config;
        SourceHealth health = SourceStore.get().find(pending);
        String name = health == null ? "" : health.getName();
        Config next = Config.find(pending, name, 0);
        String from = config.getDesc();
        App.post(() -> Notify.show(ResUtil.getString(R.string.source_switched_from, from, next.getDesc())), 1500);
        return next;
    }

    private void evaluateCurrent() {
        if (SelfTest.isRunning()) return;
        if (adoptMerged()) return;
        Config current = VodConfig.get().getConfig();
        if (current.isEmpty()) {
            SourceHealth best = pickBest(null);
            if (best != null) switchTo(best);
            return;
        }
        SourceHealth health = SourceStore.get().find(current.getUrl());
        if (health == null || health.getFailStreak() < FAIL_STREAK) return;
        Set<String> exclude = new HashSet<>();
        exclude.add(current.getUrl());
        SourceHealth best = pickBest(exclude);
        if (best == null) return;
        if (isHomeForeground()) switchTo(best);
        else Prefers.put(KEY_PENDING, best.getUrl());
    }

    /** 第一次檢測到總倉口可用時，自動換過去一次（之後使用者自己換倉口就照他的）。 */
    private boolean adoptMerged() {
        if (Prefers.getBoolean(KEY_MERGED_ADOPTED, false)) return false;
        SourceHealth merged = SourceStore.get().find(MERGED_URL);
        if (merged == null || !merged.isOk() || merged.getScore() < MIN_SCORE) return false;
        Prefers.put(KEY_MERGED_ADOPTED, true);
        if (MERGED_URL.equals(VodConfig.get().getConfig().getUrl())) return false;
        if (isHomeForeground() || VodConfig.get().getConfig().isEmpty()) switchTo(merged);
        else Prefers.put(KEY_PENDING, merged.getUrl());
        return true;
    }

    private boolean isWatching() {
        Activity activity = App.activity();
        if (activity == null) return false;
        String name = activity.getClass().getSimpleName();
        return name.equals("VideoActivity") || name.equals("LiveActivity") || name.equals("CastActivity") || SelfTest.isRunning();
    }

    private boolean isHomeForeground() {
        Activity activity = App.activity();
        return activity != null && "HomeActivity".equals(activity.getClass().getSimpleName());
    }

    /**
     * 手動或自動切換到指定倉口。
     */
    public void switchTo(SourceHealth item) {
        Config config = Config.find(item.getUrl(), item.getName(), 0);
        VodConfig.load(config, new Callback() {
            @Override
            public void success() {
                Notify.show(ResUtil.getString(R.string.source_switched, config.getDesc()));
            }

            @Override
            public void error(String msg) {
                Notify.show(msg);
            }
        });
    }

    private static class Loader {
        static volatile SourceManager INSTANCE = new SourceManager();
    }
}
