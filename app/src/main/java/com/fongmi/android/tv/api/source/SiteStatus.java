package com.fongmi.android.tv.api.source;

import android.os.SystemClock;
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
    private static final String KEY_PROBE = "site_status_probe4_";
    private static final long RETRY_BASE = 30 * 60 * 1000L;
    private static final long RETRY_MAX = 6 * 60 * 60 * 1000L;
    private static final int EMPTY_STREAK = 1;
    private static final long EXPIRE = TimeUnit.DAYS.toMillis(7);
    private static final long PROBE_INTERVAL = TimeUnit.HOURS.toMillis(24);
    private static final int MAX_ENTRIES = 3000;
    private static final int MAX_PROBE = 120;
    /** 一輪站點首頁檢測最多跑多久（到期取消剩下的）。 */
    private static final long PROBE_DEADLINE = TimeUnit.MINUTES.toMillis(12);
    /** 單站最多等多久（逾時取消該站，換下一站）。 */
    private static final long PER_SITE_WAIT = TimeUnit.SECONDS.toMillis(45);

    /** key = 倉口網址 + "\n" + 站點 key；value = {連續空次數（0 = 上次有內容）, 時間}。 */
    private static Map<String, long[]> local;
    private static final java.util.concurrent.atomic.AtomicBoolean probing = new java.util.concurrent.atomic.AtomicBoolean();
    /** 倉口網址 → 伺服器判定為空的站點 key。 */
    private static Map<String, Set<String>> remote;
    /** 倉口網址 → (站點 key → 伺服器評分)。 */
    private static Map<String, Map<String, Integer>> remoteScores;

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
        if (!skipped && result != null && !result.hasMsg()) record(site, isUseless(site, result));
        return result;
    }

    /**
     * 電視盒背景測試一個站點：記錄空不空，並給測試分數（與伺服器同一套標準，只是不測搜尋，按比例換算到 100）。
     * 首頁讀得到 20、首頁速度 20、分類 ≥2 個 15、有影片 20、詳情有播放網址 15。
     */
    static void evaluate(Site site) {
        // 上次閃退後的第一次爬蟲首頁會被故意跳過，那次不能算站點連不上
        boolean skipped = site.getType() != null && site.getType() == 3 && Prefers.getBoolean("crash");
        int score = score(site, false);
        // 30 分以下 = 首頁讀得到但沒東西（見 scoreOnce），和連不上一樣算失敗
        if (score > 30) Favorites.siteOk(site);
        else if (!skipped) Favorites.siteFail(site);
    }

    /**
     * 測一個站點並回傳分數（0~100）。
     * selfTest = false（每日背景檢查）：連不上回傳 -1（不確定），只記錄空不空。
     * selfTest = true（自主測試）：連不上 / 出錯算 0 分。
     */
    public static int score(Site site, boolean selfTest) {
        // 測之前這個站點的程式還沒建 ⇒ 測完就放掉（2026-12-19）。以前背景檢查／自主測試把整個倉口
        // 上百個站點都建起來一直留著，小記憶體盒子操作一陣子就被系統整個關掉。
        // 背景檢查時，測站點不改「目前在用的站點」（播放中的代理會找錯站點）。
        com.fongmi.android.tv.api.loader.BaseLoader loader = com.fongmi.android.tv.api.loader.BaseLoader.get();
        boolean loaded = loader.isLoaded(site);
        // 記下這一代：測到一半換了倉，結束時不會把新倉的同鍵站點摘掉（issue 13）
        Object[] tokens = loader.tokens();
        if (!selfTest) com.fongmi.android.tv.api.loader.BaseLoader.setQuiet(true);
        try {
            // 站點的首頁／分類／詳情都在站點程序裡測（站點崩潰不會關掉整個 App）
            return com.fongmi.android.tv.api.remote.SpiderRemote.inBackground(() -> scoreOnce(site, selfTest));
        } catch (Exception e) {
            return selfTest ? 0 : -1;
        } finally {
            com.fongmi.android.tv.api.loader.BaseLoader.setQuiet(false);
            // 只放掉這次檢測建起來的那個實例（issue 13 b127 複審 P1：在鎖內核對世代與實例）
            if (!loaded) loader.release(site, tokens, loader.peek(site, tokens));
        }
    }

    private static int scoreOnce(Site site, boolean selfTest) {
        boolean skipped = site.getType() != null && site.getType() == 3 && Prefers.getBoolean("crash");
        long start = android.os.SystemClock.elapsedRealtime();
        Result result;
        try {
            result = SiteApi.homeContent(site);
        } catch (Throwable e) {
            return selfTest ? 0 : -1;
        }
        long ms = android.os.SystemClock.elapsedRealtime() - start;
        if (skipped) return -1;
        if (result == null || result.hasMsg()) return selfTest ? 0 : -1;
        boolean hollow = isHollow(site, result);
        List<com.fongmi.android.tv.bean.Vod> items = hollow ? new ArrayList<>() : sample(site, result);
        boolean junk = !hollow && isJunk(result, items);
        int score = points(result.getTypes().size(), ms, items, junk || hollow ? null : site);
        record(site, hollow || junk);
        if (hollow) return Math.min(score, 30);
        if (junk) return Math.min(score, 20);
        return score;
    }

    /**
     * 分數（0~100，伺服器 sites.json 的 scores 也是同一套）：讀得到首頁 15、速度 15、分類 ≥2 個 10、
     * 片數（20 部以上滿分）15、有海報的比例 15、第一部片詳情有播放網址 30（只有線路名稱 15）。
     * 舊版只看「有沒有」，大家都 83 分分不出好壞；現在看片多不多、有沒有海報、能不能播。
     * site = null 時不測詳情（空站 / 非影片站）。
     */
    static int points(int types, long ms, List<com.fongmi.android.tv.bean.Vod> items, Site site) {
        int score = 15 + (ms <= 1000 ? 15 : ms >= 8000 ? 0 : Math.round(15f * (8000 - ms) / 7000)) + (types >= 2 ? 10 : types == 1 ? 5 : 0);
        if (items.isEmpty()) return score;
        int pics = 0;
        for (com.fongmi.android.tv.bean.Vod vod : items) if (!TextUtils.isEmpty(vod.getPic())) pics++;
        score += Math.round(15f * Math.min(items.size(), 20) / 20);
        score += Math.round(15f * pics / items.size());
        if (site == null) return score;
        for (com.fongmi.android.tv.bean.Vod vod : items) {
            if (TextUtils.isEmpty(vod.getId()) || vod.isFolder()) continue;
            try {
                Result detail = SiteApi.detailContent(site.getKey(), vod.getId());
                if (detail != null && !detail.getList().isEmpty()) {
                    if (!detail.getVod().getPlayUrl().isEmpty()) score += 30;
                    else if (!detail.getVod().getFlags().isEmpty()) score += 15;
                }
            } catch (Throwable ignored) {
            }
            break;
        }
        return Math.min(100, score);
    }

    /** 首頁的片；首頁沒有就拿第一個分類第一頁的片（判斷內容用）。 */
    static List<com.fongmi.android.tv.bean.Vod> sample(Site site, Result result) {
        if (!result.getList().isEmpty()) return new ArrayList<>(result.getList());
        if (result.getTypes().isEmpty()) return new ArrayList<>();
        try {
            Result page = SiteApi.categoryContent(site.getKey(), result.getTypes().get(0).getTypeId(), "1", false, new HashMap<>());
            if (page != null && !page.hasMsg()) return new ArrayList<>(page.getList());
        } catch (Throwable ignored) {
        }
        return new ArrayList<>();
    }

    /** 首頁讀得到，但沒東西可看（空站），或明顯不是影片站（網盤設定工具、App 下載站）。 */
    static boolean isUseless(Site site, Result result) {
        if (isHollow(site, result)) return true;
        if (result == null || result.hasMsg()) return false;
        return isJunk(result, sample(site, result));
    }

    private static final java.util.regex.Pattern TOOL_TYPE = java.util.regex.Pattern.compile("(?i)配置|设置|設置|设定|設定|cookie|登录|登錄|线程|線程|授权|授權|扫码|掃碼");
    private static final java.util.regex.Pattern TOOL_ITEM = java.util.regex.Pattern.compile("(?i)配置|设置|設置|cookie|登录|登錄|线程|線程|授权|授權|扫码|掃碼|清除|\\bapk\\b|v8a|arm64|armeabi|v7a|安装包|安裝包|下载地址|下載地址");

    /**
     * 明顯不是影片站（保守判斷，三條任一條成立才算）：
     * ① 分類有一半以上叫「XX配置 / 設置 / Cookie / 登錄…」（網盤設定工具站）；
     * ② 片名有一半以上是「設置登錄信息 / 清除Cookie / 手機-64 v8a…」這類設定或安裝包項目；
     * ③ 全部只有 3 部以內、而且一張海報都沒有。
     */
    static boolean isJunk(Result result, List<com.fongmi.android.tv.bean.Vod> items) {
        if (result == null || result.hasMsg()) return false;
        int types = 0, toolTypes = 0;
        for (com.fongmi.android.tv.bean.Class type : result.getTypes()) {
            types++;
            if (TOOL_TYPE.matcher(type.getTypeName()).find()) toolTypes++;
        }
        if (types >= 2 && toolTypes * 2 >= types) return true;
        if (items == null || items.isEmpty()) return false;
        int toolItems = 0, pics = 0;
        for (com.fongmi.android.tv.bean.Vod vod : items) {
            if (TOOL_ITEM.matcher(vod.getName() + " " + vod.getRemarks()).find()) toolItems++;
            if (!TextUtils.isEmpty(vod.getPic())) pics++;
        }
        if (toolItems * 2 >= items.size()) return true;
        return items.size() <= 3 && pics == 0;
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
        record(site, empty, -1);
    }

    /** score = 電視盒自測分數（0~100），-1 = 這次沒測分數（保留上次的）。 */
    public static void record(Site site, boolean empty, int score) {
        try {
            if (site == null || site.isEmpty()) return;
            String depot = depot();
            if (TextUtils.isEmpty(depot)) return;
            synchronized (SiteStatus.class) {
                Map<String, long[]> map = local();
                String id = id(depot, site);
                long[] old = map.get(id);
                long streak = empty ? (old == null ? 1 : old[0] + 1) : 0;
                long keep = score >= 0 ? score : old == null ? -1 : old[2];
                map.put(id, new long[]{streak, System.currentTimeMillis(), keep});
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
            // 需要「設成略過」的雲盤（設定 → 雲盤帳號）的站點也藏起來
            if (CloudAccount.isSkippedSite(site)) return true;
            // 最愛站點不因檢測分數低而隱藏；真的連不上時由 Favorites 移除
            if (Favorites.isFavorite(site)) return false;
            String depot = depot();
            if (TextUtils.isEmpty(depot)) return false;
            synchronized (SiteStatus.class) {
                int self = selfScore(depot, site);
                if (self >= 0) return self < SELF_MIN;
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
                remoteScores = parseScores(text);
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
        // issue 13 b127 複審 P1：沒跑完的那一輪不寫完成時間，改用有限退避（30 分鐘起，每次加倍，最多 6 小時）再補測
        if (System.currentTimeMillis() < Prefers.getLong(key + "_retry", 0)) return;
        if (!probing.compareAndSet(false, true)) return;
        try {
            probe(depot, key);
        } finally {
            probing.set(false);
        }
    }

    private static void probe(String depot, String key) {
        List<Site> sites = new ArrayList<>();
        // 最愛站點先測：站點太多時一輪測不完，最愛一定要測到
        for (Site site : Favorites.sortSites(VodConfig.get().getSites())) {
            sites.add(site);
            if (sites.size() >= MAX_PROBE) break;
        }
        if (sites.isEmpty()) return;
        // 上一輪沒跑完時已完成的站，這一輪不再重測（只補未完成的）
        Set<String> done = new HashSet<>();
        // 已完成清單超過一個檢測週期就作廢（整輪重測）
        String doneText = System.currentTimeMillis() - Prefers.getLong(key + "_done_at", 0) < PROBE_INTERVAL ? Prefers.getString(key + "_done", "") : "";
        if (!TextUtils.isEmpty(doneText)) java.util.Collections.addAll(done, doneText.split("\n"));
        // 新的一輪：記下這一輪開始的時間
        if (TextUtils.isEmpty(doneText)) Prefers.put(key + "_done_at", System.currentTimeMillis());
        Set<String> finished = java.util.Collections.synchronizedSet(new HashSet<>(done));
        List<Site> todo = new ArrayList<>();
        for (Site site : sites) if (!done.contains(site.getKey())) todo.add(site);
        if (todo.isEmpty()) {
            markProbeComplete(key);
            return;
        }
        sites = todo;
        ExecutorService pool = Executors.newFixedThreadPool(2);
        final long[] probeDeadline = {SystemClock.elapsedRealtime() + PROBE_DEADLINE};
        try {
            List<Future<Result>> futures = new ArrayList<>();
            for (Site site : sites) futures.add(pool.submit(() -> {
                android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);
                if (!depot.equals(depot())) return null;
                // 待機中不再測（這一輪不算完成，亮屏後下次再測）
                if (!com.fongmi.android.tv.utils.MemoryWatch.isInteractive()) return null;
                // 被擋下的站點是刻意不測，算這一站已處理
                if (SpiderGuard.isBlocked(site)) {
                    finished.add(site.getKey());
                    return null;
                }
                // 待回收的站點太多（清理卡住或還在寬限期）就先等，不再建新的（issue 13 P1）；等到截止就放棄這一站
                while (com.fongmi.android.tv.api.loader.BaseLoader.pendingRelease() > com.fongmi.android.tv.api.loader.BaseLoader.PENDING_BUDGET
                        || com.fongmi.android.tv.utils.ThreadWatch.count() > com.fongmi.android.tv.utils.ThreadWatch.HIGH) {
                    if (SystemClock.elapsedRealtime() > probeDeadline[0] || !depot.equals(depot())) return null;
                    Thread.sleep(2000);
                }
                SpiderGuard.begin(site);
                try {
                    evaluate(site);
                    finished.add(site.getKey());
                } finally {
                    SpiderGuard.end(site);
                }
                return null;
            }));
            // 整輪共用一個截止時間：以前每個站各等 45 秒，兩條執行緒都卡住時後面排隊的站會一個個再等 45 秒，
            // 120 站理論上要等 90 分鐘。現在到期就收工，沒跑完的下次再測（不記完成時間）。
            long deadline = probeDeadline[0];
            boolean complete = true;
            for (int i = 0; i < futures.size(); i++) {
                long left = deadline - SystemClock.elapsedRealtime();
                if (left <= 0 || !depot.equals(depot()) || !com.fongmi.android.tv.utils.MemoryWatch.isInteractive()) {
                    complete = false;
                    break;
                }
                try {
                    futures.get(i).get(Math.min(left, PER_SITE_WAIT), TimeUnit.MILLISECONDS);
                } catch (java.util.concurrent.TimeoutException e) {
                    futures.get(i).cancel(true);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    complete = false;
                    break;
                } catch (Throwable ignored) {
                }
            }
            // 「每個站都真的評估過」才算完成：以前等待超時、待回收過多而 0 站評估也會寫入完成，下次延後 24 小時
            if (complete) {
                synchronized (finished) {
                    for (Site site : sites) if (!finished.contains(site.getKey())) {
                        complete = false;
                        break;
                    }
                }
            }
            if (complete) markProbeComplete(key);
            else markProbePartial(key, finished);
        } finally {
            pool.shutdownNow();
        }
    }

    private static void markProbeComplete(String key) {
        Prefers.put(key, System.currentTimeMillis());
        Prefers.put(key + "_done", "");
        Prefers.put(key + "_retry", 0L);
        Prefers.put(key + "_fails", 0);
    }

    private static void markProbePartial(String key, Set<String> finished) {
        StringBuilder sb = new StringBuilder();
        synchronized (finished) {
            for (String k : finished) {
                if (sb.length() > 0) sb.append('\n');
                sb.append(k);
            }
        }
        Prefers.put(key + "_done", sb.toString());
        int fails = Math.min(Prefers.getInt(key + "_fails", 0) + 1, 8);
        Prefers.put(key + "_fails", fails);
        long backoff = Math.min(RETRY_BASE << (fails - 1), RETRY_MAX);
        Prefers.put(key + "_retry", System.currentTimeMillis() + backoff);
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
                    long score = array.size() > 2 ? array.get(2).getAsLong() : -1;
                    local.put(entry.getKey(), new long[]{array.get(0).getAsLong(), array.get(1).getAsLong(), score});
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
            array.add(entry.getValue()[2]);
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

    private static Map<String, Map<String, Integer>> remoteScores() {
        if (remoteScores != null) return remoteScores;
        remoteScores = parseScores(Prefers.getString(KEY_REMOTE, ""));
        return remoteScores;
    }

    /** sites.json 的 depots.*.scores：{"站點key": 0~100}；沒有或格式不對就是空的。 */
    static Map<String, Map<String, Integer>> parseScores(String text) {
        Map<String, Map<String, Integer>> map = new HashMap<>();
        try {
            if (TextUtils.isEmpty(text)) return map;
            JsonObject depots = JsonParser.parseString(text).getAsJsonObject().getAsJsonObject("depots");
            if (depots == null) return map;
            for (Map.Entry<String, JsonElement> entry : depots.entrySet()) {
                if (!entry.getValue().isJsonObject()) continue;
                Map<String, Integer> items = new HashMap<>();
                // emu = 伺服器模擬器實測（含爬蟲站點）；scores = 伺服器直接測 HTTP 站點，兩者都有時用 scores
                for (String field : new String[]{"emu", "scores"}) {
                    JsonElement scores = entry.getValue().getAsJsonObject().get(field);
                    if (scores == null || !scores.isJsonObject()) continue;
                    for (Map.Entry<String, JsonElement> item : scores.getAsJsonObject().entrySet()) {
                        try {
                            items.put(item.getKey(), item.getValue().getAsInt());
                        } catch (Throwable ignored) {
                        }
                    }
                }
                if (!items.isEmpty()) map.put(entry.getKey(), items);
            }
        } catch (Throwable ignored) {
        }
        return map;
    }

    /** 伺服器評分（每晚伺服器測的），沒有回傳 -1。 */
    public static int serverScore(Site site) {
        try {
            if (site == null || site.isEmpty()) return -1;
            String depot = depot();
            if (TextUtils.isEmpty(depot)) return -1;
            synchronized (SiteStatus.class) {
                Map<String, Integer> scores = remoteScores().get(depot);
                Integer server = scores == null ? null : scores.get(site.getKey());
                return server == null ? -1 : Math.max(0, Math.min(100, server));
            }
        } catch (Throwable e) {
            return -1;
        }
    }

    /**
     * 換站點清單裡 ★ 觀看分數後面的兩個分數，三者分開存、分開算、互不混用：
     * 「伺服器NN」= 每晚伺服器測的；「自測NN」= 在這台電視按「自主測試」測出來的。
     */
    public static String scoreLabel(Site site) {
        int server = serverScore(site);
        int self;
        synchronized (SiteStatus.class) {
            self = site == null ? -1 : selfScore(depot(), site);
        }
        return (server < 0 ? "" : "　伺服器" + server) + (self < 0 ? "" : "　自測" + self);
    }

    /** 換站點清單排序：最愛站點最前面，其餘伺服器評分高的在前，沒有伺服器分數的排在後面（維持原順序）。 */
    public static List<Site> sortByServer(List<Site> sites) {
        List<Site> items = new ArrayList<>(sites);
        Map<String, Integer> score = new HashMap<>();
        for (Site site : items) score.put(site.getKey(), serverScore(site));
        items.sort((a, b) -> Integer.compare(score.get(b.getKey()), score.get(a.getKey())));
        return Favorites.sortSites(items);
    }

    /* ---------- 自主測試分數（Prefers site_selftest：id → [分數, 時間]） ---------- */

    private static final String KEY_SELF = "site_selftest";
    /** 自主測試低於這個分數（含連不上 = 0）就在換站點清單隱藏。 */
    public static final int SELF_MIN = 40;
    private static final long SELF_EXPIRE = TimeUnit.DAYS.toMillis(14);
    private static Map<String, long[]> self;

    private static Map<String, long[]> self() {
        if (self != null) return self;
        self = new HashMap<>();
        try {
            String text = Prefers.getString(KEY_SELF, "");
            if (!TextUtils.isEmpty(text)) {
                JsonObject object = JsonParser.parseString(text).getAsJsonObject();
                for (Map.Entry<String, JsonElement> entry : object.entrySet()) {
                    JsonArray array = entry.getValue().getAsJsonArray();
                    self.put(entry.getKey(), new long[]{array.get(0).getAsLong(), array.get(1).getAsLong()});
                }
            }
        } catch (Throwable e) {
            e.printStackTrace();
        }
        return self;
    }

    private static int selfScore(String depot, Site site) {
        if (TextUtils.isEmpty(depot) || site == null) return -1;
        long[] item = self().get(id(depot, site));
        if (item == null || System.currentTimeMillis() - item[1] > SELF_EXPIRE) return -1;
        return (int) item[0];
    }

    public static synchronized void recordSelf(String depot, Site site, int score) {
        try {
            if (TextUtils.isEmpty(depot) || site == null || site.isEmpty() || score < 0) return;
            Map<String, long[]> map = self();
            map.put(id(depot, site), new long[]{score, System.currentTimeMillis()});
            long now = System.currentTimeMillis();
            map.entrySet().removeIf(entry -> now - entry.getValue()[1] > SELF_EXPIRE);
            JsonObject object = new JsonObject();
            for (Map.Entry<String, long[]> entry : map.entrySet()) {
                JsonArray array = new JsonArray();
                array.add(entry.getValue()[0]);
                array.add(entry.getValue()[1]);
                object.add(entry.getKey(), array);
            }
            Prefers.put(KEY_SELF, object.toString());
        } catch (Throwable e) {
            e.printStackTrace();
        }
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
