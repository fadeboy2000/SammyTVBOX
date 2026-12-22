package com.fongmi.android.tv.api.source;

import android.os.SystemClock;

import com.fongmi.android.tv.api.config.VodConfig;
import com.fongmi.android.tv.bean.Result;
import com.fongmi.android.tv.bean.Site;
import com.fongmi.android.tv.utils.ElderLock;
import com.github.catvod.utils.Prefers;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorCompletionService;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/**
 * 開新倉口時自動挑「首頁讀得出多個分類」的站點。
 *
 * <p>很多倉口的第一個站點（預設首頁站）首頁什麼都沒有，或只有一兩個分類，
 * 但同倉口其他站點有「電影 / 連續劇 / 紀錄片…」完整分類。這裡在讀首頁時檢查：
 * 目前站點分類少於 {@link #MIN_TYPES} 個，而且使用者沒有親手選過這個倉口的站點、
 * 沒有鎖定，就同時試讀其他站點，挑設定檔順序最前、分類最多（至少 {@link #GOOD_TYPES} 個優先）的那個，
 * 存成這個倉口的首頁站並直接回傳它的首頁內容。</p>
 *
 * <p>使用者在「換站點」親手選的站點永遠不會被換掉（{@link #markManual}）。</p>
 */
public final class HomePicker {

    private static final String KEY_MANUAL = "home_manual_";
    private static final int MIN_TYPES = 2;
    private static final int GOOD_TYPES = 3;
    private static final int MAX_PROBE = 10;
    private static final long PROBE_BUDGET = 15_000;
    /** 已有夠好的站時，再給排名更前、還沒回來的站多少時間（毫秒）。 */
    private static final long RANK_GRACE = 1_500;

    private HomePicker() {
    }

    public static void markManual(int configId) {
        Prefers.put(KEY_MANUAL + configId, true);
    }

    private static boolean isManual(int configId) {
        return Prefers.getBoolean(KEY_MANUAL + configId, false);
    }

    private static int types(Result result) {
        return result == null ? 0 : result.getTypes().size();
    }

    public static Result homeContent(Site home) throws Exception {
        Result result = null;
        Exception error = null;
        try {
            result = SiteStatus.homeContent(home);
        } catch (Exception e) {
            error = e;
        }
        if ((types(result) >= MIN_TYPES && !SiteStatus.isHidden(home)) || !canPick()) return done(result, error);
        Result picked = pick(home);
        if (picked != null) return picked;
        return done(result, error);
    }

    private static Result done(Result result, Exception error) throws Exception {
        if (result == null && error != null) throw error;
        return result;
    }

    private static boolean canPick() {
        VodConfig config = VodConfig.get();
        if (config.getSites().size() < 2) return false;
        if (ElderLock.isLocked()) return false;
        if (SelfTest.isRunning()) return false;
        return !isManual(VodConfig.getCid());
    }

    private static Result pick(Site home) {
        List<Site> candidates = new ArrayList<>();
        for (Site site : SiteStatus.sortByServer(VodConfig.get().getSites())) {
            if (site.getKey().equals(home.getKey()) || SiteStatus.isHidden(site)) continue;
            candidates.add(site);
            if (candidates.size() >= MAX_PROBE) break;
        }
        if (candidates.isEmpty()) return null;
        int cid = VodConfig.getCid();
        ExecutorService pool = Executors.newFixedThreadPool(Math.min(4, candidates.size()));
        try {
            // b102（複審）：以前按候選順序逐一 get()，第一站耗完 15 秒，後面早就完成的好站也被跳過。
            // 改成「誰先完成先收」；收到夠好的站後，只再給排名更前、還沒回來的站一小段時間。
            ExecutorCompletionService<Result> done = new ExecutorCompletionService<>(pool);
            Map<Future<Result>, Integer> index = new HashMap<>();
            for (int i = 0; i < candidates.size(); i++) {
                Site site = candidates.get(i);
                index.put(done.submit(() -> com.fongmi.android.tv.api.remote.SpiderRemote.inBackground(() -> SiteStatus.homeContent(site))), i);
            }
            Result[] results = new Result[candidates.size()];
            boolean[] finished = new boolean[candidates.size()];
            long deadline = SystemClock.elapsedRealtime() + PROBE_BUDGET;
            int pending = candidates.size();
            while (pending > 0) {
                long left = deadline - SystemClock.elapsedRealtime();
                if (left <= 0) break;
                Future<Result> f = done.poll(left, TimeUnit.MILLISECONDS);
                if (f == null) break;
                pending--;
                Integer i = index.get(f);
                if (i == null) continue;
                finished[i] = true;
                try {
                    results[i] = f.get();
                } catch (ExecutionException ignored) {
                }
                int good = firstGood(candidates, results, finished, GOOD_TYPES);
                // 夠好且排名更前的都已經回來了 → 直接用，不再等
                if (good >= 0 && allBeforeFinished(finished, good)) break;
                if (good >= 0) deadline = Math.min(deadline, SystemClock.elapsedRealtime() + RANK_GRACE);
            }
            int bestIndex = firstGood(candidates, results, finished, GOOD_TYPES);
            if (bestIndex < 0) bestIndex = firstGood(candidates, results, finished, MIN_TYPES);
            if (bestIndex < 0) return null;
            // 寫回前再確認：沒被取消、倉口沒換、使用者這段時間沒有親手選站
            if (Thread.currentThread().isInterrupted()) return null;
            if (VodConfig.getCid() != cid || isManual(cid)) return null;
            Site current = VodConfig.get().getHome();
            if (current == null || !home.getKey().equals(current.getKey())) return null;
            VodConfig.get().setHomeAuto(candidates.get(bestIndex));
            return results[bestIndex];
        } catch (InterruptedException e) {
            // 被取消（換倉口、離開首頁）：立刻退出，不改首頁站
            Thread.currentThread().interrupt();
            return null;
        } finally {
            pool.shutdownNow();
        }
    }

    /** 排名最前、分類數至少 min 的已完成候選；沒有回傳 -1。 */
    private static int firstGood(List<Site> candidates, Result[] results, boolean[] finished, int min) {
        for (int i = 0; i < results.length; i++) {
            if (!finished[i] || results[i] == null) continue;
            if (SiteStatus.isHidden(candidates.get(i))) continue;
            if (types(results[i]) >= min) return i;
        }
        return -1;
    }

    private static boolean allBeforeFinished(boolean[] finished, int until) {
        for (int i = 0; i < until; i++) if (!finished[i]) return false;
        return true;
    }
}
