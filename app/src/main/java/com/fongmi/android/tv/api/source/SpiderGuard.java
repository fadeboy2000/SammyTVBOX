package com.fongmi.android.tv.api.source;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.bean.Site;
import com.github.catvod.utils.Prefers;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.File;

/**
 * 常讓站點程序掛掉的站點先略過（Mina 2026-12-14：總倉口搜尋時常跳回首頁、出現「未配置資料來源」）。
 *
 * <p>站點在搜尋時呼叫 System.exit 或在原生層崩潰，Java 層攔不到。2026-12-25 起站點程式只在站點程序裡跑
 * （{@link com.fongmi.android.tv.api.remote.SpiderRemote}），掛掉的只有那個程序；當時在跑的站點各記一次，
 * 只有它一個在跑就直接記兩次，記到 2 次就在搜尋裡略過 7 天，免得每次搜尋都被它打斷。</p>
 */
public final class SpiderGuard {

    private static final String FILE = "spider_inflight.json";
    private static final String KEY = "spider_guard_strikes";
    private static final long BLOCK = 7 * 24 * 3600 * 1000L;
    private static JsonObject strikes;

    private SpiderGuard() {
    }

    private static File file() {
        return new File(App.get().getFilesDir(), FILE);
    }

    /**
     * 站點身分：key + api/jar 的短雜湊。不同倉口常有同 key 的不同站點（例如都叫 csp_xxx），
     * 只用 key 會讓一個站出事、另一個也被略過；同一個站點出現在不同倉口則算同一個。
     */
    static String id(Site site) {
        if (site == null || site.getKey() == null || site.getKey().isEmpty()) return "";
        // ext 不算進去：爬蟲初始化時可能把 ext 網址換成下載到的內容，前後對不上
        String body = site.getApi() + "\u0001" + site.getJar();
        return site.getKey() + "#" + Integer.toHexString(body.hashCode());
    }

    /** 給站點程序（:spider）用的站點身分，和這裡記點用的一樣。 */
    public static String idOf(Site site) {
        return id(site);
    }

    /**
     * 站點程序被弄掛（2026-12-22 起搜尋在 :spider 程序裡跑）：當時在跑的站點各記一次；
     * 只有一個在跑就直接記兩次（暫停 7 天）。主程式沒事，所以不必等下次啟動。
     */
    public static void strikeSuspects(java.util.Set<String> ids) {
        if (ids == null || ids.isEmpty()) return;
        strike(new java.util.LinkedHashSet<>(ids));
    }

    /** 主程式不再執行站點程式，被關掉一定不是站點造成的：舊版留下的「進行中」紀錄直接丟掉。 */
    public static void onProcessStart() {
        file().delete();
    }

    private static void strike(java.util.Set<String> keys) {
        strike(keys, keys.size() == 1 ? 2 : 1);
    }

    private static synchronized void strike(java.util.Set<String> keys, int add) {
        com.fongmi.android.tv.utils.problem.ProblemLog.report(com.fongmi.android.tv.utils.problem.ErrorCode.SPIDER_STRIKE, null, "site", keys.toString(), "add", String.valueOf(add));
        JsonObject all = load();
        long now = System.currentTimeMillis();
        for (String key : keys) {
            JsonObject item = all.has(key) ? all.getAsJsonObject(key) : new JsonObject();
            boolean old = !item.has("t") || now - item.get("t").getAsLong() > BLOCK;
            int n = (old ? 0 : item.has("n") ? item.get("n").getAsInt() : 0) + add;
            item.addProperty("n", n);
            item.addProperty("t", now);
            all.add(key, item);
        }
        save(all);
    }

    private static synchronized JsonObject load() {
        if (strikes != null) return strikes;
        try {
            strikes = JsonParser.parseString(Prefers.getString(KEY, "{}")).getAsJsonObject();
        } catch (Throwable e) {
            strikes = new JsonObject();
        }
        return strikes;
    }

    private static synchronized void save(JsonObject all) {
        strikes = all;
        Prefers.put(KEY, all.toString());
    }

    /** 這個站點最近讓程式關掉過兩次（或單獨一次），搜尋時先略過。 */
    public static boolean isBlocked(Site site) {
        return isBlockedId(id(site));
    }

    private static synchronized boolean isBlockedId(String key) {
        if (key.isEmpty()) return false;
        JsonObject all = load();
        if (!all.has(key)) return false;
        JsonObject item = all.getAsJsonObject(key);
        if (!item.has("t") || System.currentTimeMillis() - item.get("t").getAsLong() > BLOCK) return false;
        return item.has("n") && item.get("n").getAsInt() >= 2;
    }
}
