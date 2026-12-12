package com.fongmi.android.tv.api.source;

import android.text.TextUtils;

import com.fongmi.android.tv.api.SiteApi;
import com.fongmi.android.tv.api.config.VodConfig;
import com.fongmi.android.tv.bean.Result;
import com.fongmi.android.tv.bean.Site;
import com.github.catvod.net.OkHttp;
import com.github.catvod.utils.Prefers;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/**
 * 「首頁是空的站點」紀錄，只用來<b>在換站點清單裡隱藏</b>這些站點。
 *
 * <p>保守原則（不影響其他功能）：</p>
 * <ul>
 *   <li>只影響「換站點」清單與自動挑首頁站；搜尋、換線路、自動換倉口、站點管理都照舊看得到全部站點
 *       （有些站點首頁空白但搜尋很好用，例如網盤搜尋類）。</li>
 *   <li>「空」= 連線成功、資料讀得出來，但<b>沒有任何分類、也沒有任何影片</b>。連不上、逾時、格式錯誤都不算空，不隱藏。</li>
 *   <li>看到空就隱藏（Mina 2026-12-12：寧可先藏起來）；只要看到一次有內容就立刻恢復。7 天沒再確認的紀錄自動失效。</li>
 *   <li>伺服器每日檢查（sites.json，獨立檔案，舊版 App 不讀）只能檢查 HTTP 站點，爬蟲站點靠本機檢查；
 *       本機只要看過有內容就以本機為準。</li>
 *   <li>目前使用中的站點永遠不隱藏；隱藏後若一個都不剩就全部顯示。</li>
 * </ul>
 */
public final class SiteStatus {

    public static final String REMOTE_URL = "https://raw.githubusercontent.com/fadeboy2000/SammyTVBOX/sources/sites.json";

    private static final String KEY_LOCAL = "site_status_local";
    private static final String KEY_REMOTE = "site_status_remote";
    private static final String KEY_PROBE = "site_status_probe2_";
    private static final int EMPTY_STREAK = 1;
    private static final long EXPIRE = TimeUnit.DAYS.toMillis(7);
    private static final long PROBE_INTERVAL = TimeUnit.HOURS.toMillis(24);
    private static final int MAX_ENTRIES = 3000;
    private static final int MAX_PROBE = 120;

    /** key = 倉口網址 + "\n" + 站點 key；value = {連續空次數（0 = 上次有內容）, 時間}。 */
    private static Map<String, long[]> local;
    private static final java.util.concurrent.atomic.AtomicBoolean probing = new java.util.concurrent.atomic.AtomicBoolean();
    /** 倉口網址 → 伺服器判定為空的站點 key。 */
    private static Map<String, Set<String>> remote;

    private SiteStatus() {
    }

    private static String id(String depot, Site site) {
        return depot + "\n" + site.getKey();
    }

    private static String depot() {
        String url = VodConfig.getUrl();
        return url == null ? "" : url;
    }

    public static boolean isEmpty(Result result) {
        return result != null && !result.hasMsg() && result.getTypes().isEmpty() && result.getList().isEmpty();
    }

    /**
     * 讀首頁並記錄結果。上次閃退後的第一次爬蟲首頁會被 SiteApi 故意跳過（回傳空），那次不記錄，免得誤判成空站。
     */
    public static Result homeContent(Site site) throws Exception {
        boolean skipped = site.getType() != null && site.getType() == 3 && Prefers.getBoolean("crash");
        Result result = SiteApi.homeContent(site);
        if (!skipped && result != null && !result.hasMsg()) record(site, isHollow(site, result));
        return result;
    }

    /**
     * 首頁讀得到，但實際上沒東西可看：沒分類也沒影片；或有分類（例如「綜合配置 / 網盤配置」）但首頁沒影片，
     * 而且前兩個分類的第一頁也都讀得到、卻都是空的（畫面上就是「該分類暫無資料」）。
     * 任何一步連不上 / 出錯都當作「不確定」，回傳 false，不隱藏。
     */
    static boolean isHollow(Site site, Result result) {
        if (result == null || result.hasMsg()) return false;
        if (!result.getList().isEmpty()) return false;
        if (result.getTypes().isEmpty()) return true;
        int checked = 0;
        for (com.fongmi.android.tv.bean.Class type : new ArrayList<>(result.getTypes())) {
            if (checked >= 2) break;
            try {
                Result page = SiteApi.categoryContent(site.getKey(), type.getTypeId(), "1", false, new HashMap<>());
                if (page == null || page.hasMsg()) return false;
                if (!page.getList().isEmpty()) return false;
                checked++;
            } catch (Throwable e) {
                return false;
            }
        }
        return checked > 0;
    }

    /** 記一筆檢查結果：empty = 沒東西可看。 */
    public static void record(Site site, boolean empty) {
        try {
            if (site == null || site.isEmpty()) return;
            String depot = depot();
            if (TextUtils.isEmpty(depot)) return;
            synchronized (SiteStatus.class) {
                Map<String, long[]> map = local();
                String id = id(depot, site);
                long[] old = map.get(id);
                long streak = empty ? (old == null ? 1 : old[0] + 1) : 0;
                map.put(id, new long[]{streak, System.currentTimeMillis()});
                saveLocal(map);
            }
        } catch (Throwable e) {
            e.printStackTrace();
        }
    }

    /** 這個站點要不要在換站點清單裡隱藏。 */
    public static boolean isHidden(Site site) {
        try {
            if (site == null || site.isEmpty()) return false;
            String depot = depot();
            if (TextUtils.isEmpty(depot)) return false;
            synchronized (SiteStatus.class) {
                long[] item = local().get(id(depot, site));
                if (item != null && System.currentTimeMillis() - item[1] < EXPIRE) {
                    if (item[0] == 0) return false;
                    if (item[0] >= EMPTY_STREAK) return true;
                }
                Set<String> keys = remote().get(depot);
                return keys != null && keys.contains(site.getKey());
            }
        } catch (Throwable e) {
            e.printStackTrace();
            return false;
        }
    }

    /** 換站點清單：拿掉隱藏的站點，但保留使用中的站點；全部被隱藏就原樣回傳。 */
    public static List<Site> visible(List<Site> sites, String currentKey) {
        List<Site> items = new ArrayList<>();
        for (Site site : sites) if (site.getKey().equals(currentKey) || !isHidden(site)) items.add(site);
        return items.isEmpty() ? sites : items;
    }

    /** 背景檢測（SourceManager 每輪呼叫，已在背景低優先執行緒）：更新伺服器清單，並檢查目前倉口的非爬蟲站點。 */
    public static void refresh() {
        fetchRemote();
        probeCurrent();
    }

    private static void fetchRemote() {
        try {
            String text = OkHttp.string(SourceSetting.applyProxy(REMOTE_URL));
            if (TextUtils.isEmpty(text) || parseRemote(text) == null) return;
            Prefers.put(KEY_REMOTE, text);
            synchronized (SiteStatus.class) {
                remote = parseRemote(text);
            }
        } catch (Throwable e) {
            e.printStackTrace();
        }
    }

    /**
     * 檢查目前倉口所有站點的首頁（含爬蟲站點，和全站搜尋一樣的讀法），每個倉口每 24 小時一次，
     * 2 條低優先背景執行緒、每站最多等 20 秒。
     */
    public static void probeCurrent() {
        String depot = depot();
        if (TextUtils.isEmpty(depot)) return;
        String key = KEY_PROBE + depot.hashCode();
        if (System.currentTimeMillis() - Prefers.getLong(key, 0) < PROBE_INTERVAL) return;
        if (!probing.compareAndSet(false, true)) return;
        try {
            probe(depot, key);
        } finally {
            probing.set(false);
        }
    }

    private static void probe(String depot, String key) {
        List<Site> sites = new ArrayList<>();
        for (Site site : VodConfig.get().getSites()) {
            sites.add(site);
            if (sites.size() >= MAX_PROBE) break;
        }
        if (sites.isEmpty()) return;
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            List<Future<Result>> futures = new ArrayList<>();
            for (Site site : sites) futures.add(pool.submit(() -> {
                android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);
                if (!depot.equals(depot())) return null;
                return homeContent(site);
            }));
            for (int i = 0; i < futures.size(); i++) {
                try {
                    futures.get(i).get(20, TimeUnit.SECONDS);
                } catch (Throwable ignored) {
                }
            }
            Prefers.put(key, System.currentTimeMillis());
        } finally {
            pool.shutdownNow();
        }
    }

    private static Map<String, long[]> local() {
        if (local != null) return local;
        local = new HashMap<>();
        try {
            String text = Prefers.getString(KEY_LOCAL, "");
            if (!TextUtils.isEmpty(text)) {
                JsonObject object = JsonParser.parseString(text).getAsJsonObject();
                for (Map.Entry<String, JsonElement> entry : object.entrySet()) {
                    JsonArray array = entry.getValue().getAsJsonArray();
                    local.put(entry.getKey(), new long[]{array.get(0).getAsLong(), array.get(1).getAsLong()});
                }
            }
        } catch (Throwable e) {
            e.printStackTrace();
        }
        return local;
    }

    private static void saveLocal(Map<String, long[]> map) {
        long now = System.currentTimeMillis();
        Iterator<Map.Entry<String, long[]>> it = map.entrySet().iterator();
        while (it.hasNext()) if (now - it.next().getValue()[1] > EXPIRE) it.remove();
        while (map.size() > MAX_ENTRIES) {
            String oldest = null;
            long time = Long.MAX_VALUE;
            for (Map.Entry<String, long[]> entry : map.entrySet()) if (entry.getValue()[1] < time) {
                time = entry.getValue()[1];
                oldest = entry.getKey();
            }
            map.remove(oldest);
        }
        JsonObject object = new JsonObject();
        for (Map.Entry<String, long[]> entry : map.entrySet()) {
            JsonArray array = new JsonArray();
            array.add(entry.getValue()[0]);
            array.add(entry.getValue()[1]);
            object.add(entry.getKey(), array);
        }
        Prefers.put(KEY_LOCAL, object.toString());
    }

    private static Map<String, Set<String>> remote() {
        if (remote != null) return remote;
        Map<String, Set<String>> map = parseRemote(Prefers.getString(KEY_REMOTE, ""));
        remote = map == null ? new HashMap<>() : map;
        return remote;
    }

    /** sites.json：{"depots": {"倉口網址": {"empty": ["站點key", ...]}}}；格式不對回傳 null。 */
    static Map<String, Set<String>> parseRemote(String text) {
        try {
            if (TextUtils.isEmpty(text)) return null;
            JsonObject depots = JsonParser.parseString(text).getAsJsonObject().getAsJsonObject("depots");
            if (depots == null) return null;
            Map<String, Set<String>> map = new HashMap<>();
            for (Map.Entry<String, JsonElement> entry : depots.entrySet()) {
                if (!entry.getValue().isJsonObject()) continue;
                JsonElement empty = entry.getValue().getAsJsonObject().get("empty");
                if (empty == null || !empty.isJsonArray()) continue;
                Set<String> keys = new HashSet<>();
                for (JsonElement key : empty.getAsJsonArray()) if (key.isJsonPrimitive()) keys.add(key.getAsString());
                if (!keys.isEmpty()) map.put(entry.getKey(), keys);
            }
            return map;
        } catch (Throwable e) {
            return null;
        }
    }
}
