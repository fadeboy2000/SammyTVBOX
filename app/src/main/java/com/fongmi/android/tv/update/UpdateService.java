package com.fongmi.android.tv.update;

import android.app.Notification;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.net.Uri;
import android.os.Build;
import android.os.IBinder;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.Log;

import androidx.annotation.Nullable;
import androidx.core.app.NotificationCompat;
import androidx.core.app.NotificationManagerCompat;
import androidx.core.content.ContextCompat;
import androidx.core.content.FileProvider;

import com.fongmi.android.tv.BuildConfig;
import com.fongmi.android.tv.R;
import com.fongmi.android.tv.utils.Notify;
import com.fongmi.android.tv.utils.ResUtil;
import com.github.catvod.net.OkHttp;
import com.github.catvod.utils.Path;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.Locale;

import okhttp3.Call;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * 下载安装包的前台服务。
 *
 * <h3>为什么必须前台服务</h3>
 * 94MB 安装包在电视上要下 1 分钟以上，用户按返回离开设置页很常见。若把下载放在页面的
 * 生命周期里，退出即中断；放前台服务后**下载与界面解耦**，界面只是观察者
 * （见 {@link UpdateState}），回到设置页点版本行还能接着看进度。
 *
 * <h3>与系统约束的对应关系（targetSdk 37）</h3>
 * <ul>
 *   <li>Android 14+ 要求声明 {@code foregroundServiceType}，本服务用 {@code dataSync}，
 *       对应权限 {@code FOREGROUND_SERVICE_DATA_SYNC}（见 AndroidManifest）；</li>
 *   <li>Android 15+ 对 dataSync 类型有 6 小时上限，超时系统会回调
 *       {@link #onTimeout(int)} —— 必须停掉自己，否则进程被强杀会留下半个 apk；</li>
 *   <li>前台服务只能从「应用可见」时启动。本服务只由用户点击触发，天然满足；
 *       从通知栏「重新下载」也走 Activity，不在后台偷偷拉起。</li>
 * </ul>
 */
public class UpdateService extends Service {

    private static final String TAG = "UpdateService";

    public static final String ACTION_START = BuildConfig.APPLICATION_ID + ".action.UPDATE_START";
    public static final String ACTION_CANCEL = BuildConfig.APPLICATION_ID + ".action.UPDATE_CANCEL";

    private static final String EXTRA_URL = "url";
    private static final String EXTRA_URLS = "urls";
    private static final String EXTRA_VERSION = "version";
    private static final String EXTRA_SIZE = "size";
    private static final String EXTRA_CODE = "code";

    /** 不知道檔案大小時，最多寫這麼多就停（b104：以前無長度的串流要全部寫完才被拒絕）。 */
    private static final long MAX_UNKNOWN = 300L * 1024 * 1024;
    /** 單一下載網址的總時限。 */
    private static final long ATTEMPT_LIMIT = 30L * 60 * 1000;

    /** 小於這個大小的「安裝包」一定是加速節點回的錯誤頁（b103：曾經下載到 1 KB 還顯示「下載完成」）。 */
    private static final long MIN_APK = 1024 * 1024;

    /** 正在跑的下載工作編號；舊工作晚結束時看到編號變了，就不碰狀態、不刪別人的檔案。 */
    private static final java.util.concurrent.atomic.AtomicInteger GENERATION = new java.util.concurrent.atomic.AtomicInteger();
    private static volatile Thread worker;

    /** 通知 ID：与 Notify.ID(9527) 错开，避免覆盖播放通知。 */
    public static final int NOTIFY_PROGRESS = 9528;
    public static final int NOTIFY_DONE = 9529;

    /** 进度通知的节流间隔：点播/下载的进度回调很密，太频繁 notify 会拖慢主线程。 */
    private static final long NOTIFY_INTERVAL = 400;

    private static volatile Call current;

    private volatile boolean canceled;
    private long lastNotifyAt;
    /** 本次下载的起始时刻（elapsedRealtime），用于算平均速度。 */
    private long startAt;
    private File target;

    // ==================== 对外入口 ====================

    /**
     * 启动下载。调用前应先通过 {@link UpdateState#downloading} 把 info / total 写进状态，
     * 这样界面切回来时能立刻显示「正在下载 xxx」而不是空白。
     */
    public static void start(Context context, String url, String version) {
        start(context, new String[]{url}, version, 0, 0);
    }

    public static void start(Context context, String[] urls, String version, long size) {
        start(context, urls, version, size, 0);
    }

    /** 每一版用自己的檔名（b104）：舊版晚到的清理、或系統安裝器還拿著的舊檔，都不會刪到新版。 */
    public static File apkFile(long code) {
        return new File(Path.cache(), code > 0 ? "update-" + code + ".apk" : "update.apk");
    }

    /**
     * b103：依序試多個下載網址（選定的節點 → 直連 → 其他節點）。下載完會檢查檔案大小與能否解析成安裝包，
     * 不對就換下一個網址；全部不對才算失敗。這樣加速節點回錯誤頁時不會變成「1 KB 下載完成、卻裝不了」。
     */
    public static void start(Context context, String[] urls, String version, long size, long code) {
        if (urls == null || urls.length == 0 || TextUtils.isEmpty(urls[0])) return;
        Intent intent = new Intent(context, UpdateService.class);
        intent.setAction(ACTION_START);
        intent.putExtra(EXTRA_URL, urls[0]);
        intent.putExtra(EXTRA_URLS, urls);
        intent.putExtra(EXTRA_VERSION, version);
        intent.putExtra(EXTRA_SIZE, size);
        intent.putExtra(EXTRA_CODE, code);
        try {
            ContextCompat.startForegroundService(context, intent);
        } catch (Throwable e) {
            // Android 12+ 后台启动前台服务会抛 ForegroundServiceStartNotAllowedException。
            // 本服务只由点击触发，正常不会走到这里；真走到了也不能崩，提示用户回前台再试。
            e.printStackTrace();
            UpdateState.failed(ResUtil.getString(R.string.update_check_failed_network));
        }
    }

    public static boolean isRunning() {
        Thread running = worker;
        return running != null && running.isAlive();
    }

    public static void cancel(Context context) {
        try {
            Intent intent = new Intent(context, UpdateService.class);
            intent.setAction(ACTION_CANCEL);
            context.startService(intent);
        } catch (Throwable e) {
            e.printStackTrace();
        }
    }

    // ==================== Service 生命周期 ====================

    @Override
    public int onStartCommand(@Nullable Intent intent, int flags, int startId) {
        String action = intent == null ? "" : String.valueOf(intent.getAction());
        if (ACTION_CANCEL.equals(action)) {
            canceled = true;
            abortCurrent();
            finish();
            return START_NOT_STICKY;
        }
        String url = intent == null ? null : intent.getStringExtra(EXTRA_URL);
        String[] urls = intent == null ? null : intent.getStringArrayExtra(EXTRA_URLS);
        if (urls == null || urls.length == 0) urls = new String[]{url};
        long size = intent == null ? 0 : intent.getLongExtra(EXTRA_SIZE, 0);
        long code = intent == null ? 0 : intent.getLongExtra(EXTRA_CODE, 0);
        String version = intent == null ? "" : String.valueOf(intent.getStringExtra(EXTRA_VERSION));
        if (TextUtils.isEmpty(url)) {
            finish();
            return START_NOT_STICKY;
        }
        // 必须尽快进入前台态（系统给 5 秒），所以先挂一条「准备中」通知再开线程
        enterForeground(buildProgress(version, 0, 0, 0));
        if (isRunning() && !canceled) {
            // b103：已經在下載就不重開（以前會掐掉舊的再開新的，舊執行緒的善後會把新下載的檔刪掉）
            return START_NOT_STICKY;
        }
        canceled = false;
        download(urls, version, size, code);
        return START_NOT_STICKY;
    }

    @Override
    public void onTimeout(int startId) {
        // Android 15+ dataSync 前台服务有累计时长上限，超时必须主动停，不能装作没发生
        Log.w(TAG, "foreground service timeout, stop");
        canceled = true;
        abortCurrent();
        UpdateState.failed(ResUtil.getString(R.string.update_check_failed_network));
        finish();
    }

    @Nullable
    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onDestroy() {
        abortCurrent();
        super.onDestroy();
    }

    // ==================== 下载 ====================

    private void download(String[] urls, String version, long size, long code) {
        target = apkFile(code);
        int generation = GENERATION.incrementAndGet();
        File part = new File(Path.cache(), "update-" + generation + ".part");
        // ⛔ 用独立线程而不是 Task 线程池：Task.submit 只有 5 个线程，且被测速 / 检查更新共用，
        //    一旦被占满，下载会排在后面迟迟不开始，而前台通知已经挂出去了（用户看到 0% 卡住）。
        Thread thread = new Thread(() -> {
            // b110：下載用背景優先權，不跟畫面、遙控器反應搶 CPU（盒子只有 4 核、很慢）
            try {
                android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);
            } catch (Throwable ignored) {
            }
            try {
                String problem = null;
                for (String url : urls) {
                    if (TextUtils.isEmpty(url)) continue;
                    if (canceled || generation != GENERATION.get()) throw new InterruptedException("canceled");
                    try {
                        // b104：換一條線就把來源、速度、進度歸零（以前沿用上一條 1 KB 錯誤檔的 1024/1024）
                        UpdateState.restart(size);
                        fetch(url, part, version, size);
                        problem = verify(part, size, code);
                        if (problem == null) break;
                        Log.w(TAG, "bad package from " + url + ": " + problem);
                    } catch (InterruptedException e) {
                        throw e;
                    } catch (Throwable e) {
                        if (canceled) throw new InterruptedException("canceled");
                        problem = String.valueOf(e.getMessage());
                        Log.w(TAG, "download failed from " + url + ": " + problem);
                    }
                    Path.clear(part);
                }
                if (generation != GENERATION.get()) return;
                if (canceled) throw new InterruptedException("canceled");
                if (problem != null) throw new IllegalStateException(problem);
                Path.clear(target);
                if (!part.renameTo(target)) throw new IllegalStateException("rename failed");
                if (code > 0) UpdateState.downloaded(target, code);
                else UpdateState.downloaded(target);
                // 先移除进度通知再发「下载完成」，否则两条通知会同时在通知栏里
                removeProgressForeground();
                showDone(version);
                stopSelf();
            } catch (Throwable e) {
                Log.e(TAG, "download failed: " + e.getMessage());
                // 只清自己的暫存檔；update.apk 只在驗證通過後才會被換掉
                Path.clear(part);
                if (generation != GENERATION.get()) return;
                if (canceled) {
                    UpdateState.canceled();
                } else {
                    UpdateState.failed(ResUtil.getString(R.string.update_download_failed));
                }
                removeProgressForeground();
                stopSelf();
            } finally {
                if (worker == Thread.currentThread()) worker = null;
            }
        }, "update-download");
        worker = thread;
        thread.start();
    }

    private void fetch(String url, File file, String version, long size) throws Exception {
        Call call = UpdateHttp.newCall(url, TAG);
        current = call;
        try (Response response = call.execute()) {
            if (!response.isSuccessful()) throw new IllegalStateException("HTTP " + response.code());
            ResponseBody body = response.body();
            long length = body.contentLength();
            // 發行大小已知、伺服器卻回報別的長度：一定不是那個安裝包，不用寫
            if (size > 0 && length > 0 && length != size) throw new IllegalStateException("length " + length + " != " + size);
            write(body.byteStream(), length, size, version, file);
        } finally {
            if (current == call) current = null;
        }
    }

    /** 下載好的檔案是不是真的安裝包（大小對、能解析、包名對、版號對）。回傳 null = 沒問題。 */
    private String verify(File file, long size, long code) {
        long length = file.length();
        if (length < MIN_APK) return "too small: " + length;
        if (size > 0 && length != size) return "size " + length + " != " + size;
        try {
            android.content.pm.PackageInfo info = getPackageManager().getPackageArchiveInfo(file.getAbsolutePath(), 0);
            if (info == null) return "not an apk";
            if (!getPackageName().equals(info.packageName)) return "package " + info.packageName;
            // b104：核對目標版號，避免節點回了別的版本卻被記成目標版
            long got = androidx.core.content.pm.PackageInfoCompat.getLongVersionCode(info);
            if (code > 0 && got != code) return "version " + got + " != " + code;
        } catch (Throwable e) {
            return "parse: " + e.getMessage();
        }
        return null;
    }

    private void write(InputStream stream, long length, long size, String version, File file) throws Exception {
        startAt = android.os.SystemClock.elapsedRealtime();
        // 進度的分母：優先用發行大小，其次伺服器回報的長度；都不知道就是 -1（不顯示百分比）
        long expected = size > 0 ? size : length;
        // 寫入上限：超過預期大小就立刻停，不知道大小也有上限
        // issue 13 P2：不知道發行大小時，伺服器回報的長度不能當上限（回報 301MB 就會寫完 301MB），一律用 MAX_UNKNOWN
        long limit = size > 0 ? size : MAX_UNKNOWN;
        if (size <= 0 && length > MAX_UNKNOWN) throw new IllegalStateException("too large: " + length + " > " + MAX_UNKNOWN);
        long total = 0;
        byte[] buffer = new byte[16 * 1024];
        try (BufferedInputStream input = new BufferedInputStream(stream); FileOutputStream output = new FileOutputStream(Path.create(file))) {
            int read;
            while ((read = input.read(buffer)) != -1) {
                if (canceled || Thread.interrupted()) throw new InterruptedException("canceled");
                total += read;
                if (total > limit) throw new IllegalStateException("too large: > " + limit);
                if (android.os.SystemClock.elapsedRealtime() - startAt > ATTEMPT_LIMIT) throw new IllegalStateException("download too slow");
                output.write(buffer, 0, read);
                UpdateState.progress(total, expected, speedOf(total));
                notifyProgress(version, total, expected);
            }
            if (total == 0) throw new IllegalStateException("empty download");
        }
    }

    /**
     * 平均速度（字节/秒）。
     *
     * <p>刻意用「累计字节 ÷ 累计耗时」而不是瞬时速度：瞬时值会因为 TCP 窗口、镜像缓存抖动
     * 在通知栏里反复跳变；平均速度单调平滑，用户对「还剩多久」的判断也更准。</p>
     */
    private long speedOf(long total) {
        long cost = android.os.SystemClock.elapsedRealtime() - startAt;
        if (cost < 500) return 0;
        return total * 1000 / cost;
    }

    private void notifyProgress(String version, long downloaded, long total) {
        // 單調時鐘限頻；長度未知（-1）時不能用「已讀 < 總長」當放行條件，否則每 16KB 都發一次通知
        long now = android.os.SystemClock.elapsedRealtime();
        boolean finished = total > 0 && downloaded >= total;
        if (now - lastNotifyAt < NOTIFY_INTERVAL && !finished) return;
        lastNotifyAt = now;
        int progress = total > 0 ? (int) Math.min(100, downloaded * 100 / total) : 0;
        try {
            NotificationManagerCompat.from(this).notify(NOTIFY_PROGRESS, buildProgress(version, progress, downloaded, total));
        } catch (Throwable e) {
            // 缺 POST_NOTIFICATIONS 时通知发不出去，但下载必须继续
            e.printStackTrace();
        }
    }

    // ==================== 通知 ====================

    private void enterForeground(Notification notification) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(NOTIFY_PROGRESS, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
            } else {
                startForeground(NOTIFY_PROGRESS, notification);
            }
        } catch (Throwable e) {
            e.printStackTrace();
        }
    }

    private Notification buildProgress(String version, int progress, long downloaded, long total) {
        NotificationCompat.Builder builder = new NotificationCompat.Builder(this, Notify.DEFAULT)
                .setSmallIcon(android.R.drawable.stat_sys_download)
                .setContentTitle(getString(R.string.update_downloading, version))
                .setContentText(progressText(progress, downloaded, total))
                .setProgress(100, progress, total <= 0)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .setContentIntent(shellIntent());
        NotificationCompat.BigTextStyle style = new NotificationCompat.BigTextStyle().bigText(progressText(progress, downloaded, total));
        builder.setStyle(style);
        builder.addAction(0, getString(R.string.update_cancel), cancelIntent());
        return builder.build();
    }

    private String progressText(int progress, long downloaded, long total) {
        if (total <= 0) return getString(R.string.update_downloading_unknown);
        return String.format(Locale.US, "%d%%  %s / %s", progress, size(downloaded), size(total));
    }

    private void showDone(String version) {
        try {
            boolean canInstall = canInstall();
            NotificationCompat.Builder builder = new NotificationCompat.Builder(this, Notify.DEFAULT)
                    .setSmallIcon(android.R.drawable.stat_sys_download_done)
                    .setContentTitle(getString(R.string.update_download_done))
                    .setContentText(getString(R.string.update_download_done_desc, version))
                    .setAutoCancel(true)
                    .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                    // 有权限时点通知直接进系统安装器；没权限就回应用（在应用里引导授权，
                    // 直接从通知硬启安装只会静默失败，用户完全看不懂发生了什么）
                    .setContentIntent(canInstall ? installPending() : shellIntent());
            if (canInstall) builder.addAction(0, getString(R.string.update_install), installPending());
            NotificationManagerCompat.from(this).notify(NOTIFY_DONE, builder.build());
        } catch (Throwable e) {
            e.printStackTrace();
        }
    }

    private PendingIntent shellIntent() {
        Intent intent = getPackageManager().getLaunchIntentForPackage(getPackageName());
        if (intent == null) intent = new Intent();
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        return PendingIntent.getActivity(this, 0, intent, pendingFlags());
    }

    private PendingIntent cancelIntent() {
        Intent intent = new Intent(this, UpdateService.class);
        intent.setAction(ACTION_CANCEL);
        return PendingIntent.getService(this, 1, intent, pendingFlags());
    }

    /**
     * 「安装」动作 → 系统安装器。
     *
     * <p>用 {@code PendingIntent.getActivity} 而不是「广播 → 再 startActivity」：
     * 用户点通知动作本身就是前台交互，系统允许直接起安装界面；而广播里再起 Activity
     * 在 Android 10+ 会被后台启动限制拦掉。</p>
     */
    private PendingIntent installPending() {
        return PendingIntent.getActivity(this, 2, installViewIntent(), pendingFlags());
    }

    private Intent installViewIntent() {
        Intent intent = new Intent(Intent.ACTION_VIEW);
        intent.setDataAndType(apkUri(), "application/vnd.android.package-archive");
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_GRANT_READ_URI_PERMISSION);
        return intent;
    }

    private Uri apkUri() {
        return FileProvider.getUriForFile(this, BuildConfig.APPLICATION_ID + ".provider", target);
    }

    private boolean canInstall() {
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.O || getPackageManager().canRequestPackageInstalls();
    }

    private int pendingFlags() {
        return PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE;
    }

    /** 摘掉前台态并同时移除进度通知（下载完成后由「下载完成」通知接管）。 */
    private void removeProgressForeground() {
        try {
            stopForeground(STOP_FOREGROUND_REMOVE);
        } catch (Throwable e) {
            e.printStackTrace();
        }
    }

    private void abortCurrent() {
        Call call = current;
        if (call != null) {
            try {
                call.cancel();
            } catch (Throwable ignored) {
            }
        }
        current = null;
    }

    private void finish() {
        try {
            stopForeground(STOP_FOREGROUND_REMOVE);
        } catch (Throwable ignored) {
        }
        try {
            NotificationManagerCompat.from(this).cancel(NOTIFY_PROGRESS);
        } catch (Throwable ignored) {
        }
        stopSelf();
    }

    // ==================== 安装 ====================

    /**
     * 拉起系统安装器。
     *
     * <p>走 FileProvider（authority 与 Manifest 里的 {@code ${applicationId}.provider} 一致），
     * 因为 targetSdk 37 下不允许用 {@code file://} 分享。</p>
     *
     * <p>Android 8+ 还需「安装未知应用」授权：没授权时**不要**直接 try 安装（会静默失败），
     * 而是跳到系统授权页，让用户点一下回来再装。</p>
     */
    public static void install(Context context, File apk) {
        if (apk == null || !apk.exists()) {
            Notify.show(R.string.update_file_missing);
            UpdateState.discard(apk, ResUtil.getString(R.string.update_file_missing));
            return;
        }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !context.getPackageManager().canRequestPackageInstalls()) {
                Intent intent = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + context.getPackageName()));
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                context.startActivity(intent);
                Notify.show(R.string.update_need_install_permission);
                return;
            }
            int problem = checkArchive(context, apk);
            if (problem != 0) {
                Notify.show(problem);
                // b103：壞掉／不需要的安裝包直接丟掉，讓「下載完成」視窗關掉、版本行回到可重新檢查，
                //       不再卡在「立即安裝」按了沒反應、只能退出程式。
                if (problem != R.string.update_sign_mismatch) UpdateState.discard(apk, ResUtil.getString(problem));
                return;
            }
            Uri uri = FileProvider.getUriForFile(context, BuildConfig.APPLICATION_ID + ".provider", apk);
            Intent intent = new Intent(Intent.ACTION_VIEW);
            intent.setDataAndType(uri, "application/vnd.android.package-archive");
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_GRANT_READ_URI_PERMISSION);
            context.startActivity(intent);
        } catch (Throwable e) {
            e.printStackTrace();
            Notify.show(R.string.update_install_failed);
        }
    }

    /**
     * 安装前自检（肥山米看電影）：系统安装程序失败时只会说「未安装应用程序」，App 拿不到原因。
     * 这里先看安装包能不能解析、版本号是否更新、签名是否和已安装的一致，有问题就直接说清楚。
     * 读不到签名信息时不拦（交给系统安装程序）。
     */
    private static int checkArchive(Context context, File apk) {
        try {
            android.content.pm.PackageManager pm = context.getPackageManager();
            int flags = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P ? android.content.pm.PackageManager.GET_SIGNING_CERTIFICATES : android.content.pm.PackageManager.GET_SIGNATURES;
            android.content.pm.PackageInfo archive = pm.getPackageArchiveInfo(apk.getAbsolutePath(), flags);
            if (archive == null) return R.string.update_bad_package;
            if (!context.getPackageName().equals(archive.packageName)) return R.string.update_bad_package;
            long newCode = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P ? archive.getLongVersionCode() : archive.versionCode;
            if (newCode <= BuildConfig.VERSION_CODE) return R.string.update_not_newer;
            android.content.pm.PackageInfo self = pm.getPackageInfo(context.getPackageName(), flags);
            java.util.Set<String> mine = certs(self);
            java.util.Set<String> theirs = certs(archive);
            if (!mine.isEmpty() && !theirs.isEmpty() && java.util.Collections.disjoint(mine, theirs)) return R.string.update_sign_mismatch;
        } catch (Throwable e) {
            e.printStackTrace();
        }
        return 0;
    }

    @SuppressWarnings("deprecation")
    private static java.util.Set<String> certs(android.content.pm.PackageInfo info) {
        java.util.Set<String> out = new java.util.HashSet<>();
        if (info == null) return out;
        android.content.pm.Signature[] list = null;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && info.signingInfo != null) list = info.signingInfo.getApkContentsSigners();
        if (list == null) list = info.signatures;
        if (list != null) for (android.content.pm.Signature sig : list) out.add(sig.toCharsString());
        return out;
    }

    /** 字节数 → 「94.6 MB」。用于通知与弹窗里的体量展示。 */
    public static String size(long bytes) {
        if (bytes <= 0) return "0 MB";
        double mb = bytes / 1024.0 / 1024.0;
        if (mb >= 1) return String.format(Locale.US, "%.1f MB", mb);
        return String.format(Locale.US, "%d KB", Math.max(1, bytes / 1024));
    }
}
