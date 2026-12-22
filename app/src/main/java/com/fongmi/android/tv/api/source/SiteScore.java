package com.fongmi.android.tv.api.source;

import android.text.TextUtils;

import com.github.catvod.utils.Prefers;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * 站點實際播放評分：每次真正起播（或失敗）時記一筆，保留每個站點最近 10 筆。
 *
 * <p>分數 0–100：成功率 50 分 + 起播快慢 30 分 + 傳輸速度 20 分。
 * 沒有紀錄的站點回傳 -1（不顯示分數，排序時當作 50 分）。</p>
 */
public class SiteScore {

    private static final String KEY = "site_play_score";
    private static final int KEEP = 10;
    private static final int NEUTRAL = 50;

    private static JSONObject cache;

    private static synchronized JSONObject all() {
        if (cache != null) return cache;
        try {
            cache = new JSONObject(Prefers.getString(KEY, "{}"));
        } catch (Exception e) {
            cache = new JSONObject();
        }
        return cache;
    }

    /** 起播成功：startMs = 從請求到首幀的毫秒數，kbps = 這段期間的平均下載速度（未知傳 -1）。 */
    public static void success(String siteKey, long startMs, long kbps) {
        add(siteKey, true, startMs, kbps);
    }

    /** 起播失敗或播放中斷流。 */
    public static void failure(String siteKey) {
        add(siteKey, false, -1, -1);
    }

    private static synchronized void add(String siteKey, boolean ok, long startMs, long kbps) {
        if (TextUtils.isEmpty(siteKey)) return;
        try {
            JSONObject all = all();
            JSONArray list = all.optJSONArray(siteKey);
            if (list == null) list = new JSONArray();
            JSONObject rec = new JSONObject();
            rec.put("ok", ok);
            rec.put("ms", startMs);
            rec.put("kbps", kbps);
            list.put(rec);
            while (list.length() > KEEP) list.remove(0);
            all.put(siteKey, list);
            Prefers.put(KEY, all.toString());
        } catch (Exception ignored) {
        }
    }

    /** 0–100 分；沒有紀錄回傳 -1。 */
    public static synchronized int get(String siteKey) {
        if (TextUtils.isEmpty(siteKey)) return -1;
        JSONArray list = all().optJSONArray(siteKey);
        if (list == null || list.length() == 0) return -1;
        int ok = 0;
        double startPart = 0, speedPart = 0;
        for (int i = 0; i < list.length(); i++) {
            JSONObject rec = list.optJSONObject(i);
            if (rec == null || !rec.optBoolean("ok")) continue;
            ok++;
            long ms = rec.optLong("ms", -1);
            // 2 秒內出畫面滿分，15 秒以上 0 分
            startPart += ms < 0 ? 0.5 : clamp(1 - (ms - 2000) / 13000.0);
            long kbps = rec.optLong("kbps", -1);
            // 2 MB/s 以上滿分；量不到速度給一半
            speedPart += kbps < 0 ? 0.5 : clamp(kbps / 2048.0);
        }
        int n = list.length();
        double score = 50.0 * ok / n;
        if (ok > 0) score += 30.0 * startPart / ok * ok / n + 20.0 * speedPart / ok * ok / n;
        return (int) Math.round(score);
    }

    /** 排序用：沒有紀錄的站點視為 50 分。 */
    public static int rank(String siteKey) {
        int score = get(siteKey);
        return score < 0 ? NEUTRAL : score;
    }

    /** 顯示在站點名稱後面，例如「♥ ★86」（♥ = 最愛站點）；都沒有回傳空字串。 */
    public static String label(String siteKey) {
        int score = get(siteKey);
        return (Favorites.isFavorite(siteKey) ? " ♥" : "") + (score < 0 ? "" : " ★" + score);
    }

    private static double clamp(double v) {
        return Math.max(0, Math.min(1, v));
    }
}
