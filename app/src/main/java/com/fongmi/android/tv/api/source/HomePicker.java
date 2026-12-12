package com.fongmi.android.tv.api.source;

import android.os.SystemClock;

import com.fongmi.android.tv.api.config.VodConfig;
import com.fongmi.android.tv.bean.Result;
import com.fongmi.android.tv.bean.Site;
import com.fongmi.android.tv.utils.ElderLock;
import com.github.catvod.utils.Prefers;

import java.util.ArrayList;
import java.util.List;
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
        ExecutorService pool = Executors.newFixedThreadPool(Math.min(4, candidates.size()));
        try {
            List<Future<Result>> futures = new ArrayList<>();
            for (Site site : candidates) futures.add(pool.submit(() -> SiteStatus.homeContent(site)));
            long deadline = SystemClock.elapsedRealtime() + PROBE_BUDGET;
            int bestIndex = -1;
            Result best = null;
            for (int i = 0; i < futures.size(); i++) {
                long left = deadline - SystemClock.elapsedRealtime();
                Result r = null;
                try {
                    if (left > 0) r = futures.get(i).get(left, TimeUnit.MILLISECONDS);
                } catch (Throwable ignored) {
                }
                int n = r != null && SiteStatus.isHidden(candidates.get(i)) ? 0 : types(r);
                if (n >= GOOD_TYPES) {
                    bestIndex = i;
                    best = r;
                    break;
                }
                if (n >= MIN_TYPES && best == null) {
                    bestIndex = i;
                    best = r;
                }
            }
            if (best == null) return null;
            VodConfig.get().setHomeAuto(candidates.get(bestIndex));
            return best;
        } finally {
            pool.shutdownNow();
        }
    }
}
