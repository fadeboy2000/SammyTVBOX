package com.fongmi.android.tv.update;

import android.app.Activity;

import com.fongmi.android.tv.App;
import com.github.catvod.utils.Prefers;

import java.io.File;

/**
 * 自动更新（肥山米看電影）：打开首页时在后台检查本专案 GitHub Releases，
 * 有新版就用「自动」下载源在后台下载，下完回到首页时直接跳出系统安装画面。
 *
 * <p>CI 每次编译都会发布 {@code b<versionCode>-leanback}（电视 armv7）与
 * {@code b<versionCode>-mobile}（手机 arm64）两个 Release，签名固定，安装即覆盖升级，设定与纪录都保留。</p>
 *
 * <p>只在首页触发安装：看片中途不会跳出安装画面打断播放。</p>
 */
public final class AutoUpdate implements UpdateState.Listener {

    private static final String KEY = "auto_update";
    private static final String KEY_LAST = "auto_update_last";
    /** 两次自动检查的最短间隔。 */
    private static final long INTERVAL = 3 * 60 * 60 * 1000L;

    private static final AutoUpdate INSTANCE = new AutoUpdate();

    private static final long START_DELAY = 90 * 1000L;

    private static boolean running;
    private static boolean scheduled;
    private static boolean prompted;
    private static Class<?> home;

    private AutoUpdate() {
    }

    public static boolean isOn() {
        return Prefers.getBoolean(KEY, true);
    }

    public static void toggle() {
        Prefers.put(KEY, !isOn());
    }

    /** 首页 onResume 调用：已下载好的新版先装；否则到时间就检查一次。 */
    public static void onHome(Activity activity) {
        home = activity.getClass();
        if (UpdateState.isDownloaded()) {
            install(activity);
            return;
        }
        if (!isOn() || running || scheduled || UpdateState.isBusy()) return;
        if (System.currentTimeMillis() - Prefers.getLong(KEY_LAST, 0L) < INTERVAL) return;
        // 開 App 後先讓首頁和片庫載完，90 秒後才在背景查新版、下載（剛開啟時不搶網路）
        scheduled = true;
        App.post(AutoUpdate::checkNow, START_DELAY);
    }

    private static void checkNow() {
        scheduled = false;
        if (!isOn() || running || UpdateState.isBusy()) return;
        Prefers.put(KEY_LAST, System.currentTimeMillis());
        running = true;
        UpdateState.addListener(INSTANCE);
        UpdateCenter.check();
    }

    private static void install(Activity activity) {
        if (prompted) return;
        File file = UpdateState.getFile();
        if (file == null || !file.exists()) return;
        prompted = true;
        UpdateService.install(activity, file);
    }

    private static void finish() {
        running = false;
        UpdateState.removeListener(INSTANCE);
    }

    @Override
    public void onUpdateStateChanged() {
        switch (UpdateState.getPhase()) {
            case UpdateState.PHASE_AVAILABLE:
                UpdateCenter.download(Mirror.byKey(Mirror.shared(), ""));
                break;
            case UpdateState.PHASE_DOWNLOADED:
                finish();
                Activity activity = App.activity();
                if (activity != null && home != null && home.isInstance(activity)) install(activity);
                break;
            case UpdateState.PHASE_LATEST:
            case UpdateState.PHASE_FAILED:
            case UpdateState.PHASE_IDLE:
                finish();
                break;
            default:
                break;
        }
    }
}
