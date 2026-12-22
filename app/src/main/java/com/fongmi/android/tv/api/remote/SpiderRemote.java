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
 * 主程式這一端：把站點搜尋交給「:spider」程序（{@link SpiderService}）跑。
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
    /** 連續這麼多次叫不起站點程序，就先在主程式裡跑（例如系統不讓開新程序）。 */
    private static final int MAX_BIND_FAIL = 3;

    static final String OP_SEARCH = "search";
    static final String OP_HOME = "home";
    static final String OP_CATEGORY = "category";
    static final String OP_DETAIL = "detail";

    private static final SpiderRemote INSTANCE = new SpiderRemote();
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
    private int setupGen = -1;
    private int bindFails;
    private volatile boolean everConnected;
    private boolean expectDeath;
    private volatile long lastUse;

    private static volatile JsonObject net = new JsonObject();
    private static final AtomicInteger netGen = new AtomicInteger();

    private SpiderRemote() {
    }

    public static SpiderRemote get() {
        return INSTANCE;
    }

    /**
     * 要不要交給站點程序。站點程序自己不再轉；從來沒叫起來過、連續失敗才在主程式裡跑
     * （b133：站點程序剛被弄掛、系統延後重開時退回主程式跑，結果主程式又被站點弄掛）。
     */
    public boolean enabled() {
        return !SpiderProcess.isSpider() && (everConnected || bindFails < MAX_BIND_FAIL);
    }

    /** 這條執行緒上的首頁／分類／詳情是不是背景檢測（要交給站點程序）。 */
    public boolean background() {
        return Boolean.TRUE.equals(BACKGROUND.get()) && enabled();
    }

    /** 包住一段背景檢測：期間這條執行緒上的站點首頁／分類／詳情都在站點程序裡跑。 */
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

    /**
     * 在站點程序裡執行 searchContent，回傳站點給的原始文字。
     *
     * @return null 表示站點程序叫不起來，呼叫端要自己在主程式裡跑
     */
    @Nullable
    public String search(@NonNull Site site, @NonNull String keyword, boolean quick, @NonNull String page) throws Exception {
        JsonObject args = new JsonObject();
        args.addProperty("keyword", keyword);
        args.addProperty("quick", quick);
        args.addProperty("page", page);
        return call(site, OP_SEARCH, args);
    }

    /** 首頁：回傳 {home, video}（兩段站點原始文字）。 */
    @Nullable
    public JsonObject home(@NonNull Site site) throws Exception {
        String text = call(site, OP_HOME, new JsonObject());
        return text == null ? null : com.google.gson.JsonParser.parseString(text).getAsJsonObject();
    }

    @Nullable
    public String category(@NonNull Site site, String tid, String page, boolean filter, Map<String, String> extend) throws Exception {
        JsonObject args = new JsonObject();
        args.addProperty("tid", tid);
        args.addProperty("page", page);
        args.addProperty("filter", filter);
        JsonObject ext = new JsonObject();
        if (extend != null) for (Map.Entry<String, String> e : extend.entrySet()) ext.addProperty(e.getKey(), e.getValue());
        args.add("extend", ext);
        return call(site, OP_CATEGORY, args);
    }

    @Nullable
    public String detail(@NonNull Site site, String id) throws Exception {
        JsonObject args = new JsonObject();
        args.addProperty("id", id);
        return call(site, OP_DETAIL, args);
    }

    @Nullable
    private String call(@NonNull Site site, @NonNull String op, @NonNull JsonObject args) throws Exception {
        lastUse = SystemClock.elapsedRealtime();
        IBinder binder = connect();
        if (binder == null) {
            // 站點程序曾經能用：這次只是還沒重開好，這個站點這次算失敗，不要退回主程式跑
            if (everConnected) throw new DiedException();
            return null;
        }
        Call call = new Call(SpiderGuard.idOf(site));
        int id = ids.incrementAndGet();
        pending.put(id, call);
        Parcel data = Parcel.obtain();
        try {
            data.writeInterfaceToken(SpiderService.DESCRIPTOR);
            data.writeInt(id);
            data.writeString(site.getKey());
            data.writeString(site.getName());
            data.writeString(site.getApi());
            SpiderProcess.writeBig(data, site.getExt(), SpiderProcess.dir(App.get()));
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
                cancel(binder, id);
                throw new java.util.concurrent.TimeoutException("spider search timeout");
            }
        } catch (InterruptedException e) {
            // 搜尋被取消（離開頁面、逾時）：也請站點程序停掉這個站點
            cancel(binder, id);
            throw e;
        } finally {
            pending.remove(id);
            lastUse = SystemClock.elapsedRealtime();
        }
        if (call.died) throw new DiedException();
        if (!call.ok) throw new Exception(call.text);
        return call.text;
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
                if (connection == null && !bind()) return null;
                long end = SystemClock.elapsedRealtime() + CONNECT_WAIT;
                while (service == null) {
                    long left = end - SystemClock.elapsedRealtime();
                    if (left <= 0) break;
                    lock.wait(left);
                }
                if (service == null) {
                    bindFails++;
                    unbindLocked();
                    Log.w(TAG, "spider process not connected, fails=" + bindFails);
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
                    setupGen = -1;
                    bindFails = 0;
                    everConnected = true;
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
            boolean ok = context.bindService(new Intent(context, SpiderService.class), conn, Context.BIND_AUTO_CREATE);
            if (!ok) {
                bindFails++;
                context.unbindService(conn);
                return false;
            }
            connection = conn;
            SpiderProcess.clean(SpiderProcess.dir(context), 10 * 60_000);
            App.post(idleCheck, IDLE);
            return true;
        } catch (Throwable e) {
            bindFails++;
            Log.w(TAG, "bind", e);
            return false;
        }
    }

    private void setupIfNeeded(IBinder binder) {
        int gen = netGen.get();
        synchronized (lock) {
            if (setupGen == gen && binder == service) return;
        }
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(SpiderService.DESCRIPTOR);
            SpiderProcess.writeBig(data, net.toString(), SpiderProcess.dir(App.get()));
            binder.transact(SpiderService.SETUP, data, reply, 0);
            int remotePid = reply.readInt();
            synchronized (lock) {
                if (binder == service) {
                    setupGen = gen;
                    pid = remotePid;
                }
            }
        } catch (Throwable e) {
            Log.w(TAG, "setup", e);
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    /** 站點程序死了：還在等的站點全部算失敗，記下兇手嫌疑。 */
    private void onDied(IBinder binder) {
        boolean expected;
        int deadPid;
        synchronized (lock) {
            expected = expectDeath;
            expectDeath = false;
            deadPid = pid;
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
        }
        Set<String> suspects = new LinkedHashSet<>();
        List<Call> calls = new ArrayList<>(pending.values());
        for (Call call : calls) {
            if (!call.site.isEmpty()) suspects.add(call.site);
            call.died = true;
            call.latch.countDown();
        }
        if (expected || suspects.isEmpty()) return;
        // 稍等一下再查系統的結束原因（紀錄寫入有一點延遲）：記憶體不足被收掉的不算站點的錯
        new Thread(() -> {
            SystemClock.sleep(1500);
            String reason = exitReason(deadPid);
            boolean memory = "memory".equals(reason);
            Log.w(TAG, "spider process died reason=" + reason + " suspects=" + suspects);
            ProblemLog.report(ErrorCode.SPIDER_PROCESS_DIED, null, "reason", reason, "sites", suspects.toString());
            if (!memory) SpiderGuard.strikeSuspects(suspects);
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

    private void idleCheck() {
        if (!pending.isEmpty() || SystemClock.elapsedRealtime() - lastUse < IDLE) {
            synchronized (lock) {
                if (connection != null) App.post(idleCheck, IDLE);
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
        volatile String text;

        Call(String site) {
            this.site = site;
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
                Call call = pending.get(id);
                if (call == null) return true;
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
