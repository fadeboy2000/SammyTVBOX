package com.fongmi.android.tv.api.remote;

import android.app.Service;
import android.content.Intent;
import android.os.Binder;
import android.os.IBinder;
import android.os.Parcel;
import android.os.RemoteException;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.fongmi.android.tv.api.loader.BaseLoader;
import com.fongmi.android.tv.bean.Site;
import com.github.catvod.bean.Header;
import com.github.catvod.bean.Proxy;
import com.github.catvod.crawler.Spider;
import com.github.catvod.net.OkHttp;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 在站點程序裡替主程式跑站點程式（見 {@link SpiderProcess}）。這個類別是「:spider」，{@link SiteService} 是「:site」。
 *
 * <p>沒有用 AIDL（專案沒開），直接用 Binder：主程式單向送出請求（帶回呼用的 Binder），
 * 這裡丟到自己的執行緒跑完再單向回傳；這樣 Binder 執行緒不會被慢站點佔住。</p>
 */
public class SpiderService extends Service {

    static final int SETUP = IBinder.FIRST_CALL_TRANSACTION;
    static final int SEARCH = IBinder.FIRST_CALL_TRANSACTION + 1;
    static final int CANCEL = IBinder.FIRST_CALL_TRANSACTION + 2;
    static final int SCREEN = IBinder.FIRST_CALL_TRANSACTION + 3;
    static final int REPLY = IBinder.FIRST_CALL_TRANSACTION + 10;
    static final String DESCRIPTOR = "com.fongmi.android.tv.spider";

    private static final String TAG = "SpiderService";

    private final Map<Integer, Future<?>> running = new ConcurrentHashMap<>();
    private final AtomicInteger threadId = new AtomicInteger();
    private final ExecutorService executor = Executors.newCachedThreadPool(r -> {
        Thread thread = new Thread(r, "spider-remote-" + threadId.incrementAndGet());
        thread.setPriority(Thread.NORM_PRIORITY - 1);
        return thread;
    });
    private File dir;

    @Override
    public void onCreate() {
        super.onCreate();
        dir = SpiderProcess.dir(this);
    }

    @Nullable
    @Override
    public IBinder onBind(Intent intent) {
        return new Server();
    }

    /** 站點結束自己（System.exit）或崩潰時，連同這個服務一起消失，主程式會再綁一次。 */
    private final class Server extends Binder {

        @Override
        protected boolean onTransact(int code, @NonNull Parcel data, @Nullable Parcel reply, int flags) throws RemoteException {
            if (code < FIRST_CALL_TRANSACTION || code > LAST_CALL_TRANSACTION) return super.onTransact(code, data, reply, flags);
            data.enforceInterface(DESCRIPTOR);
            switch (code) {
                case SETUP:
                    setup(SpiderProcess.readBig(data));
                    if (reply != null) reply.writeInt(android.os.Process.myPid());
                    return true;
                case SEARCH:
                    int id = data.readInt();
                    String key = data.readString();
                    String name = data.readString();
                    String api = data.readString();
                    String ext = SpiderProcess.readBig(data);
                    String jar = data.readString();
                    String op = data.readString();
                    String args = SpiderProcess.readBig(data);
                    IBinder callback = data.readStrongBinder();
                    Site site = Site.get(key, name);
                    site.setApi(api);
                    site.setExt(ext == null ? "" : ext);
                    site.setJar(jar);
                    running.put(id, executor.submit(() -> call(id, site, op, args, callback)));
                    return true;
                case SCREEN:
                    SpiderScreen.attach(data.readStrongBinder());
                    return true;
                case CANCEL:
                    Future<?> future = running.remove(data.readInt());
                    if (future != null) future.cancel(true);
                    return true;
                default:
                    return super.onTransact(code, data, reply, flags);
            }
        }
    }

    private void call(int id, Site site, String op, String args, IBinder callback) {
        boolean ok = false;
        String text;
        SpiderStream stream = null;
        try {
            JsonObject object = JsonParser.parseString(args).getAsJsonObject();
            if (SpiderRemote.OP_PROXY.equals(op)) {
                stream = SpiderStream.of(proxy(site, object));
                text = stream == null ? "" : stream.head();
            } else {
                text = run(site, op, object);
                if (text == null) text = "";
            }
            ok = true;
        } catch (Throwable e) {
            // 站點用反射呼叫的錯誤包了一層，拿裡面那個才看得懂
            Throwable cause = e instanceof java.lang.reflect.InvocationTargetException && e.getCause() != null ? e.getCause() : e;
            text = cause.getClass().getName() + ": " + cause.getMessage();
        } finally {
            running.remove(id);
        }
        // 只有模擬器測試時記（內容可能很長，平常不記）
        if (com.fongmi.android.tv.api.source.StressTest.isEnabled() && !SpiderRemote.OP_SEARCH.equals(op)) Log.i(TAG, op + " " + site.getKey() + " ok=" + ok + " in=" + args.substring(0, Math.min(400, args.length())) + " out=" + text.substring(0, Math.min(1200, text.length())));
        if (Thread.currentThread().isInterrupted()) {
            if (stream != null) stream.close();
            return;
        }
        Parcel data = Parcel.obtain();
        try {
            data.writeInterfaceToken(DESCRIPTOR);
            data.writeInt(id);
            data.writeInt(ok ? 1 : 0);
            SpiderProcess.writeBig(data, text, dir);
            data.writeInt(stream == null ? 0 : 1);
            if (stream != null) stream.handOver(data);
            callback.transact(REPLY, data, null, IBinder.FLAG_ONEWAY);
        } catch (Throwable e) {
            Log.w(TAG, "reply", e);
        } finally {
            data.recycle();
        }
        if (stream != null) stream.pump();
    }

    private static Object[] proxy(Site site, JsonObject args) throws Exception {
        Map<String, String> params = new java.util.HashMap<>();
        for (Map.Entry<String, JsonElement> e : args.entrySet()) params.put(e.getKey(), e.getValue().getAsString());
        if (!site.isEmpty()) return site.spider().proxy(params);
        return BaseLoader.get().proxy(params);
    }

    /** 站點程式的每一種呼叫都在這裡跑，主程式只收結果。 */
    private String run(Site site, String op, JsonObject args) throws Throwable {
        if (SpiderRemote.OP_JSON_EXT.equals(op)) {
            java.util.LinkedHashMap<String, String> jxs = new java.util.LinkedHashMap<>(strings(args.getAsJsonObject("jxs")));
            return String.valueOf(BaseLoader.get().jsonExt(text(args, "key"), jxs, text(args, "url")));
        }
        if (SpiderRemote.OP_JSON_MIX.equals(op)) {
            java.util.LinkedHashMap<String, java.util.HashMap<String, String>> jxs = new java.util.LinkedHashMap<>();
            for (Map.Entry<String, JsonElement> e : args.getAsJsonObject("jxs").entrySet()) jxs.put(e.getKey(), strings(e.getValue().getAsJsonObject()));
            return String.valueOf(BaseLoader.get().jsonExtMix(text(args, "flag"), text(args, "key"), text(args, "name"), jxs, text(args, "url")));
        }
        if (SpiderRemote.OP_TEST_DIALOG.equals(op)) return com.fongmi.android.tv.api.source.StressTest.isEnabled() ? SpiderScreen.testDialog() : "";
        if (SpiderRemote.OP_WEB.equals(op)) return web(args);
        // 影片代理不帶站點名稱時，找「最近在用的站點」
        if (marksRecent() && !SpiderRemote.OP_SNIFF.equals(op)) site.recent();
        Spider spider = site.spider();
        switch (op) {
            case SpiderRemote.OP_SEARCH: {
                String keyword = args.get("keyword").getAsString();
                boolean quick = args.get("quick").getAsBoolean();
                String page = args.get("page").getAsString();
                return "1".equals(page) ? spider.searchContent(keyword, quick) : spider.searchContent(keyword, quick, page);
            }
            case SpiderRemote.OP_HOME: {
                JsonObject out = new JsonObject();
                out.addProperty("home", spider.homeContent(true));
                out.addProperty("video", spider.homeVideoContent());
                return out.toString();
            }
            case SpiderRemote.OP_CATEGORY: {
                java.util.HashMap<String, String> extend = new java.util.HashMap<>();
                if (args.has("extend")) for (Map.Entry<String, JsonElement> e : args.getAsJsonObject("extend").entrySet()) extend.put(e.getKey(), e.getValue().getAsString());
                return spider.categoryContent(args.get("tid").getAsString(), args.get("page").getAsString(), args.get("filter").getAsBoolean(), extend);
            }
            case SpiderRemote.OP_DETAIL:
                return spider.detailContent(java.util.Collections.singletonList(args.get("id").getAsString()));
            case SpiderRemote.OP_PLAYER: {
                List<String> flags = new ArrayList<>();
                for (JsonElement element : args.getAsJsonArray("flags")) flags.add(element.getAsString());
                return spider.playerContent(text(args, "flag"), text(args, "id"), flags);
            }
            case SpiderRemote.OP_ACTION:
                return spider.action(text(args, "action"));
            case SpiderRemote.OP_LIVE:
                return spider.liveContent(text(args, "url"));
            case SpiderRemote.OP_SNIFF:
                return spider.manualVideoCheck() ? String.valueOf(spider.isVideoFormat(text(args, "url"))) : "";
            default:
                throw new IllegalArgumentException("unknown op " + op);
        }
    }

    /** 比網頁自己的時限（{@link com.fongmi.android.tv.Constant#TIMEOUT_PARSE_WEB}）長一點，只防它沒有回報。 */
    private static final long WEB_LIMIT = com.fongmi.android.tv.Constant.TIMEOUT_PARSE_WEB + 15_000;

    private static String web(JsonObject args) throws Exception {
        List<String> ads = new ArrayList<>();
        for (JsonElement element : args.getAsJsonArray("ads")) ads.add(element.getAsString());
        com.fongmi.android.tv.api.config.RuleConfig.get().set(ads, com.fongmi.android.tv.bean.Rule.arrayFrom(args.get("rules")));
        com.google.common.util.concurrent.SettableFuture<JsonObject> result = com.google.common.util.concurrent.SettableFuture.create();
        com.fongmi.android.tv.impl.ParseCallback callback = new com.fongmi.android.tv.impl.ParseCallback() {
            @Override
            public void onParseSuccess(Map<String, String> headers, String url, String from) {
                JsonObject out = new JsonObject();
                out.addProperty("url", url);
                out.add("headers", com.fongmi.android.tv.App.gson().toJsonTree(headers));
                result.set(out);
            }

            @Override
            public void onParseError() {
                result.set(new JsonObject());
            }
        };
        java.util.concurrent.atomic.AtomicReference<com.fongmi.android.tv.ui.custom.CustomWebView> view = new java.util.concurrent.atomic.AtomicReference<>();
        com.fongmi.android.tv.App.post(() -> {
            if (result.isDone()) return;
            try {
                view.set(com.fongmi.android.tv.ui.custom.CustomWebView.create(com.fongmi.android.tv.App.get()).userAgent(text(args, "ua")).onScreen(() -> {
                    JsonObject out = new JsonObject();
                    out.addProperty("screen", true);
                    result.set(out);
                }));
                view.get().start("", "", strings(args.getAsJsonObject("headers")), text(args, "url"), text(args, "click"), callback, args.get("detect").getAsBoolean());
            } catch (Throwable e) {
                result.setException(e);
            }
        });
        try {
            return result.get(WEB_LIMIT, java.util.concurrent.TimeUnit.MILLISECONDS).toString();
        } finally {
            // 逾時、被取消（使用者返回或換片）也一定要停掉網頁
            result.cancel(false);
            com.fongmi.android.tv.App.post(() -> {
                if (view.get() == null) return;
                view.get().stop(false);
                view.get().destroy();
            });
        }
    }

    boolean marksRecent() {
        return false;
    }

    private static String text(JsonObject args, String name) {
        return args.has(name) && !args.get(name).isJsonNull() ? args.get(name).getAsString() : "";
    }

    private static java.util.HashMap<String, String> strings(JsonObject object) {
        java.util.HashMap<String, String> map = new java.util.LinkedHashMap<>();
        for (Map.Entry<String, JsonElement> e : object.entrySet()) if (!e.getValue().isJsonNull()) map.put(e.getKey(), e.getValue().getAsString());
        return map;
    }

    private static int depotGen = -1;

    /** 先把倉口的 jar 載好。失敗（下載不到）沒關係：打開站點時會再載一次。 */
    private static void preload(String jar, boolean depot) {
        if (jar.isEmpty()) return;
        com.fongmi.android.tv.utils.Task.execute(() -> {
            try {
                BaseLoader.get().preload(jar, depot);
            } catch (Throwable e) {
                Log.w(TAG, "preload", e);
            }
        });
    }

    /** 主程式倉口裡的 headers / proxy / hosts 規則：站點的連線要和在主程式裡跑時一樣。 */
    private static synchronized void setup(String json) {
        try {
            JsonObject object = JsonParser.parseString(json).getAsJsonObject();
            // 站點用這個埠組出影片代理網址；請求先到主程式的伺服器，再轉回這裡
            com.github.catvod.Proxy.set(object.get("port").getAsInt());
            SpiderProcess.setTesting(object.get("testing").getAsBoolean());
            SpiderProcess.setDoh(text(object, "doh"));
            com.fongmi.android.tv.api.source.CloudAccount.restore(object.getAsJsonObject("accounts"));
            com.github.catvod.utils.Prefers.put(com.fongmi.android.tv.utils.CloudLoginWatcher.KEY_AUTO_CLOSE, object.get("autoClose").getAsBoolean());
            int gen = object.get("gen").getAsInt();
            // 換了倉口：舊倉口的站點清掉（以前搜尋用的程序沒清，不同倉口的同名站點會拿到舊的）
            if (depotGen != -1 && depotGen != gen) BaseLoader.get().clear();
            depotGen = gen;
            OkHttp.responseInterceptor().clear();
            OkHttp.selector().clear();
            OkHttp.dns().clear();
            if (object.has("headers")) OkHttp.responseInterceptor().addAll(Header.arrayFrom(object.get("headers")));
            if (object.has("proxy")) OkHttp.selector().addAll(Proxy.arrayFrom(object.get("proxy")));
            if (object.has("hosts")) {
                List<String> hosts = new ArrayList<>();
                for (JsonElement element : object.getAsJsonArray("hosts")) hosts.add(element.getAsString());
                OkHttp.dns().addAll(hosts);
            }
            if (object.has("jars")) for (JsonElement element : object.getAsJsonArray("jars")) preload(element.getAsString(), false);
            preload(text(object, "jar"), true);
        } catch (Throwable e) {
            Log.w(TAG, "setup", e);
        }
    }
}
