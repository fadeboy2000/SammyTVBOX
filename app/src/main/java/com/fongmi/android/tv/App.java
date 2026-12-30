package com.fongmi.android.tv;

import android.app.Activity;
import android.app.Application;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.core.os.HandlerCompat;

import com.bumptech.glide.Glide;
import com.fongmi.android.tv.db.AppDatabase;
import com.fongmi.android.tv.utils.BootSession;
import com.fongmi.android.tv.utils.Notify;
import com.fongmi.hook.DelegateHook;
import com.fongmi.hook.Hook;
import com.github.catvod.Init;
import com.google.gson.Gson;

public class App extends Application implements Application.ActivityLifecycleCallbacks {

    /**
     * 「进程已被系统拉起」的包内预热广播（2026-10-30 新增 / R103）。
     *
     * <p><b>为什么需要</b>：部分厂商固件会拦掉第三方应用的 {@code BOOT_COMPLETED}，
     * 但系统仍会主动绑定本应用的媒体库服务（{@code MediaLibraryService}，见 {@code PlaybackService}）。
     * 绑定发生时进程已经被拉起，正好是「抢界面」的时机。{@code PlaybackService} 在 {@code onCreate}
     * 里发出这条广播，电视端的 {@code BootReceiver} 收到后走统一的开机拉起流程。</p>
     *
     * <p><b>为什么是包内广播</b>：发送时用 {@code setPackage(getPackageName())} 限定本应用，
     * 外部应用无法伪造/监听；且显式指定 package 的广播不受 Android 8+ 隐式广播限制。
     * 手机端（{@code mobile} flavor）没有接收者，发送方已用 {@code BuildConfig.FLAVOR} 跳过。</p>
     *
     * <p><b>为什么用 {@code APPLICATION_ID} 拼接而不是写字面量</b>：Manifest 里声明的是
     * {@code ${applicationId}.action.BOOT_PREHEAT}，两边必须严格一致；写死字面量在将来
     * 改包名（例如做双版本共存加后缀）时会静默失配，且这类失配极难排查。与
     * {@code PlaybackService#LOCAL_BIND_ACTION} 保持同一种写法。</p>
     */
    public static final String ACTION_PREHEAT = BuildConfig.APPLICATION_ID.concat(".action.BOOT_PREHEAT");

    private static volatile App instance;

    private final Handler handler;
    private final Gson gson;
    private final long time;

    private Activity activity;
    /** 全局转发代理：覆写 Android 13+ 新增具体方法，转发系统实现，避免基类抛 UnsupportedOperationException 崩溃。 */
    private Hook global;

    public App() {
        instance = this;
        gson = new Gson();
        time = System.currentTimeMillis();
        handler = HandlerCompat.createAsync(Looper.getMainLooper());
    }

    public static App get() {
        return instance;
    }

    public static Gson gson() {
        return get().gson;
    }

    public static long time() {
        return get().time;
    }

    public static Activity activity() {
        return get().activity;
    }

    /** 站點程序裡沒有真的畫面，由替身頂著（SpiderScreen）。 */
    public static void setActivity(Activity activity) {
        get().activity = activity;
    }

    public static void post(Runnable runnable) {
        get().handler.post(runnable);
    }

    public static void post(Runnable runnable, long delayMillis) {
        get().handler.removeCallbacks(runnable);
        if (delayMillis >= 0) get().handler.postDelayed(runnable, delayMillis);
    }

    public static void removeCallbacks(Runnable runnable) {
        get().handler.removeCallbacks(runnable);
    }

    public static void removeCallbacks(Runnable... runnable) {
        for (Runnable r : runnable) get().handler.removeCallbacks(r);
    }

    /** 站點程序不寫主程式的預設設定檔（見 SpiderProcess#prefs）。 */
    @Override
    public android.content.SharedPreferences getSharedPreferences(String name, int mode) {
        android.content.SharedPreferences real = super.getSharedPreferences(name, mode);
        if (!com.fongmi.android.tv.api.remote.SpiderProcess.isSpider()) return real;
        return com.fongmi.android.tv.api.remote.SpiderProcess.prefs(getBaseContext(), name, real);
    }

    /** 站點程式用這個得知目前畫面；站點程序裡要靠替身通知它。 */
    @Override
    public void registerActivityLifecycleCallbacks(ActivityLifecycleCallbacks callback) {
        super.registerActivityLifecycleCallbacks(callback);
        if (com.fongmi.android.tv.api.remote.SpiderProcess.isSpider()) com.fongmi.android.tv.api.remote.SpiderScreen.watch(callback);
    }

    @Override
    protected void attachBaseContext(Context base) {
        super.attachBaseContext(base);
        Init.set(base);
        // 挂载转发代理：Android 13+ 的具体方法（Flags 重载）基类默认实现抛异常，必须转发系统实现防崩溃
        global = new DelegateHook(base.getPackageName(), base.getPackageManager());
    }

    @Override
    public void onCreate() {
        super.onCreate();
        // 搜尋站點用的獨立程序：只準備站點要用的東西，其他啟動工作（檢查倉口、上傳記錄……）都不做
        if (com.fongmi.android.tv.api.remote.SpiderProcess.isSpider()) {
            Init.set(this);
            com.fongmi.android.tv.api.remote.SpiderProcess.onCreate(this);
            return;
        }
        Notify.createChannel();
        registerActivityLifecycleCallbacks(this);
        // R124：记下「本次进程是在开机后多久启动的」。开机阶段的判据（默认桌面被系统用 HOME 拉起、
        // 开机自启被 BootLauncher 拉起）都靠它，替代了 R123 那条在待机唤醒时必然判错的
        // 「elapsedRealtime < 90 秒」绝对时间窗（elapsedRealtime 包含深睡）。
        BootSession.onProcessStart();
        // 問題記錄（錯誤代碼表）要比 MemoryWatch 早：它會回報上次閃退／被關掉
        com.fongmi.android.tv.utils.problem.ProblemLog.init();
        // 先看上一次是不是在前景被關掉（記憶體不足／站點），再交給 SpiderGuard 記點
        com.fongmi.android.tv.utils.LifeTrace.add("process start");
        com.fongmi.android.tv.utils.MemoryWatch.onProcessStart();
        com.fongmi.android.tv.api.source.SpiderGuard.onProcessStart();
        // 站點程序先開起來，首頁要用時不必等
        com.fongmi.android.tv.api.remote.SpiderRemote.site().warm();
        // 站點在自己的背景執行緒出錯（例如缺原生函式庫）時只結束那條執行緒，不讓整個 App 關掉
        com.fongmi.android.tv.api.source.SpiderCrashGuard.install();
        registerScreenOff();
        registerScreenOn();
        // 后台预热数据库：首次安装 / 版本升级后的首启要建库并跑 5 个 Migration
        // （MIGRATION_31_32 含 History 全表复制），慢闪存上可达 200ms~2s，原来会在首页首个查询处
        // 同步发生、正好压在首帧之前。这里提前到后台线程建库，首帧不再等它。
        // Room 对同一数据库有内部锁，与主线程的首次访问并发是安全的；失败也不影响后续（下次访问会重试）。
        new Thread(() -> {
            try {
                AppDatabase.get();
            } catch (Exception ignored) {
            }
        }, "db-warmup").start();
        com.fongmi.android.tv.api.source.SourceManager.get().start();
        com.fongmi.android.tv.utils.problem.ProblemUpload.start();
        // 只有 CI 模擬器設了系統屬性才會動（操作壓力測試）
        com.fongmi.android.tv.api.source.StressTest.maybeStart();
    }

    /**
     * 监听系统熄屏（R124）。
     *
     * <p><b>为什么必须在这里（App）而不是首页</b>：系统熄屏时窗口会先失去可见性
     * （首页走 {@code onPause → onStop}），若把监听器绑在 Activity 生命周期上，onStop 时就注销了，
     * 永远收不到熄屏时刻 ⇒「待机唤醒算不算开机」这条判据整个失效。</p>
     *
     * <p><b>为什么用 {@code RECEIVER_EXPORTED}</b>（R125 更正注释）：要收到<b>系统</b>发出的广播，
     * 注册时就必须用 EXPORTED；用 NOT_EXPORTED 注册的接收器收不到系统广播。
     * 这里安全的原因是 {@code ACTION_SCREEN_OFF} 属于 <b>protected broadcast</b> ——
     * 只有系统能发，第三方应用伪造不了，所以「导出」并不等于「谁都能指挥本应用」。
     * （R124 的注释写的是「系统保护广播，用 NOT_EXPORTED 注册收不到」，把因果说反了：
     * 恰恰是要 EXPORTED 才收得到。）</p>
     */
    private void registerScreenOff() {
        try {
            ContextCompat.registerReceiver(this, new BroadcastReceiver() {
                @Override
                public void onReceive(Context context, Intent intent) {
                    BootSession.onScreenOff();
                    com.fongmi.android.tv.utils.LifeTrace.add("screen off, inFront=" + BootSession.screenOffInFront());
                    // 2026-12-20（Mina：按電源鍵待機後程式不見了，首頁、設定頁都一樣）：
                    // 待機時程式越大越容易被系統收掉；這裡先把能放的都放掉（閒置站點、圖片快取、預載），
                    // 背景檢測也會在待機期間暫停（見 isInteractive）。
                    com.fongmi.android.tv.utils.MemoryWatch.onScreenOff();
                }
            }, new IntentFilter(Intent.ACTION_SCREEN_OFF), ContextCompat.RECEIVER_EXPORTED);
        } catch (Throwable e) {
            android.util.Log.w("BootSession", "监听熄屏失败", e);
        }
    }

    /**
     * 监听系统亮屏（R134）。
     *
     * <p><b>为什么需要</b>：{@code isWakeSession()} 的「待机时长」= 亮屏时刻 − 熄屏时刻，
     * 「唤醒新鲜度」= 当前时刻 − 亮屏时刻。没有亮屏时刻，持久化的熄屏快照既算不出待机多久，
     * 也挡不住「进程在亮屏状态下被杀、很久后按主页键」的误判。注册方式与熄屏相同：
     * {@code ACTION_SCREEN_ON} 同样是系统 protected broadcast，必须 EXPORTED 才收得到；
     * 在 App 注册（而非 Activity）才能保证收屏时一定活着。</p>
     */
    private void registerScreenOn() {
        try {
            ContextCompat.registerReceiver(this, new BroadcastReceiver() {
                @Override
                public void onReceive(Context context, Intent intent) {
                    BootSession.onScreenOn();
                    com.fongmi.android.tv.utils.LifeTrace.add("screen on");
                    com.fongmi.android.tv.utils.MemoryWatch.onScreenOn();
                    // R156：标准版**不做「待机唤醒拉起」**。
                    //   本树没有 HOME 角色、没有开机广播拉起，是「手动打开」形态（拉起能力只属于功能版）；
                    //   继承来的亮屏主动拉起会让老人一开电视就被抢屏，而控制它的 boot_autostart
                    //   在本树没有任何 UI 入口可关（默认 true）⇒ 等于关不掉，故整条调用摘除。
                    //   ⚠ 拉起实现已在本树**整体删除**（不留死代码，免得后人以为本树还有这能力）：
                    //     功能版 repo-autostart 的 App.java 仍完整保留，两树从本轮起在此文件上有意分叉。
                    // pullOnWakeIfNeeded();
                }
            }, new IntentFilter(Intent.ACTION_SCREEN_ON), ContextCompat.RECEIVER_EXPORTED);
        } catch (Throwable e) {
            android.util.Log.w("BootSession", "监听亮屏失败", e);
        }
    }

    // R156：原 pullOnWakeIfNeeded / pullOnWake（亮屏后主动拉起本应用）已在本树删除 ——
    //   标准版是「手动打开」形态，不做待机唤醒拉起；该能力只保留在 repo-autostart 树。
    //   删除范围：两个私有方法 + lastWakePullAt 字段 + 不再使用的 SystemClock import。

    @Override
    public PackageManager getPackageManager() {
        if (global != null) return global;
        return getBaseContext().getPackageManager();
    }

    @Override
    public String getPackageName() {
        return getBaseContext().getPackageName();
    }

    @Override
    public void onActivityResumed(@NonNull Activity activity) {
        if (activity != activity()) this.activity = activity;
        com.fongmi.android.tv.utils.LifeTrace.activity(activity, "resumed");
        // R137（F2）：全应用前台/后台时刻 —— 熄屏快照据此泛化为「熄屏时本应用任意页面前台」，
        // 修复「熄屏时停在直播/点播页 + 进程被杀 → 唤醒后不算唤醒 → 直达失效」的缺口。
        BootSession.onSelfVisible();
        com.fongmi.android.tv.utils.MemoryWatch.onActivityResumed(activity);
        com.fongmi.android.tv.utils.problem.ProblemLog.event("page " + activity.getClass().getSimpleName());
        // 站點程式跳出的雲盤登入／關注視窗：自動填帳號或關掉（設定 → 雲盤帳號）
        com.fongmi.android.tv.utils.CloudLoginWatcher.start();
        // 站點視窗要疊在這個畫面上；剛建立的畫面要等系統加好視窗才有識別碼，所以排到這次處理之後
        post(() -> com.fongmi.android.tv.api.remote.SpiderRemote.site().showOn(activity()));
        com.fongmi.android.tv.api.source.DeviceStress.onResumed(activity);
        if (com.fongmi.android.tv.api.source.DeviceStress.isRunning()) return;
        // 站點連線測試被站點中斷（App 被關掉、跳回首頁）：剛剛還在測，就自動接著測
        if (!(activity instanceof com.fongmi.android.tv.ui.activity.SelfTestActivity) && com.fongmi.android.tv.api.source.SelfTest.shouldResume()) {
            com.fongmi.android.tv.ui.activity.SelfTestActivity.startResume(activity);
        }
    }

    @Override
    public void onActivityPaused(@NonNull Activity activity) {
        if (activity == activity()) this.activity = null;
        com.fongmi.android.tv.utils.LifeTrace.activity(activity, "paused");
        BootSession.onSelfHidden();
        com.fongmi.android.tv.utils.MemoryWatch.onActivityPaused();
    }

    @Override
    public void onActivityCreated(@NonNull Activity activity, @Nullable Bundle savedInstanceState) {
        com.fongmi.android.tv.utils.OpenPages.add(activity);
        com.fongmi.android.tv.utils.LifeTrace.activity(activity, savedInstanceState == null ? "created" : "created(restored)");
    }

    @Override
    public void onActivityDestroyed(@NonNull Activity activity) {
        com.fongmi.android.tv.utils.OpenPages.remove(activity);
        com.fongmi.android.tv.utils.LifeTrace.activity(activity, "destroyed");
    }

    @Override
    public void onActivitySaveInstanceState(@NonNull Activity activity, @NonNull Bundle outState) {
    }

    @Override
    public void onActivityStarted(@NonNull Activity activity) {
        com.fongmi.android.tv.utils.LifeTrace.activity(activity, "started");
    }

    @Override
    public void onActivityStopped(@NonNull Activity activity) {
        com.fongmi.android.tv.utils.LifeTrace.activity(activity, "stopped");
    }

    /**
     * 系统内存吃紧时主动收缩图片缓存（2026-10-26 低配电视卡死治理 P0-2）。
     *
     * <p><b>为什么必须有它</b>：此前全工程没有任何 onTrimMemory 实现 —— 低配电视上进入
     * 详情页 / 播放页把内存顶到上限后，系统只能走 LMK 直接杀进程，用户看到的就是
     * 「卡死 → 黑屏 → 回到首页」。响应本回调后，Glide 会先收缩资源缓存与位图池，
     * 封面重新联网加载一次即可，比整个进程被杀温和得多。</p>
     *
     * <p>{@code TRIM_MEMORY_RUNNING_*} 是「本进程在前台但系统内存不足」；
     * {@code TRIM_MEMORY_BACKGROUND/UI_HIDDEN} 是「本进程已退到后台」，此时更应清。
     * {@code trimMemory} 必须在主线程调用（本回调本身就在主线程）。</p>
     */
    @Override
    public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        if (com.fongmi.android.tv.api.remote.SpiderProcess.isSpider()) {
            // 站點程序：只放掉閒置的站點，心跳、生命週期紀錄是主程式的
            if (level >= TRIM_MEMORY_RUNNING_LOW && level != TRIM_MEMORY_UI_HIDDEN) com.fongmi.android.tv.api.loader.BaseLoader.get().trim(true);
            return;
        }
        com.fongmi.android.tv.utils.LifeTrace.add("trimMemory " + level);
        // 記憶體吃緊：先放掉閒置的站點程式（每個 JS / Python 站點都各佔一份引擎）
        try {
            com.fongmi.android.tv.utils.MemoryWatch.onTrimMemory(level);
        } catch (Throwable ignored) {
        }
        // 前台記憶體偏低 / 嚴重不足，或已退背景且系統要回收：先停掉下一集預載（正在播的不動）。
        if (level == TRIM_MEMORY_RUNNING_LOW || level == TRIM_MEMORY_RUNNING_CRITICAL || level >= TRIM_MEMORY_MODERATE) {
            try {
                com.fongmi.android.tv.player.PlayerManager.onLowMemory();
            } catch (Throwable ignored) {
            }
        }
        if (level < TRIM_MEMORY_RUNNING_MODERATE && level < TRIM_MEMORY_BACKGROUND) return;
        try {
            Glide.get(this).trimMemory(level);
        } catch (Throwable ignored) {
        }
    }
}