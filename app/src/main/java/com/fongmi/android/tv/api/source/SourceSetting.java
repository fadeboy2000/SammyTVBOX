package com.fongmi.android.tv.api.source;

import android.text.TextUtils;

import com.github.catvod.utils.Prefers;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * 自動倉口的使用者設定。全部存放在 SharedPreferences，不需要資料庫遷移。
 */
public class SourceSetting {

    public static final String DEFAULT_CATALOG = "https://raw.githubusercontent.com/fadeboy2000/SammyTVBOX/sources/healthy.json\nhttps://tvbox.shenzjd.com/";
    public static final int[] INTERVALS = {6, 12, 24};

    private static final String KEY_ENABLED = "source_auto_enabled";
    private static final String KEY_INTERVAL = "source_auto_interval";
    private static final String KEY_CATALOGS = "source_auto_catalogs";
    private static final String KEY_PROXY = "source_auto_github_proxy";
    private static final String KEY_LAST_CHECK = "source_auto_last_check";
    /**
     * 「播放失敗換倉口」開關。2026-12 起預設改為關閉；換新的 key（_v2）讓舊版存過「開」的裝置也一併回到關閉，
     * 之後使用者自己打開就照他的。舊 key「source_depot_fallback」不再讀取。
     */
    private static final String KEY_DEPOT_FALLBACK = "source_depot_fallback_v2";

    public static boolean isEnabled() {
        return Prefers.getBoolean(KEY_ENABLED, true);
    }

    public static void putEnabled(boolean enabled) {
        Prefers.put(KEY_ENABLED, enabled);
    }

    /** 播放時目前倉口找不到影片，是否自動換到下一個可用倉口再搜（與自動換站點各自獨立）。預設關閉。 */
    public static boolean isDepotFallback() {
        return Prefers.getBoolean(KEY_DEPOT_FALLBACK, false);
    }

    public static void putDepotFallback(boolean enabled) {
        Prefers.put(KEY_DEPOT_FALLBACK, enabled);
    }

    public static int getIntervalHours() {
        return Prefers.getInt(KEY_INTERVAL, 12);
    }

    public static void putIntervalHours(int hours) {
        Prefers.put(KEY_INTERVAL, hours);
    }

    public static long getIntervalMillis() {
        return TimeUnit.HOURS.toMillis(Math.max(1, getIntervalHours()));
    }

    public static String getCatalogText() {
        return Prefers.getString(KEY_CATALOGS, DEFAULT_CATALOG);
    }

    public static void putCatalogText(String text) {
        Prefers.put(KEY_CATALOGS, text == null ? "" : text.trim());
    }

    public static List<String> getCatalogs() {
        List<String> items = new ArrayList<>();
        for (String line : getCatalogText().split("\\r?\\n")) {
            String url = line.trim();
            if (url.isEmpty() || url.startsWith("#")) continue;
            if (!items.contains(url)) items.add(url);
        }
        return items;
    }

    public static String getGithubProxy() {
        return Prefers.getString(KEY_PROXY, "");
    }

    public static void putGithubProxy(String proxy) {
        Prefers.put(KEY_PROXY, proxy == null ? "" : proxy.trim());
    }

    /**
     * 在中國大陸等無法直連 raw.githubusercontent.com 的網路環境，替 GitHub 網址加上加速前綴。
     */
    public static String applyProxy(String url) {
        String proxy = getGithubProxy();
        if (TextUtils.isEmpty(proxy) || TextUtils.isEmpty(url)) return url;
        if (url.startsWith(proxy)) return url;
        boolean github = url.startsWith("https://raw.githubusercontent.com/") || url.startsWith("https://github.com/") || url.startsWith("https://gist.githubusercontent.com/");
        if (!github) return url;
        return proxy.endsWith("/") ? proxy + url : proxy + "/" + url;
    }

    public static long getLastCheck() {
        return Prefers.getLong(KEY_LAST_CHECK, 0);
    }

    public static void putLastCheck(long time) {
        Prefers.put(KEY_LAST_CHECK, time);
    }

    public static boolean isCheckDue() {
        return System.currentTimeMillis() - getLastCheck() >= getIntervalMillis();
    }
}
