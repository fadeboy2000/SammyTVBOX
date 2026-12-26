package com.fongmi.android.tv.api.remote;

import android.app.ActivityManager;
import android.app.ApplicationExitInfo;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.os.Binder;
import android.os.Build;
import android.os.IBinder;
import android.os.Parcel;
import android.os.SystemClock;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.api.source.SpiderGuard;
import com.fongmi.android.tv.bean.Site;
import com.fongmi.android.tv.utils.problem.ErrorCode;
import com.fongmi.android.tv.utils.problem.ProblemLog;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import java.io.File;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 主程式這一端：站點程式一律交給另外的程序跑，主程式自己不載入、不執行任何站點程式（2026-12-25）。
 *
 * <p>站點程序有三個，互不影響：</p>
 * <ul>
 *   <li>{@link #get()}「:spider」：一口氣跑上百個站點的搜尋與背景檢測。</li>
 *   <li>{@link #site()}「:site」：使用者正在看的站點（首頁、分類、詳情、取得播放網址、影片代理、直播）。
 *       搜尋時別的站點出事，不會連累正在看的影片。</li>
 *   <li>「:retry」：搜尋程序被弄掛時，當時在跑的站點到這裡一個一個重搜。沒事的照樣拿得到結果，
 *       單獨跑也會掛的才是兇手，才會被暫停；用完就關。</li>
 * </ul>
 *
 * <p>原因：盒子上傳的記錄裡，搜尋或看影片時整個 App 被關掉 15 次，14 次是訊號 11（站點程式在原生層出錯）。
 * 這種錯誤 Java 攔不到，只要站點程式和 App 在同一個程序就一定會一起被關掉；叫不起站點程序時寧可這次失敗，
 * 也不退回主程式跑。</p>
 *
 * <p>站點程序被站點弄掛時（訊號 11 之類）：當時還在等結果的站點都算這次失敗、各記一次
 * （{@link SpiderGuard}，累積兩次暫停 7 天；只有它一個在跑就直接暫停），主程式完全不受影響，
 * 下一次搜尋會自動重開站點程序。閒置 3 分鐘或待機時把站點程序整個關掉，記憶體還給系統。</p>
 */
public final class SpiderRemote {

    private static final String TAG = "SpiderRemote";
    private static final long CONNECT_WAIT = 20_000;
    private static final long CALL_LIMIT = 150_000;
    private static final long IDLE = 3 * 60_000;
    private static final long RETRY_IDLE = 30_000;
    static final String OP_SEARCH = "search";
    static final String OP_HOME = "home";
    static final String OP_CATEGORY = "category";
    static final String OP_DETAIL = "detail";
    static final String OP_PLAYER = "player";
    static final String OP_ACTION = "action";
    static final String OP_LIVE = "live";
    static final String OP_SNIFF = "sniff";
    static final String OP_PROXY = "proxy";
    static final String OP_JSON_EXT = "jsonExt";
    static final String OP_JSON_MIX = "jsonMix";
    static final String OP_TEST_DIALOG = "testDialog";
    static final String OP_WEB = "web";

    private static final SpiderRemote SEARCH = new SpiderRemote(SpiderService.class);
    private static final SpiderRemote RETRY = new SpiderRemote(RetryService.class);
    private static final SpiderRemote WEB = new SpiderRemote(WebService.class);
    /** 換線路、連看幾集時常會連著用：留 90 秒，不必每次重開。 */
    private static final long WEB_IDLE = 90_000;
    private static final long RETRY_WAIT = 20_000;
    private static final java.util.concurrent.Semaphore ALONE = new java.util.concurrent.Semaphore(1, true);
    private static final SpiderRemote SITE = new SpiderRemote(SiteService.class);
    /** 背景檢測／挑首頁站點時設定：這條執行緒上的首頁、分類、詳情也交給站點程序。 */
    private static final ThreadLocal<Boolean> BACKGROUND = new ThreadLocal<>();

    private final Object lock = new Object();
    private final Map<Integer, Call> pending = new ConcurrentHashMap<>();
    private final AtomicInteger ids = new AtomicInteger();
    private final Callback callback = new Callback();
    private final Runnable idleCheck = this::idleCheck;

    private ServiceConnection connection;
    private IBinder service;
    private int pid;
    private String setupKey = "";
    private long connectedAt;
    /** 連續幾次一啟動就掛掉（10 秒內），和那時的倉口世代。 */
    private int quickDeaths;
    private int quickGen;
    private boolean expectDeath;
    private volatile long lastUse;

    private final Class<? extends SpiderService> type;
    /** 最後一個請求的站點：沒有請求在跑時程序才掛掉（播放中的代理出錯），記錄裡看得出是誰。 */
    private volatile String lastSite = "";

    private static volatile JsonObject net = new JsonObject();
    private static final AtomicInteger netGen = new AtomicInteger();
    /** 倉口世代：換倉口（或站點帳號換了）就加一，站點程序看到不同就把舊站點清掉。 */
    private static final AtomicInteger depotGen = new AtomicInteger();
    /** 倉口共用的 jar，和直播等另外要先載入的 jar：由「:site」載入，影片代理不帶站點名稱時才找得到。 */
    private static volatile String depotJar = "";
    private static final Set<String> extraJars = java.util.Collections.synchronizedSet(new LinkedHashSet<>());

    private SpiderRemote(Class<? extends SpiderService> type) {
        this.type = type;
    }

    /** 搜尋與背景檢測用的站點程序。 */
    public static SpiderRemote get() {
        return SEARCH;
    }

    /** 使用者正在看的站點用的站點程序。 */
    public static SpiderRemote site() {
        return SITE;
    }

    /** 首頁／分類／詳情該交給誰：背景檢測用搜尋那個程序，其餘用「正在看的站點」那個。 */
    public static SpiderRemote current() {
        return Boolean.TRUE.equals(BACKGROUND.get()) ? SEARCH : SITE;
    }

    private boolean isSite() {
        return this == SITE;
    }

    /** 換倉口、站點帳號換了：兩個站點程序下一次收到請求前先清掉舊站點。 */
    public static void clearSites() {
        depotJar = "";
        extraJars.clear();
        depotGen.incrementAndGet();
    }

    /** 站點帳號換了：站點重新建立，倉口的 jar 照舊。 */
    public static void renewSites() {
        depotGen.incrementAndGet();
    }

    /** 倉口載入時呼叫：請「:site」先把倉口的 jar 載好，不等它。 */
    public static void preload(String jar, boolean depot) {
        if (jar == null || jar.isEmpty()) return;
        if (depot) depotJar = jar;
        else extraJars.add(jar);
        SITE.warm();
    }

    /** 在背景把站點程序叫起來並同步設定（已經開著就只補同步）。 */
    public void warm() {
        com.fongmi.android.tv.utils.Task.execute(() -> {
            try {
                connect();
            } catch (Throwable ignored) {
            }
        });
    }

    /** 包住一段背景檢測：期間這條執行緒上的站點首頁／分類／詳情都在搜尋用的站點程序裡跑。 */
    public static <T> T inBackground(java.util.concurrent.Callable<T> task) throws Exception {
        Boolean old = BACKGROUND.get();
        BACKGROUND.set(true);
        try {
            return task.call();
        } finally {
            BACKGROUND.set(old);
        }
    }

    /** 倉口載入時記下連線規則（headers / proxy / hosts），站點程序下一次搜尋前會同步過去。 */
    public static void setNet(JsonArray headers, JsonArray proxy, List<String> hosts) {
        JsonObject object = new JsonObject();
        object.add("headers", headers == null ? new JsonArray() : headers);
        object.add("proxy", proxy == null ? new JsonArray() : proxy);
        JsonArray array = new JsonArray();
        if (hosts != null) for (String host : hosts) array.add(host);
        object.add("hosts", array);
        net = object;
        netGen.incrementAndGet();
    }

    /** 站點程序被弄掛時丟出的錯誤（這次搜尋這個站點算失敗）。 */
    public static final class DiedException extends Exception {
        DiedException() {
            super("spider process died");
        }
    }

    /** 在站點程序裡執行 searchContent，回傳站點給的原始文字。 */
    @NonNull
    public String search(@NonNull Site site, @NonNull String keyword, boolean quick, @NonNull String page) throws Exception {
        JsonObject args = new JsonObject();
        args.addProperty("keyword", keyword);
        args.addProperty("quick", quick);
        args.addProperty("page", page);
        try {
            return call(site, OP_SEARCH, args).text;
        } catch (DiedException e) {
            if (this == RETRY || !ALONE.tryAcquire(RETRY_WAIT, TimeUnit.MILLISECONDS)) throw e;
            try {
                return RETRY.search(site, keyword, quick, page);
            } finally {
                ALONE.release();
            }
        }
    }

    /** 首頁：回傳 {home, video}（兩段站點原始文字）。 */
    @NonNull
    public JsonObject home(@NonNull Site site) throws Exception {
        return com.google.gson.JsonParser.parseString(retry(site, OP_HOME, new JsonObject()).text).getAsJsonObject();
    }

    @NonNull
    public String category(@NonNull Site site, String tid, String page, boolean filter, Map<String, String> extend) throws Exception {
        JsonObject args = new JsonObject();
        args.addProperty("tid", tid);
        args.addProperty("page", page);
        args.addProperty("filter", filter);
        JsonObject ext = new JsonObject();
        if (extend != null) for (Map.Entry<String, String> e : extend.entrySet()) ext.addProperty(e.getKey(), e.getValue());
        args.add("extend", ext);
        return retry(site, OP_CATEGORY, args).text;
    }

    @NonNull
    public String detail(@NonNull Site site, String id) throws Exception {
        JsonObject args = new JsonObject();
        args.addProperty("id", id);
        return retry(site, OP_DETAIL, args).text;
    }

    @NonNull
    public String player(@NonNull Site site, String flag, String id, List<String> flags) throws Exception {
        JsonObject args = new JsonObject();
        args.addProperty("flag", flag);
        args.addProperty("id", id);
        JsonArray array = new JsonArray();
        if (flags != null) for (String item : flags) array.add(item);
        args.add("flags", array);
        return retry(site, OP_PLAYER, args).text;
    }

    @NonNull
    public String action(@NonNull Site site, String action) throws Exception {
        JsonObject args = new JsonObject();
        args.addProperty("action", action);
        return call(site, OP_ACTION, args).text;
    }

    @NonNull
    public String live(@NonNull com.fongmi.android.tv.bean.Live live) throws Exception {
        JsonObject args = new JsonObject();
        args.addProperty("url", live.getUrl());
        return retry(of(live), OP_LIVE, args).text;
    }

    /** 站點自己判斷網頁裡的網址是不是影片。@return null = 這個站點不自己判斷 */
    @Nullable
    public Boolean sniff(@NonNull Site site, String url) throws Exception {
        JsonObject args = new JsonObject();
        args.addProperty("url", url);
        String text = call(site, OP_SNIFF, args).text;
        return text.isEmpty() ? null : Boolean.valueOf(text);
    }

    /**
     * 在「:web」程序裡開網頁、等它自己載入影片網址。會一直等到有結果，中斷執行緒就會停掉那個網頁。
     *
     * @return {url, headers}；{screen: true} = 網頁要人操作（驗證碼），得在主程式開視窗；空物件 = 找不到
     */
    @NonNull
    public static JsonObject web(Map<String, String> headers, String url, String click, boolean detect) throws Exception {
        JsonObject args = new JsonObject();
        args.addProperty("url", url);
        args.addProperty("click", click);
        args.addProperty("detect", detect);
        args.addProperty("ua", com.fongmi.android.tv.setting.Setting.getUa());
        args.add("headers", App.gson().toJsonTree(headers));
        args.add("ads", App.gson().toJsonTree(com.fongmi.android.tv.api.config.RuleConfig.get().getAds()));
        args.add("rules", App.gson().toJsonTree(com.fongmi.android.tv.api.config.RuleConfig.get().getRules()));
        return com.google.gson.JsonParser.parseString(WEB.call(new Site(), OP_WEB, args).text).getAsJsonObject();
    }

    /** 記憶體不足時：沒在用就先關掉網頁程序。 */
    public static void trimWeb() {
        WEB.shutdown();
    }

    @NonNull
    public org.json.JSONObject jsonExt(String key, Map<String, String> jxs, String url) throws Exception {
        JsonObject args = new JsonObject();
        args.addProperty("key", key);
        args.add("jxs", App.gson().toJsonTree(jxs));
        args.addProperty("url", url);
        return new org.json.JSONObject(retry(new Site(), OP_JSON_EXT, args).text);
    }

    @NonNull
    public org.json.JSONObject jsonExtMix(String flag, String key, String name, Map<String, ? extends Map<String, String>> jxs, String url) throws Exception {
        JsonObject args = new JsonObject();
        args.addProperty("flag", flag);
        args.addProperty("key", key);
        args.addProperty("name", name);
        args.add("jxs", App.gson().toJsonTree(jxs));
        args.addProperty("url", url);
        return new org.json.JSONObject(retry(new Site(), OP_JSON_MIX, args).text);
    }

    /** 站點代理的回應：內容從管線讀，站點程序中途掛掉時讀取會丟出錯誤（不會被當成影片正常播完）。 */
    public static final class Stream {
        public final int code;
        public final String description;
        public final String mime;
        /** 知道長度時才有，-1 = 不知道。 */
        public final long length;
        public final Map<String, String> headers = new java.util.LinkedHashMap<>();
        public final java.io.InputStream body;

        private Stream(JsonObject head, android.os.ParcelFileDescriptor fd) {
            code = head.get("code").getAsInt();
            description = head.has("description") ? head.get("description").getAsString() : null;
            mime = head.has("mime") ? head.get("mime").getAsString() : null;
            length = head.has("length") ? head.get("length").getAsLong() : -1;
            for (Map.Entry<String, com.google.gson.JsonElement> e : head.getAsJsonObject("headers").entrySet()) headers.put(e.getKey(), e.getValue().getAsString());
            body = fd == null ? new java.io.ByteArrayInputStream(new byte[0]) : new android.os.ParcelFileDescriptor.AutoCloseInputStream(fd);
        }
    }

    /** 本機代理（/proxy?do=…）：轉給站點程序裡的站點處理。@return null = 沒有站點認得這個請求 */
    @Nullable
    public Stream proxy(@NonNull Site site, @NonNull Map<String, String> params) throws Exception {
        JsonObject args = new JsonObject();
        for (Map.Entry<String, String> e : params.entrySet()) if (e.getValue() != null) args.addProperty(e.getKey(), e.getValue());
        Call call = retry(site, OP_PROXY, args);
        return call.text.isEmpty() ? null : new Stream(com.google.gson.JsonParser.parseString(call.text).getAsJsonObject(), call.takeFd());
    }

    /** 模擬器測試用：照站點的做法在「:site」開一個視窗。@return 用到的畫面類別 */
    public String testDialog() throws Exception {
        return call(new Site(), OP_TEST_DIALOG, new JsonObject()).text;
    }

    /** 直播來源的站點程式：用同一種格式傳過去。 */
    @NonNull
    public static Site of(@NonNull com.fongmi.android.tv.bean.Live live) {
        Site site = Site.get(live.getName(), live.getName());
        site.setApi(live.getApi());
        site.setExt(live.getExt());
        site.setJar(live.getJar());
        return site;
    }

    /** 站點程序剛好在這時掛掉（常是別的站點害的）：重開後再試一次。 */
    @NonNull
    private Call retry(@NonNull Site site, @NonNull String op, @NonNull JsonObject args) throws Exception {
        try {
            return call(site, op, args);
        } catch (DiedException e) {
            if (!isSite()) throw e;
            return call(site, op, args);
        }
    }

    @NonNull
    private Call call(@NonNull Site site, @NonNull String op, @NonNull JsonObject args) throws Exception {
        if (SpiderProcess.isSpider()) throw new IllegalStateException("already in spider process");
        lastUse = SystemClock.elapsedRealtime();
        IBinder binder = connect();
        // 叫不起來：這次算失敗，絕不退回主程式跑
        if (binder == null) throw new DiedException();
        Call call = new Call(SpiderGuard.idOf(site));
        if (!call.site.isEmpty()) lastSite = call.site;
        int id = ids.incrementAndGet();
        pending.put(id, call);
        Parcel data = Parcel.obtain();
        try {
            data.writeInterfaceToken(SpiderService.DESCRIPTOR);
            data.writeInt(id);
            data.writeString(site.getKey());
            data.writeString(site.getName());
            data.writeString(site.getApi());
            SpiderProcess.writeBig(data, com.fongmi.android.tv.api.source.CloudAccount.applyCookie(site.getApi(), site.getExt()), SpiderProcess.dir(App.get()));
            data.writeString(site.getJar());
            data.writeString(op);
            SpiderProcess.writeBig(data, args.toString(), SpiderProcess.dir(App.get()));
            data.writeStrongBinder(callback);
            binder.transact(SpiderService.SEARCH, data, null, IBinder.FLAG_ONEWAY);
        } catch (android.os.DeadObjectException e) {
            pending.remove(id);
            throw new DiedException();
        } finally {
            data.recycle();
        }
        try {
            if (!call.latch.await(CALL_LIMIT, TimeUnit.MILLISECONDS)) {
                call.abandon();
                cancel(binder, id);
                throw new java.util.concurrent.TimeoutException("spider search timeout");
            }
        } catch (InterruptedException e) {
            // 搜尋被取消（離開頁面、逾時）：也請站點程序停掉這個站點
            call.abandon();
            cancel(binder, id);
            throw e;
        } finally {
            pending.remove(id);
            lastUse = SystemClock.elapsedRealtime();
        }
        if (call.died) throw new DiedException();
        if (!call.ok) throw new Exception(call.text);
        return call;
    }

    private void cancel(IBinder binder, int id) {
        Parcel data = Parcel.obtain();
        try {
            data.writeInterfaceToken(SpiderService.DESCRIPTOR);
            data.writeInt(id);
            binder.transact(SpiderService.CANCEL, data, null, IBinder.FLAG_ONEWAY);
        } catch (Throwable ignored) {
        } finally {
            data.recycle();
        }
    }

    @Nullable
    private IBinder connect() throws InterruptedException {
        IBinder binder;
        synchronized (lock) {
            if (service == null || !service.isBinderAlive()) {
                service = null;
                long end = SystemClock.elapsedRealtime() + CONNECT_WAIT;
                while (service == null) {
                    // 等的時候又掛掉（綁定被解除）：要重新綁，不然會白等到逾時
                    if (connection == null && !bind()) return null;
                    long left = end - SystemClock.elapsedRealtime();
                    if (left <= 0) break;
                    lock.wait(left);
                }
                if (service == null) {
                    unbindLocked();
                    Log.w(TAG, type.getSimpleName() + " not connected");
                    return null;
                }
            }
            binder = service;
        }
        setupIfNeeded(binder);
        return binder;
    }

    private boolean bind() {
        Context context = App.get();
        ServiceConnection conn = new ServiceConnection() {
            @Override
            public void onServiceConnected(ComponentName name, IBinder binder) {
                synchronized (lock) {
                    if (connection != this) return;
                    try {
                        binder.linkToDeath(() -> onDied(binder), 0);
                    } catch (Throwable e) {
                        return;
                    }
                    service = binder;
                    setupKey = "";
                    connectedAt = SystemClock.elapsedRealtime();
                    lock.notifyAll();
                }
            }

            @Override
            public void onServiceDisconnected(ComponentName name) {
                synchronized (lock) {
                    if (connection == this) service = null;
                }
            }
        };
        try {
            boolean ok = context.bindService(new Intent(context, type), conn, isSite() ? Context.BIND_AUTO_CREATE | Context.BIND_IMPORTANT : Context.BIND_AUTO_CREATE);
            if (!ok) {
                context.unbindService(conn);
                return false;
            }
            connection = conn;
            SpiderProcess.clean(SpiderProcess.dir(context), 10 * 60_000);
            // 正在看的站點可能自己開了影片代理（播放時不會再發請求過來），所以那個程序不因閒置關掉
            if (!isSite()) App.post(idleCheck, idle());
            return true;
        } catch (Throwable e) {
            Log.w(TAG, "bind", e);
            return false;
        }
    }

    /** 站點程序要先知道的東西變了（連線規則、換倉口、本機伺服器的埠……）就先同步過去，再送請求。 */
    private void setupIfNeeded(IBinder binder) {
        // 站點的 jar 只在載入那一刻讀一次本機埠：伺服器還沒開就載入，之後組出的影片網址會是 127.0.0.1:-1，整個站點都放不出來
        if (com.github.catvod.Proxy.getPort() <= 0) com.fongmi.android.tv.server.Server.get().start();
        int port = com.github.catvod.Proxy.getPort();
        String doh = com.fongmi.android.tv.setting.Setting.getDoh();
        boolean testing = com.fongmi.android.tv.api.source.SelfTest.isActive();
        List<String> extra;
        synchronized (extraJars) {
            extra = new ArrayList<>(extraJars);
        }
        int gen = depotGen.get();
        // 倉口的 jar 一載入就讓程序掛掉：不再先載，其他自帶 jar 的站點才打得開
        boolean skipJar;
        synchronized (lock) {
            skipJar = quickDeaths >= 2 && quickGen == gen;
        }
        String jar = skipJar ? "" : depotJar;
        if (skipJar) extra.clear();
        JsonObject accounts = com.fongmi.android.tv.api.source.CloudAccount.export();
        boolean autoClose = com.fongmi.android.tv.utils.CloudLoginWatcher.isAutoClose();
        String key = accounts + "|" + autoClose + "|" + netGen.get() + "|" + gen + "|" + port + "|" + testing + "|" + doh + "|" + (isSite() ? jar + "|" + extra : "");
        synchronized (lock) {
            if (setupKey.equals(key) && binder == service) return;
        }
        JsonObject object = net.deepCopy();
        object.addProperty("gen", gen);
        object.addProperty("port", port);
        object.addProperty("testing", testing);
        object.addProperty("doh", doh);
        object.addProperty("autoClose", autoClose);
        object.add("accounts", accounts);
        if (isSite()) {
            object.addProperty("jar", jar);
            JsonArray array = new JsonArray();
            for (String item : extra) array.add(item);
            object.add("jars", array);
        }
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(SpiderService.DESCRIPTOR);
            SpiderProcess.writeBig(data, object.toString(), SpiderProcess.dir(App.get()));
            binder.transact(SpiderService.SETUP, data, reply, 0);
            int remotePid = reply.readInt();
            synchronized (lock) {
                if (binder == service) {
                    setupKey = key;
                    pid = remotePid;
                }
            }
            if (isSite()) App.post(() -> showOn(App.activity()));
        } catch (Throwable e) {
            Log.w(TAG, "setup", e);
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    /**
     * 站點程式會跳出自己的視窗（雲盤登入、設定）。視窗要掛在畫面上才看得到，所以把目前畫面的識別碼交給「:site」，
     * 站點在那個程序裡開的視窗就會疊在這個畫面上（見 {@link SpiderScreen}）。在主執行緒呼叫。
     */
    public void showOn(@Nullable android.app.Activity activity) {
        if (activity == null || activity.isFinishing()) return;
        IBinder token = activity.getWindow().getAttributes().token;
        IBinder binder;
        synchronized (lock) {
            binder = service;
        }
        if (token == null || binder == null) return;
        Parcel data = Parcel.obtain();
        try {
            data.writeInterfaceToken(SpiderService.DESCRIPTOR);
            data.writeStrongBinder(token);
            binder.transact(SpiderService.SCREEN, data, null, IBinder.FLAG_ONEWAY);
        } catch (Throwable ignored) {
        } finally {
            data.recycle();
        }
    }

    /** 站點程序死了：還在等的站點全部算失敗，記下兇手嫌疑。 */
    private void onDied(IBinder binder) {
        boolean expected;
        int deadPid;
        boolean again;
        synchronized (lock) {
            expected = expectDeath;
            expectDeath = false;
            deadPid = pid;
            boolean quick = !expected && SystemClock.elapsedRealtime() - connectedAt < 10_000;
            quickDeaths = !quick ? 0 : quickGen == depotGen.get() ? quickDeaths + 1 : 1;
            quickGen = depotGen.get();
            again = !expected && quickDeaths < 3;
            if (service == binder) {
                service = null;
                // 解除舊的綁定、下次重新綁：系統對「崩潰過的服務」會延後重開（越來越久），重新綁定會馬上開
                ServiceConnection conn = connection;
                connection = null;
                pid = 0;
                App.removeCallbacks(idleCheck);
                if (conn != null) {
                    try {
                        App.get().unbindService(conn);
                    } catch (Throwable ignored) {
                    }
                }
            }
            lock.notifyAll();
        }
        Set<String> suspects = new LinkedHashSet<>();
        List<Call> calls = new ArrayList<>(pending.values());
        for (Call call : calls) {
            if (!call.site.isEmpty()) suspects.add(call.site);
            call.died = true;
            call.latch.countDown();
        }
        if (expected) return;
        if (suspects.isEmpty() && !lastSite.isEmpty()) suspects.add(lastSite);
        // 正在看的那個程序馬上重開：畫面還在，下一個請求不用等它啟動（一直一啟動就掛的不再自動重開）
        if (isSite() && again) warm();
        // 稍等一下再查系統的結束原因（紀錄寫入有一點延遲）：記憶體不足被收掉的不算站點的錯
        new Thread(() -> {
            SystemClock.sleep(1500);
            String reason = exitReason(deadPid);
            boolean memory = "memory".equals(reason);
            Log.w(TAG, "spider process died reason=" + reason + " suspects=" + suspects);
            ProblemLog.report(ErrorCode.SPIDER_PROCESS_DIED, null, "reason", reason, "sites", suspects.toString(), "process", type.getSimpleName());
            // 一群一起搜時不知道是誰，不記點（以前每個都記，無辜的站點會跟著停用 7 天）；單獨重搜還是掛掉的才記。
            // 正在看的站點也不記：出事只是這一頁載入失敗，停用它反而讓使用者看不了
            if (!memory && this == RETRY) SpiderGuard.strikeSuspects(suspects);
        }, "spider-died").start();
    }

    private static String exitReason(int pid) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R || pid <= 0) return "unknown";
        try {
            ActivityManager am = (ActivityManager) App.get().getSystemService(Context.ACTIVITY_SERVICE);
            List<ApplicationExitInfo> list = am.getHistoricalProcessExitReasons(App.get().getPackageName(), pid, 1);
            if (list == null || list.isEmpty()) return "unknown";
            ApplicationExitInfo info = list.get(0);
            switch (info.getReason()) {
                case ApplicationExitInfo.REASON_LOW_MEMORY:
                    return "memory";
                case ApplicationExitInfo.REASON_CRASH_NATIVE:
                    return "native";
                case ApplicationExitInfo.REASON_CRASH:
                    return "crash";
                case ApplicationExitInfo.REASON_EXIT_SELF:
                    return "exit(" + info.getStatus() + ")";
                case ApplicationExitInfo.REASON_SIGNALED:
                    return "signal(" + info.getStatus() + ")";
                default:
                    return "reason" + info.getReason();
            }
        } catch (Throwable e) {
            return "unknown";
        }
    }

    private long idle() {
        return this == RETRY ? RETRY_IDLE : this == WEB ? WEB_IDLE : IDLE;
    }

    private void idleCheck() {
        if (!pending.isEmpty() || SystemClock.elapsedRealtime() - lastUse < idle()) {
            synchronized (lock) {
                if (connection != null) App.post(idleCheck, idle());
            }
            return;
        }
        shutdown();
    }

    /** 關掉站點程序（閒置、待機時）：裡面建起來的站點全部一起釋放。 */
    public void shutdown() {
        if (!pending.isEmpty()) return;
        synchronized (lock) {
            unbindLocked();
        }
    }

    private void unbindLocked() {
        App.removeCallbacks(idleCheck);
        ServiceConnection conn = connection;
        int remotePid = pid;
        connection = null;
        service = null;
        pid = 0;
        if (conn == null) return;
        try {
            App.get().unbindService(conn);
        } catch (Throwable ignored) {
        }
        // 只解除綁定的話系統會把程序留著當快取（站點占的記憶體不會還）；同一個 App 的程序可以直接關
        if (remotePid > 0 && remotePid != android.os.Process.myPid()) {
            expectDeath = true;
            android.os.Process.killProcess(remotePid);
        }
    }

    private static final class Call {

        final String site;
        final CountDownLatch latch = new CountDownLatch(1);
        volatile boolean ok;
        volatile boolean died;
        volatile String text = "";
        private android.os.ParcelFileDescriptor fd;
        private boolean abandoned;

        Call(String site) {
            this.site = site;
        }

        /** 等的人已經走了（逾時、取消）：晚到的管線直接關掉，不然檔案代號會一直漏。 */
        synchronized void abandon() {
            abandoned = true;
            close(takeFd());
        }

        synchronized void putFd(android.os.ParcelFileDescriptor value) {
            if (abandoned) close(value);
            else fd = value;
        }

        synchronized android.os.ParcelFileDescriptor takeFd() {
            android.os.ParcelFileDescriptor value = fd;
            fd = null;
            return value;
        }

        static void close(android.os.ParcelFileDescriptor value) {
            if (value == null) return;
            try {
                value.close();
            } catch (Throwable ignored) {
            }
        }
    }

    private final class Callback extends Binder {

        @Override
        protected boolean onTransact(int code, @NonNull Parcel data, @Nullable Parcel reply, int flags) {
            if (code != SpiderService.REPLY) return false;
            try {
                data.enforceInterface(SpiderService.DESCRIPTOR);
                int id = data.readInt();
                boolean ok = data.readInt() == 1;
                String text = SpiderProcess.readBig(data);
                android.os.ParcelFileDescriptor fd = data.readInt() == 1 ? android.os.ParcelFileDescriptor.CREATOR.createFromParcel(data) : null;
                Call call = pending.get(id);
                if (call == null) {
                    Call.close(fd);
                    return true;
                }
                if (fd != null) call.putFd(fd);
                call.ok = ok;
                call.text = text;
                call.latch.countDown();
            } catch (Throwable e) {
                Log.w(TAG, "reply", e);
            }
            return true;
        }
    }
}
