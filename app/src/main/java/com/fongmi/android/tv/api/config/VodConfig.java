package com.fongmi.android.tv.api.config;

import android.text.TextUtils;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.R;
import com.fongmi.android.tv.api.Decoder;
import com.fongmi.android.tv.api.loader.BaseLoader;
import com.fongmi.android.tv.api.source.SourceHealth;
import com.fongmi.android.tv.api.source.SourceManager;
import com.fongmi.android.tv.api.source.SourceSetting;
import com.fongmi.android.tv.bean.Config;
import com.fongmi.android.tv.bean.Depot;
import com.fongmi.android.tv.bean.Parse;
import com.fongmi.android.tv.bean.Rule;
import com.fongmi.android.tv.bean.Site;
import com.fongmi.android.tv.event.ConfigEvent;
import com.fongmi.android.tv.event.RefreshEvent;
import com.fongmi.android.tv.impl.Callback;
import com.fongmi.android.tv.utils.Notify;
import com.fongmi.android.tv.utils.ResUtil;
import com.fongmi.android.tv.utils.SiteVisibility;
import com.fongmi.android.tv.utils.UrlUtil;
import com.github.catvod.bean.Doh;
import com.github.catvod.bean.Header;
import com.github.catvod.bean.Proxy;
import com.github.catvod.utils.Json;
import com.google.gson.JsonObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

public class VodConfig extends BaseConfig {

    private static final String TAG = VodConfig.class.getSimpleName();

    private Site home;
    private String wall;
    /** 离线解析标记（loadFromCache 置位）：initSite 据此跳过 parseJar，防主线程同步下载 jar ⇒ ANR。 */
    private boolean offlineParsing;
    /** 正在用上次存的內容（見 {@link #loadLast}）：網路可能整個不通，站點程式下載不到也要先把站點列出來。 */
    private volatile boolean usingLast;
    private Parse parse;
    private List<Doh> doh;
    private List<Rule> rules;
    /** 配置里的全量站点（不做任何过滤：站源管理页要用它，否则被关掉的源再也找不回来）。 */
    private List<Site> sites;
    /** 用户「已打开」的可见站点：{@code sites} 减去被关掉的。所有取内容的入口都读它。 */
    private List<Site> visibleSites;
    /** sites 的 key → Site 索引（配置装载时一次性建好，见 setSites）。 */
    private Map<String, Site> siteIndex;
    private List<String> ads;
    private List<String> flags;
    private List<Parse> parses;

    public static VodConfig get() {
        return Loader.INSTANCE;
    }

    public static int getCid() {
        return get().getConfig().getId();
    }

    public static String getUrl() {
        return get().getConfig().getUrl();
    }

    public static String getDesc() {
        return get().getConfig().getDesc();
    }

    public static int getHomeIndex() {
        return get().getSites().indexOf(get().getHome());
    }

    public static boolean hasParse() {
        return !get().getParses().isEmpty();
    }

    public static void load(Config config, Callback callback) {
        get().invalidateRound();
        get().clear().config(config).load(callback);
    }

    /**
     * b103：下一次 {@link #load} 是「冷啟動已經用本機快取顯示首頁」之後的背景檢查。
     * 抓回來的配置和快取一字不差時，只補上離線時略過的部分（spider jar、網址形式的規則），
     * 不重建站點、不發 {@link ConfigEvent#vod()}，首頁不會再整個重新載入一次。
     */
    private volatile boolean quietNext;
    /** 最近一次 load 是否「和快取相同、靜默完成」。 */
    private volatile boolean lastUnchanged;

    public VodConfig quietNext() {
        quietNext = true;
        return this;
    }

    public boolean wasUnchanged() {
        return lastUnchanged;
    }

    /**
     * b104（issue 13 第 5 項）：記憶體裡「真正已套用」的那份配置是哪一列、內容是什麼。
     *
     * <p>冷啟動先用快取顯示 A，{@link #init()} 再因排定切倉把 {@code this.config} 換成 B。
     * 以前靜默比對拿 B 的快取和 B 的線上內容比，一樣就略過 ⇒ 畫面和站點還是 A。
     * 現在只認這裡記下的已套用 ID 與內容：同一列、同一份 JSON 才可以略過刷新。</p>
     */
    private volatile Config applied;
    private volatile String appliedJson;

    private void markApplied(Config config, String json) {
        applied = config;
        appliedJson = json;
    }

    public VodConfig init() {
        return config(SourceManager.get().resolveStartup(Config.vod()));
    }

    public VodConfig config(Config config) {
        this.config = config;
        return this;
    }

    public VodConfig clear() {
        ads = null;
        doh = null;
        home = null;
        wall = null;
        parse = null;
        sites = null;
        visibleSites = null;
        siteIndex = null;
        flags = null;
        rules = null;
        parses = null;
        markApplied(null, null);
        BaseLoader.get().clear();
        RuleConfig.get().invalidate();
        return this;
    }

    @Override
    protected String getTag() {
        return TAG;
    }

    @Override
    protected Config defaultConfig() {
        return Config.vod();
    }

    @Override
    protected void postEvent() {
        super.postEvent();
        if (lastUnchanged) return;
        ConfigEvent.vod();
    }

    @Override
    protected void load(Config config) throws Throwable {
        boolean quiet = quietNext;
        quietNext = false;
        lastUnchanged = false;
        try {
            int quietResult = quiet ? loadQuiet(config) : QUIET_SKIP;
            if (quietResult == QUIET_SAME) lastUnchanged = true;
            if (quietResult == QUIET_SKIP) loadDirect(config);
            checkRound();
            if (!inDepot()) SourceManager.get().onLoaded(this.config);
            if (!inDepot()) com.fongmi.android.tv.api.source.Favorites.onConfigLoaded(this.config.getUrl(), getRawSites());
        } catch (Throwable e) {
            // depot 子仓逐个尝试期间不做 failover：那条路径自己会换下一个子仓
            if (inDepot() || isCanceled(e) || config.isEmpty() || isStale()) throw e;
            SourceManager.get().onLoadFailed(config, e);
            if (!isLoaded() && loadLast(config)) return;
            if (SourceSetting.isEnabled() && !com.fongmi.android.tv.api.source.SelfTest.isRunning() && failover(config)) return;
            // b104：記憶體裡還有上一份可用配置（例如冷啟動快取的 A，排定切到 B 但 B 失敗）時，
            //       config 指回那一份，畫面上的站點和倉口名稱才對得上；沒有可用配置才停在失敗的這一份。
            Config keep = applied;
            this.config = isLoaded() && keep != null ? keep : config;
            throw e;
        }
    }

    /**
     * 換倉口／重新載入時會先清空，這時倉口剛好暫時抓不到（逾時、回傳亂碼）就變成一個站點都沒有
     * （2026-12-24 反覆測試）。這個倉口以前成功載入過就先用上次的內容，下次再更新。
     */
    private boolean loadLast(Config config) throws Throwable {
        Config item = Config.find(config.getUrl(), VOD);
        if (item == null || countSites(item.getJson()) == 0) return false;
        try {
            checkRound();
            usingLast = true;
            checkJson(config, Json.parse(item.getJson()).getAsJsonObject());
            checkRound();
            if (!isLoaded()) return false;
            markApplied(config, item.getJson());
            App.post(() -> Notify.show(R.string.source_use_last));
            return true;
        } catch (Throwable e) {
            if (isCanceled(e) || isStale()) throw e;
            e.printStackTrace();
            return false;
        } finally {
            usingLast = false;
        }
    }

    /**
     * 背景檢查（b103）：配置內容和本機快取相同 → 只補 spider jar 與網址形式的規則，回傳 true。
     * 不同（倉口更新了）或任何意外 → 回傳 false，照舊完整載入。
     */
    private static final int QUIET_SKIP = 0;
    private static final int QUIET_SAME = 1;
    private static final int QUIET_CHANGED = 2;

    private int loadQuiet(Config config) throws Throwable {
        // b104：比對對象是「記憶體裡真正已套用」的那份（loadFromCache 記下），不是 this.config ——
        //       排定切倉時 init() 已先把 this.config 換成 B，拿 B 跟 B 比會誤判相同、留下 A 的站點。
        String cached = appliedJson;
        Config done = applied;
        if (!isLoaded() || config == null || done == null || done.getId() != config.getId() || TextUtils.isEmpty(cached)) return QUIET_SKIP;
        String json = Decoder.getJson(UrlUtil.convert(config.getUrl()), TAG);
        JsonObject object = Json.parse(json).getAsJsonObject();
        if (!cached.equals(json)) {
            // 內容變了：這次的下載直接拿來完整載入，不再抓第二次（先驗證，空倉不會蓋掉現有站點）
            validate(config, object, false);
            checkJson(config, object);
            if (!getRawSites().isEmpty()) saveCache(config, json);
            if (!object.has("urls")) markApplied(config, json);
            return QUIET_CHANGED;
        }
        checkRound();
        initList(object);
        loadSpider(Json.safeString(object, "spider"));
        return QUIET_SAME;
    }

    private void loadDirect(Config config) throws Throwable {
        loadDirect(config, false, false);
    }

    /**
     * @param backup     true = 備援倉（failover）：一定要有站點才算數，純直播配置也不收
     * @param clearFirst true = 驗證通過後才清掉目前配置（failover 用；驗證失敗時目前的站點原封不動）
     */
    private void loadDirect(Config config, boolean backup, boolean clearFirst) throws Throwable {
        String json = Decoder.getJson(UrlUtil.convert(config.getUrl()), TAG);
        JsonObject object = Json.parse(json).getAsJsonObject();
        // b104（issue 13 第 1 項）：先驗證再套用。空站點陣列以前會被當成功：使用中的站點、首頁、停用設定全被清空，
        //       備援也不再往下試。
        validate(config, object, backup);
        // 這輪已被新一輪載入取代（換倉、手動刷新）就不提交，舊結果不能蓋掉新的
        if (Thread.currentThread().isInterrupted()) throw new InterruptedException("config load replaced");
        checkRound();
        if (clearFirst) clear();
        checkJson(config, object);
        checkRound();
        // 沒解析出任何站點的結果不寫快取，免得下次冷啟動用空倉蓋掉上一份可用的
        if (!getRawSites().isEmpty()) saveCache(config, json);
        if (!object.has("urls")) markApplied(config, json);
    }

    /**
     * 套用前先檢查站點（不動任何使用中的狀態）。
     *
     * <ul>
     *   <li>多倉（urls）、錯誤訊息（msg）交給 {@link #checkJson}：多倉會逐個子倉各自走這裡。</li>
     *   <li>沒有任何站點：備援倉、多倉的子倉、或這個倉口上次有站點（快取裡有）→ 當作失敗，保留上一份可用配置。</li>
     *   <li>沒有站點但有直播：使用者自己設的純直播配置，照常套用。</li>
     * </ul>
     */
    private void validate(Config config, JsonObject object, boolean backup) throws Exception {
        if (object.has("msg") || object.has("urls")) return;
        if (countSites(object) > 0) return;
        boolean liveOnly = !Json.isEmpty(object, "lives");
        boolean hadSites = config != null && countSites(config.getJson()) > 0;
        if (backup || inDepot() || hadSites || !liveOnly) throw new Exception("Config has no sites");
    }

    private static int countSites(String json) {
        try {
            if (TextUtils.isEmpty(json)) return 0;
            return countSites(Json.parse(json).getAsJsonObject());
        } catch (Throwable e) {
            return 0;
        }
    }

    private static int countSites(JsonObject object) {
        int count = 0;
        for (com.google.gson.JsonElement item : Json.safeListElement(object, "sites")) if (item != null && item.isJsonObject()) count++;
        return count;
    }

    /**
     * 自動倉口：目前倉口載入失敗時，依檢測分數改用其他健康倉口（最多嘗試 3 個）。
     */
    private boolean failover(Config failed) throws Throwable {
        for (SourceHealth item : SourceManager.get().failoverCandidates(failed.getUrl(), 3)) {
            Config previous = this.config;
            try {
                Config next = Config.find(item.getUrl(), item.getName(), VOD);
                // b104：備援倉先驗證（要有站點）才清掉目前配置；回傳空站點就換下一個備援倉
                this.config = next;
                loadDirect(next, true, true);
                next.update();
                SourceManager.get().onLoaded(next);
                String from = failed.getDesc();
                App.post(() -> Notify.show(ResUtil.getString(R.string.source_switched_from, from, next.getDesc())));
                return true;
            } catch (Throwable e) {
                Config tried = this.config;
                // 驗證沒過時什麼都還沒清：把 config 指回原本那份，站點和停用設定保持原樣
                this.config = previous;
                if (isCanceled(e)) throw e;
                SourceManager.get().onLoadFailed(tried, e);
            }
        }
        // b104：全部備援都失敗時不再 clear() —— 保留上一份可用配置（含停用設定、最後成功時間）
        return false;
    }

    /**
     * 把这次成功拉到的配置 JSON 落盘，供 {@link #loadFromCache()} 冷启动时零网络重建。
     *
     * <p>⛔ <b>只在非 depot 形态时落盘</b>：depot（带 {@code urls} 字段）解析时会
     * {@code Config.delete(config.getUrl())} 换掉主配置行，写进去的 json 与新行对不上号，
     * 冷启动读出来会用错源。</p>
     *
     * <p>⛔ <b>写盘失败绝不影响本次加载</b>：缓存只是加速手段，丢了只是慢一点，
     * 绝不能因为写库失败把已经成功的配置判成失败（否则老人白等一次）。</p>
     */
    private void saveCache(Config config, String json) {
        try {
            if (json == null) return;
            JsonObject object = Json.parse(json).getAsJsonObject();
            if (object.has("urls")) return;
            Config item = Config.find(config.getUrl(), VOD);
            if (item == null || item.isEmpty()) return;
            item.json(json).update();
            // 呼叫端稍後會對自己手上的 config 物件再 update()（BaseConfig.loadConfig / failover），
            // 那是整列寫回：物件裡若還是舊 json 就會把剛存好的新快取蓋回舊版。這裡同步新值。
            //（item 就是用 config 的網址查出來的同一列。）
            config.json(json);
            Config current = this.config;
            if (current != null && current != config && current.getId() == item.getId()) current.json(json);
        } catch (Throwable e) {
            e.printStackTrace();
        }
    }

    /**
     * 从本地缓存的配置 JSON 直接重建内存态 —— <b>不发起任何网络请求</b>。
     *
     * <p>2026-10-16（R62）：冷启动时 {@link #isLoaded()} 只看内存里的 {@code sites}，
     * 而 {@code sites} 只能由 {@link #load(Config)} 走完一次网络往返才填得上。
     * 于是「上次成功加载过、但本次开机没网」时 {@code S=false} ⇒ {@code evaluateBoot()}
     * 判成「数据源没就绪」⇒ <b>在启动画面干等一个不会来的网络</b>。</p>
     *
     * <p>解法就是启用 {@code Config} 早就存在的 {@code json} 列（Room 列已建、零迁移）。
     * 本方法在冷启动早期同步调用，让 {@code S} 立刻为真 ⇒ <b>门控代码一行都不用改</b>，
     * 后台仍会照常走 {@code load()} 刷新。</p>
     *
     * @return 是否真的用缓存重建成功（没有缓存 / 缓存已失效 / 解析失败都返回 false）
     */
    public boolean loadFromCache() {
        if (isLoaded()) return true;
        // ⚠ 不能用 Config.vod()：它 findOne 不到时会 create 一个**空壳**（json 为 null），
        // 必须自己判 json 非空，否则会把「没有缓存」误当成「有缓存但解析不出」。
        Config item = Config.findOne(VOD);
        if (item == null || TextUtils.isEmpty(item.getJson())) return false;
        // 离线解析标记：initSite 据此跳过 parseJar（防主线程同步下载 spider jar ⇒ ANR）。
        offlineParsing = true;
        try {
            JsonObject object = Json.parse(item.getJson()).getAsJsonObject();
            if (object.has("urls")) return false;   // depot 形态不支持就地复用，走正常网络流程
            // ⛔ R63 修正：必须把缓存行赋给 this.config（R62 漏了）——否则本方法返回后
            // this.config 仍为 null，getConfig() 只能每次 fallback 到 defaultConfig() 新建对象，
            // 而 initView 末尾的 checkBootDirect() 正好落在这个窗口内。
            // ⛔ 不要把缓存 JSON 再写回数据库（读缓存时避免无谓写放大），只重建内存态即可。
            if (this.config == null) config(item);
            parseConfig(this.config, object);
            // b104：記下「真正已套用」的列與內容，背景靜默比對只認這一份（issue 13 第 5 項）
            if (isLoaded()) markApplied(this.config, this.config == item ? item.getJson() : null);
            return isLoaded();
        } catch (Throwable e) {
            e.printStackTrace();
            return false;
        } finally {
            offlineParsing = false;
        }
    }

    /**
     * 配置是否装载成功。
     *
     * <p>⛔ 必须看<b>全量</b> {@link #getRawSites()}，不能看过滤后的 {@link #getSites()}：
     * 用户可能把所有站点都关掉（或配置里全是用不了的网盘源），此时可见列表为空，
     * 但配置本身是好的 —— 用可见列表判空会让启动门控永远认为「数据源没就绪」，
     * 卡在启动画面转圈出不来。</p>
     */
    @Override
    protected boolean isLoaded() {
        return !getRawSites().isEmpty();
    }

    private void checkJson(Config config, JsonObject object) throws Throwable {
        if (object.has("msg")) {
            throw new Exception(object.get("msg").getAsString());
        } else if (object.has("urls")) {
            parseDepot(config, object);
        } else {
            // ⛔ 普通配置必须清掉 depot 标记：否则「先导 depot、再导普通配置」时指纹仍沿用
            // 旧 depot 的 URL ⇒ 两份配置的站源选择互相串味。
            // 但不能在 depot 递归加载子配置时清（那条路径正需要保留），所以用 inDepot 区分。
            if (!inDepot()) SiteVisibility.setDepotUrl(null);
            parseConfig(config, object);
        }
    }

    /**
     * depot 递归加载子配置期间为 true：此时不得清空 depotUrl（见 checkJson）。
     * 每條執行緒各自一份：連續換倉時，被取代的那一輪收尾不能把新一輪的標記清掉。
     */
    private final ThreadLocal<Boolean> depotRound = new ThreadLocal<>();

    private boolean inDepot() {
        return Boolean.TRUE.equals(depotRound.get());
    }

    private void parseDepot(Config config, JsonObject object) throws Throwable {
        // depot 多源集合按「导入时这份配置的 URL」整体共用一份站源选择：
        // 否则切换子源时选择会整个变掉，用户会以为设置丢了。
        String previousDepot = SiteVisibility.getDepotUrl();
        SiteVisibility.setDepotUrl(config.getUrl());
        List<Depot> items = Depot.arrayFrom(object.getAsJsonArray("urls").toString());
        List<Config> configs = new ArrayList<>();
        for (Depot item : items) configs.add(Config.find(item, VOD));
        if (configs.isEmpty()) {
            SiteVisibility.setDepotUrl(previousDepot);
            throw new Exception("Depot urls is empty");
        }
        // 自動倉口：有檢測資料時，分數高的子倉優先嘗試
        configs = SourceManager.get().sortByScore(configs);
        depotRound.set(true);
        Throwable lastError = null;
        boolean found = false;
        try {
            // R129：**多仓必须逐个尝试**。原先只 load(configs.get(0))：第一个子仓挂了
            //   （网络/格式/空站点）就整体失败 ⇒ 首页 sites 为空 ⇒ 「首次导入多仓后一直转圈」。
            //   现在依次试，直到某个子仓真的解析出站点；全部失败才把最后一个异常抛出去。
            for (Config item : configs) {
                checkRound();
                try {
                    load(this.config = item);
                    if (!getRawSites().isEmpty()) {
                        lastError = null;
                        found = true;
                        break;
                    }
                } catch (Throwable e) {
                    if (isStale()) throw e;
                    lastError = e;
                }
            }
            if (lastError != null) throw lastError;
            // b102（複審）：每個子倉都「正常回傳但沒有站點」時，以前會當成功 —— 啟用最後一個空子倉、
            //       還把父倉設定刪掉。現在當作失敗：保留父倉，交給外層換備援倉。
            if (!found) throw new Exception("Depot has no sites");
        } catch (Throwable e) {
            // b104：整個多倉失敗 → 停用設定的桶指回原本那份
            if (!isStale()) SiteVisibility.setDepotUrl(previousDepot);
            throw e;
        } finally {
            depotRound.remove();
        }
        // ⚠ 2026-10-16 审计修复（P1）：findOne 按 time DESC 取「当前配置」，而 Config.create()
        // 新建的子行 time=0。原先子行的激活时间戳全靠 saveCache() 的 update() 顺手补上——
        // 激活语义寄生在另一条路径的副作用上；一旦 saveCache 提前 return，冷启动就会
        // 解析到 time 更大的【旧配置行】，表现为「导入 depot 后重启回到了换之前的源」。
        // 在这里显式 update()，激活语义自洽。
        this.config.update();
        Config.delete(config.getUrl(), VOD);
    }

    private void parseConfig(Config config, JsonObject object) throws Exception {
        checkRound();
        initList(object);
        initLive(config, object);
        initWall(config, object);
        initSite(config, object);
        checkRound();
        initParse(config, object);
        config.setLogo(Json.safeString(object, "logo"));
        config.setAssrt(Json.safeString(object, "assrt"));
        config.setNotice(Json.safeString(object, "notice"));
        config.setDanmaku(Json.safeString(object, "danmaku"));
    }

    private void initList(JsonObject object) {
        // offlineParsing（loadFromCache）期间禁止联网：这四个字段写成 URL 时会同步下载，
        // 而本方法的调用链顶端是 HomeActivity#initView 主线程 ⇒ 最坏 4×30s 完全无响应。
        // 后台 load() 成功后会以 allowNetwork=true 重建，URL 形式的规则届时补齐。
        boolean net = !offlineParsing;
        com.google.gson.JsonArray headers = fetchArray(object, "headers", net);
        com.google.gson.JsonArray proxy = fetchArray(object, "proxy", net);
        setHeaders(Header.arrayFrom(headers));
        setProxy(Proxy.arrayFrom(proxy));
        setRules(Rule.arrayFrom(fetchArray(object, "rules", net)));
        setDoh(Doh.arrayFrom(fetchArray(object, "doh", net)));
        setFlags(Json.safeListString(object, "flags"));
        setHosts(Json.safeListString(object, "hosts"));
        // 搜尋站點在另一個程序跑，連線規則要同步過去
        com.fongmi.android.tv.api.remote.SpiderRemote.setNet(headers, proxy, Json.safeListString(object, "hosts"));
        setAds(Json.safeListString(object, "ads"));
    }

    private void initLive(Config config, JsonObject object) {
        if (Json.isEmpty(object, "lives")) return;
        Config temp = Config.find(config, LIVE).save();
        boolean sync = LiveConfig.get().needSync(config.getUrl());
        // ⛔ 离线重建时必须把 allowLoader 关掉：LiveConfig#initLive 里的 parseJar 在 jar
        //    未缓存/md5 不符时会同步下载整个 spider jar（数十 MB、OkHttp 超时 30s），
        //    而这条链也在主线程上。直播频道列表仍照常解析，Spider 等后台 load() 再装载。
        if (sync) LiveConfig.get().config(temp.update()).parse(object, !offlineParsing);
    }

    private void initWall(Config config, JsonObject object) {
        if (Json.isEmpty(object, "wallpaper")) return;
        this.wall = Json.safeString(object, "wallpaper");
        Config temp = Config.find(wall, config.getName(), WALL).save();
        boolean sync = WallConfig.get().needSync(wall);
        if (sync) WallConfig.get().config(temp.update());
    }

    /** 倉口共用的 jar。曾經一載入就讓整個程式關掉的先不載（它的站點改在站點程序裡跑），不然每次開程式都閃退。 */
    private void loadSpider(String spider) throws Exception {
        if (com.fongmi.android.tv.api.source.SpiderGuard.isJarBlocked(spider)) return;
        BaseLoader.get().parseJar(spider, false);
        // 下載 jar 可能很久：這段期間又換了倉口就不要再動「目前使用的 jar」
        checkRound();
        BaseLoader.get().parseJar(spider, true);
    }

    private final Object commit = new Object();

    private void initSite(Config config, JsonObject object) throws Exception {
        String spider = Json.safeString(object, "spider");
        // ⚠ 2026-10-16 审计修复（P1）：离线解析（loadFromCache）时跳过 parseJar ——
        // JarLoader.parseJar 在 jar 未缓存/md5 变化时会**同步下载整个 spider jar**
        // （可达数十 MB、OkHttp 30s 超时），调用链顶端是 HomeActivity#initView 主线程 ⇒ ANR。
        // 内存态重建不需要 Spider 可用，后台 load() 刷新时（offlineParsing=false）会正常装载。
        if (!offlineParsing) {
            try {
                loadSpider(spider);
            } catch (Exception e) {
                // 之後打開站點時會再各自下載
                if (!usingLast || isCanceled(e) || isStale()) throw e;
                e.printStackTrace();
            }
        }
        List<Site> parsed = Json.safeListElement(object, "sites").stream().map(e -> Site.objectFrom(e, spider)).distinct().collect(Collectors.toCollection(ArrayList::new));
        Map<String, Site> items = Site.findAll().stream().collect(Collectors.toMap(Site::getKey, Function.identity()));
        parsed.forEach(site -> site.sync(items.get(site.getKey())));
        synchronized (commit) {
            checkRound();
            setSites(parsed);
            setHome(config, findHome(config), false);
        }
    }

    private void initParse(Config config, JsonObject object) {
        setParses(Json.safeListElement(object, "parses").stream().map(Parse::objectFrom).distinct().collect(Collectors.toCollection(ArrayList::new)));
        setParse(config, getParses().isEmpty() ? new Parse() : getParses().stream().filter(item -> item.getName().equals(config.getParse())).findFirst().orElse(getParses().get(0)), false);
    }

    /**
     * 装载配置时决定「当前首页源」。
     *
     * <p><b>2026-10-15 修复静默漂移</b>：原实现只按 {@code key} 匹配 ——
     * 而配置里没写 {@code key} 的源，{@link Site#getKey()} 返回<b>空串</b>，
     * {@code setHome(site)} 落到数据库里的也是空串，下次装载时
     * {@code filter(key.equals(""))} 会命中<b>第一个无 key 的源</b>，
     * 首页源就这样被静默换成了别的站（表现为「首页快速搜索对某些 index 源失效」：
     * 判据 {@code getHome().isIndex()} 看的是被换掉的那个源）。</p>
     *
     * <p>因此把匹配口径放宽为「先按 key 精确匹配，再按 name 兜底」；
     * 两轮都没有才退回第一个源（与原实现的兜底一致）。{@code saved} 为空串时不走 name 兜底，
     * 避免匹配到同样没有名字的源。</p>
     */
    private Site findHome(Config config) {
        List<Site> sites = getSites();
        if (sites.isEmpty()) return new Site();
        String saved = config.getHome() == null ? "" : config.getHome();
        for (Site item : sites) if (item.getKey().equals(saved)) return item;
        if (!saved.isEmpty()) for (Site item : sites) if (item.getName().equals(saved)) return item;
        return sites.get(0);
    }

    /** 全量站点（配置原样，含用户关掉的）。仅「选择能看的站」与管理类逻辑使用。 */
    public List<Site> getRawSites() {
        return sites == null ? Collections.emptyList() : sites;
    }

    /**
     * 可见站点 = 全量 − 用户关掉的。首页、分类、搜索、换源、锁定、历史、收藏全部经由这里取源，
     * 所以「一处过滤，全部入口生效」。
     */
    public List<Site> getSites() {
        return visibleSites == null ? Collections.emptyList() : visibleSites;
    }

    /** 用户在「选择能看的站」里改完选择后调用：重建可见列表，让新选择立刻生效。 */
    public void applyVisibility() {
        this.visibleSites = SiteVisibility.filter(this.sites);
    }

    private void setSites(List<Site> sites) {
        this.sites = sites;
        // 装载时顺手修剪：配置里已删掉的 key 从「已关掉」集合中移除，避免桶无限堆积。
        SiteVisibility.prune(sites);
        this.visibleSites = SiteVisibility.filter(sites);
        // key → Site 索引：getSite(key) 是全应用最高频的配置查询之一（详情页取源、播放页取源、
        // 搜索、弹幕、锁定校验、历史取名等十余处都调），原实现是线性 stream 扫描 ——
        // 站点数上百时每次都是 O(n) 的字符串比较。这里在配置装载时一次性建索引，查询降为 O(1)。
        // 重复 key 保留先出现的那个，与原 findFirst 语义一致。
        this.siteIndex = sites.stream().filter(item -> !item.getKey().isEmpty())
                .collect(Collectors.toMap(Site::getKey, Function.identity(), (first, ignored) -> first));
    }

    public List<Parse> getParses() {
        return parses == null ? Collections.emptyList() : parses;
    }

    private void setParses(List<Parse> parses) {
        if (!parses.isEmpty()) parses.add(0, Parse.god());
        this.parses = parses;
    }

    public List<Doh> getDoh() {
        List<Doh> items = Doh.get(App.get());
        if (doh == null) return items;
        items.removeAll(doh);
        items.addAll(doh);
        return items;
    }

    private void setDoh(List<Doh> doh) {
        this.doh = doh;
    }

    public List<Rule> getRules() {
        return rules == null ? Collections.emptyList() : rules;
    }

    private void setRules(List<Rule> rules) {
        this.rules = rules;
        RuleConfig.get().invalidate();
    }

    public List<Parse> getParses(int type) {
        return getParses().stream().filter(item -> item.getType() == type).toList();
    }

    public List<Parse> getParses(int type, String flag) {
        List<Parse> items = getParses(type);
        List<Parse> filter = items.stream().filter(item -> item.getExt().getFlag().contains(flag)).toList();
        return filter.isEmpty() ? items : filter;
    }

    public List<String> getFlags() {
        return flags == null ? Collections.emptyList() : flags;
    }

    private void setFlags(List<String> flags) {
        this.flags = flags;
    }

    public List<String> getAds() {
        return ads == null ? Collections.emptyList() : ads;
    }

    private void setAds(List<String> ads) {
        this.ads = ads;
        RuleConfig.get().invalidate();
    }

    public Parse getParse() {
        return parse == null ? new Parse() : parse;
    }

    public void setParse(Parse parse) {
        setParse(getConfig(), parse, true);
    }

    public Site getHome() {
        return home == null ? new Site() : home;
    }

    public void setHome(Site site) {
        setHome(getConfig(), site, true);
        com.fongmi.android.tv.api.source.HomePicker.markManual(getConfig().getId());
        RefreshEvent.home();
    }

    /** 自动挑选首页站（HomePicker）：存起来，但不算「使用者手动选的」，也不触发首页重载。 */
    public void setHomeAuto(Site site) {
        setHome(getConfig(), site, true);
    }

    public String getWall() {
        return TextUtils.isEmpty(wall) ? "" : wall;
    }

    public Parse getParse(String name) {
        return getParses().stream().filter(item -> item.getName().equals(name)).findFirst().orElse(new Parse());
    }

    public Site getSite(String key) {
        // 索引就绪时 O(1)；未就绪（配置尚未装载完成 / clear 之后）退回线性扫描，
        // 结果与原实现完全等价 —— 只是查得快，没有任何语义变化。
        Site indexed = siteIndex == null ? null : siteIndex.get(key);
        if (indexed != null) return indexed;
        return getSites().stream().filter(item -> item.getKey().equals(key)).findFirst().orElse(new Site());
    }

    private void setParse(Config config, Parse parse, boolean save) {
        this.parse = parse;
        this.parse.setSelected(true);
        config.setParse(parse.getName());
        getParses().forEach(item -> item.setSelected(parse));
        if (save) config.save();
    }

    private void setHome(Config config, Site site, boolean save) {
        home = site;
        home.setSelected(true);
        config.setHome(home.getKey());
        if (save) config.save();
        getRawSites().forEach(item -> item.setSelected(home));
    }

    private static class Loader {
        static volatile VodConfig INSTANCE = new VodConfig();
    }
}
