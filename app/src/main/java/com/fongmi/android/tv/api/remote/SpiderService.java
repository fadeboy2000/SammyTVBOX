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
 * 在「:spider」程序裡替主程式跑站點搜尋（見 {@link SpiderProcess}）。
 *
 * <p>沒有用 AIDL（專案沒開），直接用 Binder：主程式單向送出請求（帶回呼用的 Binder），
 * 這裡丟到自己的執行緒跑完再單向回傳；這樣 Binder 執行緒不會被慢站點佔住。</p>
 */
public class SpiderService extends Service {

    static final int SETUP = IBinder.FIRST_CALL_TRANSACTION;
    static final int SEARCH = IBinder.FIRST_CALL_TRANSACTION + 1;
    static final int CANCEL = IBinder.FIRST_CALL_TRANSACTION + 2;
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
        try {
            text = run(site.spider(), op, JsonParser.parseString(args).getAsJsonObject());
            ok = true;
        } catch (Throwable e) {
            text = e.getClass().getName() + ": " + e.getMessage();
        } finally {
            running.remove(id);
        }
        if (Thread.currentThread().isInterrupted()) return;
        Parcel data = Parcel.obtain();
        try {
            data.writeInterfaceToken(DESCRIPTOR);
            data.writeInt(id);
            data.writeInt(ok ? 1 : 0);
            SpiderProcess.writeBig(data, text, dir);
            callback.transact(REPLY, data, null, IBinder.FLAG_ONEWAY);
        } catch (Throwable e) {
            Log.w(TAG, "reply", e);
        } finally {
            data.recycle();
        }
    }

    /** 站點程序能做的事：搜尋、背景檢測用的首頁／分類／詳情。播放（playerContent）一律留在主程式。 */
    private static String run(Spider spider, String op, JsonObject args) throws Exception {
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
            default:
                throw new IllegalArgumentException("unknown op " + op);
        }
    }

    /** 主程式倉口裡的 headers / proxy / hosts 規則：站點的連線要和在主程式裡跑時一樣。 */
    private static void setup(String json) {
        try {
            JsonObject object = JsonParser.parseString(json).getAsJsonObject();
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
        } catch (Throwable e) {
            Log.w(TAG, "setup", e);
        }
    }
}
