package com.fongmi.android.tv.api.source;

import android.net.Uri;
import android.text.TextUtils;

import com.fongmi.android.tv.api.Decoder;
import com.fongmi.android.tv.bean.Config;
import com.github.catvod.utils.Json;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 收集候選倉口：目錄網址（healthy.json、多倉 JSON、網址清單）＋使用者的歷史倉口。
 */
public class SourceCatalog {

    public static final String ORIGIN_HISTORY = "history";
    public static final String ORIGIN_CATALOG = "catalog";

    private static final String TAG = "SourceCatalog";
    private static final long TIMEOUT = 10_000;
    private static final int MAX_CANDIDATES = 80;
    private static final Pattern URL = Pattern.compile("https?://[^\\s\"'<>(){}\\[\\]，。、；：「」|\\\\^`]+");
    private static final Pattern IGNORE_HOST = Pattern.compile("(^|\\.)(w3\\.org|schema\\.org|googleapis\\.com|gstatic\\.com|google\\.com|t\\.me|telegram\\.me|github\\.com|vercel\\.com|cloudflare\\.com|jsdelivr\\.net|unpkg\\.com)$");
    private static final Pattern IGNORE_PATH = Pattern.compile("(?i)\\.(css|js|mjs|ico|svg|woff2?|ttf|map|m3u8?|mp4|apk|zip)(\\?.*)?$|/_next/");

    public record Candidate(String url, String name, String origin) {
    }

    public static List<Candidate> collect() {
        Map<String, Candidate> map = new LinkedHashMap<>();
        // 總倉口（伺服器每天把所有倉口的站點去重複合成一份）永遠是候選之一
        add(map, new Candidate(SourceManager.MERGED_URL, SourceManager.MERGED_NAME, ORIGIN_HISTORY));
        for (Config config : Config.getAll(0)) add(map, new Candidate(config.getUrl(), config.getName(), ORIGIN_HISTORY));
        for (String catalog : SourceSetting.getCatalogs()) {
            try {
                for (Candidate item : fetch(catalog)) add(map, item);
            } catch (Throwable e) {
                e.printStackTrace();
            }
            if (map.size() >= MAX_CANDIDATES) break;
        }
        List<Candidate> items = new ArrayList<>(map.values());
        return items.size() > MAX_CANDIDATES ? new ArrayList<>(items.subList(0, MAX_CANDIDATES)) : items;
    }

    private static void add(Map<String, Candidate> map, Candidate item) {
        if (item == null || TextUtils.isEmpty(item.url())) return;
        String url = item.url().trim();
        if (!url.startsWith("http") && !url.startsWith("file") && !url.startsWith("assets")) return;
        Candidate exist = map.get(url);
        if (exist == null) map.put(url, new Candidate(url, item.name(), item.origin()));
        else if (TextUtils.isEmpty(exist.name()) && !TextUtils.isEmpty(item.name())) map.put(url, new Candidate(url, item.name(), exist.origin()));
    }

    /**
     * 解析目錄內容，支援：
     * 1. 多倉 JSON：{"urls":[{"name":"","url":""}]}
     * 2. JSON 陣列：[{"name":"","url":""}] 或 ["https://..."]
     * 3. 純文字：每行一個網址，或「名稱,網址」
     * 若目錄本身就是一個單倉配置（含 sites），則把目錄網址當成候選。
     */
    static List<Candidate> fetch(String catalog) throws Exception {
        String text = Decoder.getJson(SourceSetting.applyProxy(catalog), TAG, TIMEOUT);
        return parse(catalog, text);
    }

    static List<Candidate> parse(String catalog, String text) {
        List<Candidate> items = new ArrayList<>();
        if (TextUtils.isEmpty(text)) return items;
        String trim = text.trim();
        if (Json.isObj(trim)) {
            JsonObject object = Json.parse(trim).getAsJsonObject();
            if (object.has("urls") && object.get("urls").isJsonArray()) parseArray(object.getAsJsonArray("urls"), items);
            else if (object.has("sites")) items.add(new Candidate(catalog, Json.safeString(object, "name"), ORIGIN_CATALOG));
            return items;
        }
        if (Json.isArray(trim)) {
            parseArray(Json.parse(trim).getAsJsonArray(), items);
            return items;
        }
        for (String line : trim.split("\\r?\\n")) {
            String row = line.trim();
            if (row.isEmpty() || row.startsWith("#") || row.startsWith("//")) continue;
            int index = row.lastIndexOf(",http");
            if (index > 0 && !row.contains("<")) items.add(new Candidate(row.substring(index + 1).trim(), row.substring(0, index).trim(), ORIGIN_CATALOG));
            else extractUrls(catalog, row, items);
        }
        return items;
    }

    /**
     * 從網頁或任意文字中擷取網址，例如 tvbox.shenzjd.com 這類自檢測導航站。
     * 排除導航站本身、圖示與樣式檔；其餘交給 SourceChecker 判斷是不是有效配置。
     */
    private static void extractUrls(String catalog, String text, List<Candidate> items) {
        String self = host(catalog);
        Matcher matcher = URL.matcher(text);
        while (matcher.find()) {
            String url = matcher.group().replaceAll("[.,;:!?)'\\]]+$", "");
            String host = host(url);
            if (host.isEmpty() || host.equals(self) || IGNORE_HOST.matcher(host).find()) continue;
            if (IGNORE_PATH.matcher(url).find()) continue;
            items.add(new Candidate(url, "", ORIGIN_CATALOG));
        }
    }

    private static String host(String url) {
        try {
            String host = Uri.parse(url).getHost();
            return host == null ? "" : host.toLowerCase(Locale.ROOT);
        } catch (Exception e) {
            return "";
        }
    }

    private static void parseArray(JsonArray array, List<Candidate> items) {
        for (JsonElement element : array) {
            if (element.isJsonPrimitive()) {
                items.add(new Candidate(element.getAsString(), "", ORIGIN_CATALOG));
            } else if (element.isJsonObject()) {
                JsonObject object = element.getAsJsonObject();
                items.add(new Candidate(Json.safeString(object, "url"), Json.safeString(object, "name"), ORIGIN_CATALOG));
            }
        }
    }
}
