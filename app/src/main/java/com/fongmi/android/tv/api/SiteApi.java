package com.fongmi.android.tv.api;

import android.text.TextUtils;

import androidx.annotation.NonNull;
import androidx.collection.ArrayMap;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.R;
import com.fongmi.android.tv.api.config.VodConfig;
import com.fongmi.android.tv.bean.Class;
import com.fongmi.android.tv.bean.Result;
import com.fongmi.android.tv.bean.Site;
import com.fongmi.android.tv.bean.Vod;
import com.fongmi.android.tv.player.extractor.Source;
import com.fongmi.android.tv.utils.ResUtil;
import com.fongmi.android.tv.utils.Sniffer;
import com.github.catvod.crawler.Spider;
import com.github.catvod.crawler.SpiderDebug;
import com.github.catvod.net.OkHttp;
import com.github.catvod.utils.Prefers;
import com.github.catvod.utils.Util;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import okhttp3.Call;
import okhttp3.Response;

public class SiteApi {

    public static final String PUSH = "push_agent";

    public static String call(@NonNull Site site, @NonNull ArrayMap<String, String> params) throws IOException {
        if (!site.getExt().isEmpty()) params.put("extend", site.getExt());
        Call call = site.getExt().length() <= 1000 ? OkHttp.newCall(site.getApi(), site.getHeader(), params) : OkHttp.newCall(site.getApi(), site.getHeader(), OkHttp.toBody(params));
        try (Response response = call.execute()) {
            return response.body().string();
        }
    }

    private static boolean isSpider(@NonNull Site site) {
        return site.getType() == 3;
    }

    private static String ac(int type) {
        return type == 0 ? "videolist" : "detail";
    }

    /** 首頁／分類／詳情要不要交給站點程序：背景檢測，或這個站點曾經在主程式裡讓整個程式關掉。 */
    private static boolean remote(Site site) {
        com.fongmi.android.tv.api.remote.SpiderRemote remote = com.fongmi.android.tv.api.remote.SpiderRemote.get();
        return remote.background() || remote.enabled() && com.fongmi.android.tv.api.source.SpiderGuard.isIsolated(site);
    }

    /** 在主程式裡跑站點：前後登記，程式整個被關掉時下次啟動就知道是誰（SpiderGuard）。 */
    private static <T> T guarded(Site site, java.util.concurrent.Callable<T> task) throws Exception {
        if (com.fongmi.android.tv.api.remote.SpiderProcess.isSpider()) return task.call();
        String id = com.fongmi.android.tv.api.source.SpiderGuard.homeId(site);
        com.fongmi.android.tv.api.source.SpiderGuard.begin(id);
        try {
            return task.call();
        } finally {
            com.fongmi.android.tv.api.source.SpiderGuard.endLater(id);
        }
    }

    @NonNull
    public static Result homeContent(@NonNull Site site) throws Exception {
        if (isSpider(site)) {
            boolean crash = Prefers.getBoolean("crash");
            String home = null, video = null;
            // 背景檢測／挑首頁站點：交給站點程序跑，站點崩潰不會關掉整個 App（2026-12-22）
            if (!crash && remote(site)) {
                com.google.gson.JsonObject out = com.fongmi.android.tv.api.remote.SpiderRemote.get().home(site);
                if (out != null) {
                    home = out.has("home") && !out.get("home").isJsonNull() ? out.get("home").getAsString() : "";
                    video = out.has("video") && !out.get("video").isJsonNull() ? out.get("video").getAsString() : "";
                }
            }
            if (home == null) {
                String[] texts = guarded(site, () -> {
                    Spider spider = site.recent().spider();
                    return crash ? new String[]{"", ""} : new String[]{spider.homeContent(true), spider.homeVideoContent()};
                });
                home = texts[0];
                video = texts[1];
            }
            Prefers.put("crash", false);
            SpiderDebug.log("home", home);
            SpiderDebug.log("homeVideo", video);
            Result result = Result.fromJson(home);
            List<Vod> list = Result.fromJson(video).getList();
            if (!list.isEmpty()) result.setList(list);
            setTypes(site, result);
            return result;
        } else if (site.getType() == 4) {
            ArrayMap<String, String> params = new ArrayMap<>();
            params.put("filter", "true");
            String homeContent = call(site.fetchExt(), params);
            SpiderDebug.log("home", homeContent);
            Result result = Result.fromJson(homeContent);
            setTypes(site, result);
            return result;
        } else {
            try (Response response = OkHttp.newCall(site.getApi(), site.getHeader()).execute()) {
                String homeContent = response.body().string();
                SpiderDebug.log("home", homeContent);
                Result result = Result.fromType(site.getType(), homeContent);
                fetchPic(site, result);
                setTypes(site, result);
                return result;
            }
        }
    }

    @NonNull
    public static Result categoryContent(@NonNull String key, @NonNull String tid, @NonNull String page, boolean filter, @NonNull HashMap<String, String> extend) throws Exception {
        SpiderDebug.log("category", "key=%s,tid=%s,page=%s,filter=%s,extend=%s", key, tid, page, filter, extend);
        Site site = VodConfig.get().getSite(key);
        if (isSpider(site)) {
            String categoryContent = remote(site) ? com.fongmi.android.tv.api.remote.SpiderRemote.get().category(site, tid, page, filter, extend) : null;
            if (categoryContent == null) categoryContent = guarded(site, () -> site.recent().spider().categoryContent(tid, page, filter, extend));
            SpiderDebug.log("category", categoryContent);
            return Result.fromJson(categoryContent);
        } else {
            ArrayMap<String, String> params = new ArrayMap<>();
            if (site.getType() == 1 && !extend.isEmpty()) params.put("f", App.gson().toJson(extend));
            if (site.getType() == 4) params.put("ext", Util.base64(App.gson().toJson(extend), Util.URL_SAFE));
            params.put("ac", ac(site.getType()));
            params.put("t", tid);
            params.put("pg", page);
            String categoryContent = call(site, params);
            SpiderDebug.log("category", categoryContent);
            return Result.fromType(site.getType(), categoryContent);
        }
    }

    @NonNull
    public static Result detailContent(@NonNull String key, @NonNull String id) throws Exception {
        SpiderDebug.log("detail", "key=%s,id=%s", key, id);
        Site site = VodConfig.get().getSite(key);
        if (site.isEmpty() && PUSH.equals(key)) {
            Vod vod = new Vod();
            vod.setId(id);
            vod.setName(id);
            vod.setPlayUrl(id);
            vod.setPlayFrom(ResUtil.getString(R.string.push));
            vod.setPic(ResUtil.getString(R.string.push_image));
            Source.get().parse(vod.setFlags());
            return Result.vod(vod);
        } else if (isSpider(site)) {
            String detailContent = remote(site) ? com.fongmi.android.tv.api.remote.SpiderRemote.get().detail(site, id) : null;
            if (detailContent == null) detailContent = guarded(site, () -> site.recent().spider().detailContent(Arrays.asList(id)));
            SpiderDebug.log("detail", detailContent);
            Result result = Result.fromJson(detailContent);
            Source.get().parse(result.getVod().setFlags());
            return result;
        } else {
            ArrayMap<String, String> params = new ArrayMap<>();
            params.put("ac", ac(site.getType()));
            params.put("ids", id);
            String detailContent = call(site, params);
            SpiderDebug.log("detail", detailContent);
            Result result = Result.fromType(site.getType(), detailContent);
            Source.get().parse(result.getVod().setFlags());
            return result;
        }
    }

    @NonNull
    public static Result playerContent(@NonNull String key, @NonNull String flag, @NonNull String id) throws Exception {
        SpiderDebug.log("player", "key=%s,flag=%s,id=%s", key, flag, id);
        Site site = VodConfig.get().getSite(key);
        Source.get().stop();
        if (site.getType() == 3) {
            String playerContent = site.recent().spider().playerContent(flag, id, VodConfig.get().getFlags());
            SpiderDebug.log("player", playerContent);
            Result result = Result.fromJson(playerContent);
            if (result.getFlag().isEmpty()) result.setFlag(flag);
            result.setUrl(Source.get().fetch(result));
            result.setHeader(site.getHeader());
            result.setKey(key);
            return result;
        } else if (site.getType() == 4) {
            ArrayMap<String, String> params = new ArrayMap<>();
            params.put("play", id);
            params.put("flag", flag);
            String playerContent = call(site, params);
            SpiderDebug.log("player", playerContent);
            Result result = Result.fromJson(playerContent);
            if (result.getFlag().isEmpty()) result.setFlag(flag);
            result.setUrl(Source.get().fetch(result));
            result.setHeader(site.getHeader());
            result.setKey(key);
            return result;
        } else if (site.isEmpty() && "push_agent".equals(key)) {
            Result result = new Result();
            result.setUrl(id);
            result.setKey(key);
            result.setParse(0);
            result.setFlag(flag);
            result.setUrl(Source.get().fetch(result));
            SpiderDebug.log("player", result.toString());
            return result;
        } else {
            Result result = new Result();
            result.setUrl(id);
            result.setKey(key);
            result.setFlag(flag);
            result.setHeader(site.getHeader());
            result.setPlayUrl(site.getPlayUrl());
            result.setParse(Sniffer.isVideoFormat(id) && result.getPlayUrl().isEmpty() ? 0 : 1);
            result.setUrl(Source.get().fetch(result));
            SpiderDebug.log("player", result.toString());
            return result;
        }
    }

    @NonNull
    public static Result searchContent(@NonNull Site site, @NonNull String keyword, boolean quick, @NonNull String page) throws Exception {
        // 曾讓程式整個關掉的站點先略過；其餘站點搜尋前後登記，程式死掉時下次啟動就知道是誰（SpiderGuard）
        if (com.fongmi.android.tv.api.source.SpiderGuard.isBlocked(site)) return Result.empty();
        com.fongmi.android.tv.api.source.SpiderGuard.begin(site);
        try {
            return searchContentInner(site, keyword, quick, page);
        } finally {
            com.fongmi.android.tv.api.source.SpiderGuard.end(site);
        }
    }

    @NonNull
    private static Result searchContentInner(@NonNull Site site, @NonNull String keyword, boolean quick, @NonNull String page) throws Exception {
        SpiderDebug.log("search", "site=%s,keyword=%s,quick=%s,page=%s", site.getName(), keyword, quick, page);
        boolean hasPage = !page.equals("1");
        if (isSpider(site)) {
            // 2026-12-22：站點搜尋改在獨立的站點程序裡跑，站點的原生程式崩潰只會關掉那個程序，
            // 不會再讓整個 App 被系統關閉（見 api/remote/SpiderProcess）；叫不起來才在這裡跑。
            String searchContent = null;
            if (com.fongmi.android.tv.api.remote.SpiderRemote.get().enabled()) searchContent = com.fongmi.android.tv.api.remote.SpiderRemote.get().search(site, keyword, quick, page);
            if (searchContent == null) searchContent = hasPage ? site.spider().searchContent(keyword, quick, page) : site.spider().searchContent(keyword, quick);
            SpiderDebug.log("search", searchContent);
            Result result = Result.fromJson(searchContent);
            for (Vod vod : result.getList()) vod.setSite(site);
            return result;
        } else {
            ArrayMap<String, String> params = new ArrayMap<>();
            params.put("wd", keyword);
            params.put("quick", String.valueOf(quick));
            params.put("extend", "");
            if (hasPage) params.put("pg", page);
            String searchContent = call(site, params);
            SpiderDebug.log("search", searchContent);
            Result result = fetchPic(site, Result.fromType(site.getType(), searchContent));
            for (Vod vod : result.getList()) vod.setSite(site);
            return result;
        }
    }

    @NonNull
    public static Result action(@NonNull String key, @NonNull String action) throws Exception {
        Site site = VodConfig.get().getSite(key);
        SpiderDebug.log("action", "key=%s,action=%s", key, action);
        if (site.getType() == 3) return Result.fromJson(site.recent().spider().action(action));
        if (site.getType() == 4) return Result.fromJson(OkHttp.string(action));
        return Result.empty();
    }

    @NonNull
    public static Result fetchPic(@NonNull Site site, @NonNull Result result) throws Exception {
        if (site.getType() > 2 || result.getList().isEmpty() || !result.getVod().getPic().isEmpty()) return result;
        ArrayList<String> ids = new ArrayList<>();
        boolean empty = site.getCategories().isEmpty();
        for (Vod item : result.getList()) if (empty || site.getCategories().contains(item.getTypeName())) ids.add(item.getId());
        if (ids.isEmpty()) return result.clear();
        ArrayMap<String, String> params = new ArrayMap<>();
        params.put("ac", ac(site.getType()));
        params.put("ids", TextUtils.join(",", ids));
        try (Response response = OkHttp.newCall(site.getApi(), site.getHeader(), params).execute()) {
            result.setList(Result.fromType(site.getType(), response.body().string()).getList());
            return result;
        }
    }

    private static void setTypes(@NonNull Site site, @NonNull Result result) {
        result.getTypes().stream().filter(type -> result.getFilters().containsKey(type.getTypeId())).forEach(type -> type.setFilters(result.getFilters().get(type.getTypeId())));
        if (!site.getCategories().isEmpty()) {
            Map<String, Class> typeByName = new HashMap<>();
            result.getTypes().forEach(type -> typeByName.put(type.getTypeName(), type));
            List<Class> types = site.getCategories().stream().map(typeByName::get).filter(Objects::nonNull).toList();
            if (!types.isEmpty()) result.setTypes(types);
        }
        pinFavoriteTypes(result);
    }

    /** 不管哪个站点，日剧 / 日本动画 / 电影 三类排最前面（依此顺序），其余保持站点原顺序。 */
    private static void pinFavoriteTypes(@NonNull Result result) {
        List<Class> types = result.getTypes();
        if (types.isEmpty()) return;
        List<Class> sorted = new java.util.ArrayList<>(types);
        sorted.sort(java.util.Comparator.comparingInt(type -> favoriteRank(type.getTypeName())));
        result.setTypes(sorted);
    }

    private static int favoriteRank(String name) {
        if (name == null) return 3;
        String n = name.replace(" ", "").trim();
        if (n.contains("日剧") || n.contains("日劇")) return 0;
        if (n.contains("日本动画") || n.contains("日本動畫") || n.contains("日本动漫") || n.contains("日本動漫") || n.equals("日漫") || n.equals("日番") || n.equals("番剧") || n.equals("番劇")) return 1;
        if (n.equals("电影") || n.equals("電影") || n.equals("电影片") || n.equals("電影片")) return 2;
        return 3;
    }
}
