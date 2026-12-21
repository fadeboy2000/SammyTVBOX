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
                    String keyword = data.readString();
                    boolean quick = data.readInt() == 1;
                    String page = data.readString();
                    IBinder callback = data.readStrongBinder();
                    Site site = Site.get(key, name);
                    site.setApi(api);
                    site.setExt(ext == null ? "" : ext);
                    site.setJar(jar);
                    running.put(id, executor.submit(() -> search(id, site, keyword, quick, page, callback)));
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

    private void search(int id, Site site, String keyword, boolean quick, String page, IBinder callback) {
        boolean ok = false;
        String text;
        try {
            Spider spider = site.spider();
            text = "1".equals(page) ? spider.searchContent(keyword, quick) : spider.searchContent(keyword, quick, page);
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
