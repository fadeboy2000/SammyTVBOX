package com.fongmi.android.tv.api.source;

import android.text.TextUtils;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.api.config.LiveConfig;
import com.fongmi.android.tv.bean.Config;
import com.fongmi.android.tv.impl.Callback;
import com.github.catvod.utils.Prefers;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 直播源保底：記住「最近真的播得起來」的直播源，目前倉口沒有可用直播時自動改用它。
 *
 * <p>順序：最近播放成功過的直播源（成功次數多、時間近的優先）→ 有直播條目的健康倉口（分數高的優先）。
 * 每個候選載入後要真的有頻道（{@link LiveConfig#hasData()}）才算數，否則試下一個，最多 {@link #MAX_TRIES} 個。</p>
 */
public class LiveFallback {

    private static final String KEY = "live_good_sources";
    private static final int KEEP = 6;
    private static final int MAX_TRIES = 4;
    private static final int LIVE = 1;

    /** 一個候選最多等這麼久；配置下載被別的載入取代時舊回呼永遠不會來，不能一直卡著。 */
    private static final long STEP_TIMEOUT = 45_000L;

    private static boolean running;
    /** 每一輪的編號：逾時或被取代的舊輪次回呼到了也不理。 */
    private static int round;

    /** 直播頻道真的出畫面時呼叫：記下目前直播源（同一個來源只累加次數）。 */
    public static synchronized void markGood() {
        try {
            Config config = LiveConfig.get().getConfig();
            String url = config == null ? "" : config.getUrl();
            if (TextUtils.isEmpty(url)) return;
            String home = LiveConfig.get().getHome() == null ? "" : LiveConfig.get().getHome().getName();
            JSONArray old = load();
            JSONArray list = new JSONArray();
            JSONObject current = new JSONObject();
            current.put("url", url);
            current.put("name", config.getName() == null ? "" : config.getName());
            current.put("home", home == null ? "" : home);
            current.put("ok", 1);
            for (int i = 0; i < old.length(); i++) {
                JSONObject item = old.optJSONObject(i);
                if (item != null && url.equals(item.optString("url"))) current.put("ok", Math.min(99, item.optInt("ok") + 1));
            }
            current.put("time", System.currentTimeMillis());
            list.put(current);
            for (int i = 0; i < old.length() && list.length() < KEEP; i++) {
                JSONObject item = old.optJSONObject(i);
                if (item != null && !url.equals(item.optString("url"))) list.put(item);
            }
            Prefers.put(KEY, list.toString());
        } catch (Exception ignored) {
        }
    }

    private static JSONArray load() {
        try {
            return new JSONArray(Prefers.getString(KEY, "[]"));
        } catch (Exception e) {
            return new JSONArray();
        }
    }

    /** 目前有沒有可用的直播（有頻道）。 */
    public static boolean ready() {
        return LiveConfig.hasData();
    }

    /**
     * 目前沒有直播資料時，依序載入保底直播源；有了就直接回 success。
     * callback 一定會在最後被呼叫一次（success 或 error）。
     */
    public static void ensure(Callback callback) {
        if (ready()) {
            callback.success();
            return;
        }
        int id;
        synchronized (LiveFallback.class) {
            if (running) {
                callback.error("");
                return;
            }
            running = true;
            id = ++round;
        }
        String current = LiveConfig.getUrl();
        tryNext(id, candidates(current), 0, callback);
    }

    private static synchronized boolean isCurrent(int id) {
        return running && round == id;
    }

    private static List<String[]> candidates(String current) {
        Set<String> seen = new LinkedHashSet<>();
        List<String[]> items = new ArrayList<>();
        if (!TextUtils.isEmpty(current)) seen.add(current);
        // 1) 最近播放成功過的直播源：成功次數多的在前（同分時越近越前 —— 清單本來就依時間新→舊）
        JSONArray good = load();
        List<JSONObject> goods = new ArrayList<>();
        for (int i = 0; i < good.length(); i++) if (good.optJSONObject(i) != null) goods.add(good.optJSONObject(i));
        goods.sort((a, b) -> Integer.compare(Math.min(b.optInt("ok"), 5), Math.min(a.optInt("ok"), 5)));
        for (JSONObject item : goods) {
            String url = item.optString("url");
            if (TextUtils.isEmpty(url) || !seen.add(url)) continue;
            items.add(new String[]{url, item.optString("name"), item.optString("home")});
        }
        // 2) 有直播條目的健康倉口（分數高的在前）
        for (SourceHealth item : SourceStore.get().getRanked()) {
            if (!item.isOk() || item.getLives() <= 0 || !seen.add(item.getUrl())) continue;
            items.add(new String[]{item.getUrl(), item.getName(), ""});
        }
        return items;
    }

    private static void tryNext(int id, List<String[]> items, int index, Callback callback) {
        if (!isCurrent(id)) return;
        if (index >= items.size() || index >= MAX_TRIES) {
            if (finish(id)) callback.error("");
            return;
        }
        String[] item = items.get(index);
        Config config = Config.find(item[0], item[1], LIVE);
        java.util.concurrent.atomic.AtomicBoolean answered = new java.util.concurrent.atomic.AtomicBoolean();
        // 逾時保護：取消、被別的直播載入取代時 LiveConfig 不會回呼 —— 時間到就結束這一輪，
        // 下次進直播能重新開始，而不是一直回「正在進行」直接失敗。
        Runnable timeout = () -> {
            if (!answered.compareAndSet(false, true)) return;
            if (finish(id)) callback.error("");
        };
        App.post(timeout, STEP_TIMEOUT);
        LiveConfig.load(config, new Callback() {
            @Override
            public void success() {
                if (!answered.compareAndSet(false, true)) return;
                App.removeCallbacks(timeout);
                if (!isCurrent(id)) return;
                if (!TextUtils.isEmpty(item[2]) && LiveConfig.get().getLive(item[2]) != null && !LiveConfig.get().getLive(item[2]).isEmpty()) {
                    LiveConfig.get().setHome(LiveConfig.get().getLive(item[2]));
                }
                if (ready()) {
                    if (finish(id)) callback.success();
                } else {
                    tryNext(id, items, index + 1, callback);
                }
            }

            @Override
            public void error(String msg) {
                if (!answered.compareAndSet(false, true)) return;
                App.removeCallbacks(timeout);
                tryNext(id, items, index + 1, callback);
            }
        });
    }

    /** 結束第 id 輪；回 true 表示這次真的結束了它（呼叫端才回呼結果，確保只回一次）。 */
    private static synchronized boolean finish(int id) {
        if (!running || round != id) return false;
        running = false;
        return true;
    }
}
