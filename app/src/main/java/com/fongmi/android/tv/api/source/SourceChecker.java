package com.fongmi.android.tv.api.source;

import android.os.SystemClock;
import android.text.TextUtils;

import com.fongmi.android.tv.R;
import com.fongmi.android.tv.api.Decoder;
import com.fongmi.android.tv.utils.ResUtil;
import com.fongmi.android.tv.utils.UrlUtil;
import com.github.catvod.net.OkHttp;
import com.github.catvod.utils.Json;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okio.BufferedSource;

/**
 * 檢測單一倉口是否可用：
 * 1. 配置可在時限內下載並解析（含加密、圖片藏碼格式）
 * 2. 至少有 1 個站點
 * 3. 爬蟲 JAR 可下載
 * 4. 隨機抽檢最多 3 個 CMS 類站點（type 0 / 1）能取得影片清單
 */
public class SourceChecker {

    public static final String TAG = "SourceChecker";

    private static final long CONFIG_TIMEOUT = 10_000;
    private static final long PROBE_TIMEOUT = 8_000;
    private static final int SAMPLE_SIZE = 3;
    private static final int PROBE_BYTES = 64 * 1024;

    public static SourceHealth.Result check(String url) {
        long start = SystemClock.elapsedRealtime();
        String text;
        try {
            text = Decoder.getJson(SourceSetting.applyProxy(UrlUtil.convert(url)), TAG, CONFIG_TIMEOUT);
        } catch (Throwable e) {
            return SourceHealth.Result.fail(SystemClock.elapsedRealtime() - start, message(e, ResUtil.getString(R.string.source_error_download)));
        }
        long latency = SystemClock.elapsedRealtime() - start;
        try {
            return inspect(text, latency);
        } catch (Throwable e) {
            // 倉口內容格式錯誤（sites: [null]、lives: null、spider: ";" …）只算這個倉口失敗，
            // 絕不能讓例外逃出背景執行緒（未捕捉例外會讓整個 App 退出）。
            return SourceHealth.Result.fail(latency, ResUtil.getString(R.string.source_error_parse));
        }
    }

    static SourceHealth.Result inspect(String text, long latency) {
        JsonObject object;
        try {
            JsonElement element = Json.parse(text);
            if (!element.isJsonObject()) return SourceHealth.Result.fail(latency, ResUtil.getString(R.string.source_error_json));
            object = element.getAsJsonObject();
        } catch (Throwable e) {
            return SourceHealth.Result.fail(latency, ResUtil.getString(R.string.source_error_parse));
        }
        if (object.has("msg") && !object.has("sites")) return SourceHealth.Result.fail(latency, Json.safeString(object, "msg"));
        if (object.has("urls")) return SourceHealth.Result.fail(latency, ResUtil.getString(R.string.source_error_depot));
        List<JsonElement> sites = Json.safeListElement(object, "sites");
        if (sites.isEmpty()) return SourceHealth.Result.fail(latency, ResUtil.getString(R.string.source_error_sites));
        SourceHealth.Result result = new SourceHealth.Result();
        result.ok = true;
        result.latency = latency;
        result.sites = sites.size();
        result.lives = Json.safeListElement(object, "lives").size();
        result.spider = checkSpider(Json.safeString(object, "spider"));
        sample(sites, result);
        return result;
    }

    private static int checkSpider(String spider) {
        if (TextUtils.isEmpty(spider)) return -1;
        String[] parts = spider.split(";");
        if (parts.length == 0) return -1;
        String url = parts[0].trim();
        if (url.startsWith("img+")) url = url.substring(4);
        if (!url.startsWith("http")) return -1;
        return probe(url, null) ? 1 : 0;
    }

    private static void sample(List<JsonElement> sites, SourceHealth.Result result) {
        List<JsonObject> candidates = new ArrayList<>();
        for (JsonElement element : sites) {
            if (element == null || !element.isJsonObject()) continue;
            JsonObject site = element.getAsJsonObject();
            String api = Json.safeString(site, "api");
            int type = safeInt(site, "type");
            if ((type == 0 || type == 1) && api.startsWith("http")) candidates.add(site);
        }
        Collections.shuffle(candidates);
        for (JsonObject site : candidates.subList(0, Math.min(SAMPLE_SIZE, candidates.size()))) {
            result.sampleTotal++;
            String api = Json.safeString(site, "api");
            String url = api + (api.contains("?") ? "&" : "?") + "ac=list";
            if (probe(url, safeInt(site, "type") == 1 ? "json" : "xml")) result.samplePass++;
        }
    }

    /**
     * 只讀前 64KB 判斷是否有效，避免下載大檔。
     */
    private static boolean probe(String url, String expect) {
        OkHttpClient client = OkHttp.client(PROBE_TIMEOUT);
        Request.Builder builder = new Request.Builder().url(url).tag(TAG);
        if (expect == null) builder.header("Range", "bytes=0-1023");
        try (Response res = client.newCall(builder.build()).execute()) {
            if (!res.isSuccessful()) return false;
            if (expect == null) return true;
            BufferedSource source = res.body().source();
            source.request(PROBE_BYTES);
            String body = source.getBuffer().readUtf8(Math.min(source.getBuffer().size(), PROBE_BYTES));
            if ("json".equals(expect)) return body.contains("\"list\"") || body.contains("\"class\"");
            return body.contains("<list") || body.contains("<rss") || body.contains("<class");
        } catch (Throwable e) {
            return false;
        }
    }

    private static int safeInt(JsonObject object, String key) {
        try {
            return object.get(key).getAsInt();
        } catch (Throwable e) {
            return -1;
        }
    }

    private static String message(Throwable e, String fallback) {
        String msg = e.getMessage();
        if (TextUtils.isEmpty(msg)) return fallback;
        return msg.length() > 80 ? msg.substring(0, 80) : msg;
    }
}
