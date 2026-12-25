package com.fongmi.android.tv.update;

import android.app.Activity;
import android.content.pm.PackageInfo;

import androidx.core.content.pm.PackageInfoCompat;
import androidx.fragment.app.FragmentActivity;
import androidx.fragment.app.FragmentManager;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.BuildConfig;
import com.fongmi.android.tv.R;
import com.fongmi.android.tv.api.source.SelfTest;
import com.fongmi.android.tv.api.source.SourceManager;
import com.fongmi.android.tv.ui.dialog.UpdateProgressDialog;
import com.fongmi.android.tv.utils.Notify;
import com.fongmi.android.tv.utils.ResUtil;
import com.fongmi.android.tv.utils.Task;
import com.github.catvod.utils.Path;
import com.github.catvod.utils.Prefers;

import java.io.File;

/**
 * 自動更新（肥山米看電影）。
 *
 * <ul>
 *   <li>每次開 App（以及之後每 3 小時）回到首頁時，在背景查本專案 GitHub Releases；</li>
 *   <li>有新版：直接在背景下載，不跳視窗（b110，Mina：開了自動更新就不用再問；以前跳「正在下載」視窗，
 *       盒子忙的時候按鈕要等七八秒才按得動）。首頁配置還在載入時先等它載完再下載，不跟開機搶網路與儲存；</li>
 *   <li>下載好：在首頁跳出「下載完成 · 立即安裝 / 關閉」視窗。看片時不打斷，回到首頁才問；</li>
 *   <li>按了「關閉」：這次開 App 不再問，下次開 App 再問（已下載的安裝包會保留，不重下）。</li>
 * </ul>
 *
 * <p>設定頁手動下載、按「轉到後臺」的情況也一樣：下載好回到首頁就會問要不要安裝。</p>
 *
 * <p>舊版（b95 以前）的問題：只在下載完成「剛好停在首頁」時才直接叫系統安裝程式，
 * 其他時候都不提示；App 被系統收掉後已下載的安裝包也被忘記；檢查失敗也算檢查過，3 小時內不再查。</p>
 */
public final class AutoUpdate implements UpdateState.Listener {

    private static final String KEY = "auto_update";
    private static final String KEY_LAST = "auto_update_last";
    private static final String TAG = "auto_update";
    /** 兩次自動檢查的最短間隔（每次開 App 第一次回首頁不受限）。 */
    private static final long INTERVAL = 3 * 60 * 60 * 1000L;
    /** 開 App 後先讓首頁和片庫載完再查（JSON 很小，不搶網路）。 */
    private static final long START_DELAY = 15 * 1000L;

    private static final AutoUpdate INSTANCE = new AutoUpdate();

    private static boolean listening;
    private static boolean auto;
    private static boolean scheduled;
    private static boolean checkedThisLaunch;
    private static boolean restored;
    /** 這次開 App 已經問過「要不要安裝」（按了關閉就不再問，下次開 App 再問）。 */
    private static boolean asked;
    /** 自動檢查發現新版、下載剛開始：回到首頁時跳一次下載視窗。 */
    private static boolean announce;
    private static Class<?> home;

    private AutoUpdate() {
    }

    public static boolean isOn() {
        return Prefers.getBoolean(KEY, true);
    }

    public static void toggle() {
        Prefers.put(KEY, !isOn());
    }

    /** 首頁 onResume 呼叫。 */
    public static void onHome(Activity activity) {
        home = activity.getClass();
        // 模擬器壓力測試時不自動更新：安裝視窗會蓋住整個測試
        if (SourceManager.ciNoAuto()) return;
        if (!listening) {
            listening = true;
            UpdateState.addListener(INSTANCE);
        }
        // 已下載好的包先問要不要裝；但不 return —— 照樣排程檢查，快取的舊包不能擋住更新的版本（b102）
        if (UpdateState.isDownloaded()) ask(activity);
        if (UpdateState.isDownloading()) {
            if (announce) showDialog(activity);
            return;
        }
        if (!restored) {
            restored = true;
            Task.execute(AutoUpdate::restore);
        }
        if (!isOn() || scheduled || UpdateState.isBusy()) return;
        if (checkedThisLaunch && System.currentTimeMillis() - Prefers.getLong(KEY_LAST, 0L) < INTERVAL) return;
        scheduled = true;
        App.post(AutoUpdate::checkNow, START_DELAY);
    }

    /** 上次開 App 已下載好、但還沒安裝的新版：不用重下，直接問要不要安裝。 */
    private static void restore() {
        try {
            // 上次沒下載完的暫存檔（b103 起先寫 update-N.part，驗證過才改名成 update.apk）
            File[] parts = Path.cache().listFiles((dir, name) -> name.startsWith("update-") && name.endsWith(".part"));
            if (parts != null && !UpdateService.isRunning()) for (File part : parts) Path.clear(part);
            // b104：每版各自一個 update-<版號>.apk（舊版是 update.apk）。留最新、且比目前安裝版新的那一個，其餘清掉。
            //       這時上次開 App 時交給安裝器的檔案已經用完了，可以安全清理。
            // 這次開 App 已經在下載／已有下載好的包時不清（不能刪到正在用的檔）
            if (UpdateService.isRunning() || UpdateState.isBusy() || UpdateState.isDownloaded()) return;
            File[] apks = Path.cache().listFiles((dir, name) -> name.equals("update.apk") || (name.startsWith("update-") && name.endsWith(".apk")));
            if (apks == null || apks.length == 0) return;
            File best = null;
            PackageInfo bestInfo = null;
            for (File apk : apks) {
                PackageInfo item = App.get().getPackageManager().getPackageArchiveInfo(apk.getAbsolutePath(), 0);
                boolean newer = item != null && App.get().getPackageName().equals(item.packageName) && PackageInfoCompat.getLongVersionCode(item) > BuildConfig.VERSION_CODE;
                if (newer && (bestInfo == null || PackageInfoCompat.getLongVersionCode(item) > PackageInfoCompat.getLongVersionCode(bestInfo))) {
                    if (best != null) Path.clear(best);
                    best = apk;
                    bestInfo = item;
                } else {
                    Path.clear(apk);
                }
            }
            if (best == null) return;
            File file = best;
            PackageInfo info = bestInfo;
            App.post(() -> {
                if (UpdateState.isBusy() || UpdateState.isDownloaded()) return;
                UpdateState.downloaded(file, PackageInfoCompat.getLongVersionCode(info));
            });
        } catch (Throwable e) {
            e.printStackTrace();
        }
    }

    private static void checkNow() {
        scheduled = false;
        if (!isOn() || UpdateState.isBusy()) return;
        if (SelfTest.isActive()) return;
        // b103：使用者已經在設定頁手動查到新版、正在選下載來源：自動更新不插手（以前會同時再開一個下載）。
        //       不記「查過」，下次回首頁再排。
        if (UpdateState.getPhase() == UpdateState.PHASE_AVAILABLE) return;
        checkedThisLaunch = true;
        if (UpdateState.isDownloaded()) {
            // 快取裡有包：靜默查一次，只有比那包更新才改成重新下載
            Prefers.put(KEY_LAST, System.currentTimeMillis());
            UpdateCenter.checkBeyondCached(() -> auto = true);
            return;
        }
        auto = true;
        UpdateCenter.check();
    }

    /** 每隔幾秒看一次首頁配置載完沒；最多等這麼多次（約 2 分鐘），之後照樣開始下載。 */
    private static final int IDLE_TRIES = 12;
    private static final long IDLE_STEP = 10_000L;

    /** 等首頁配置（倉口、站點）載完才開始下載：開機時兩者一起跑，盒子的網路和儲存會被佔滿，畫面卡住。 */
    private static void startWhenIdle(int tries) {
        if (UpdateState.getPhase() != UpdateState.PHASE_AVAILABLE) return;
        boolean busy = com.fongmi.android.tv.api.config.VodConfig.get().isLoading() || SelfTest.isActive();
        if (busy && tries < IDLE_TRIES) {
            App.post(() -> startWhenIdle(tries + 1), IDLE_STEP);
            return;
        }
        UpdateCenter.download(Mirror.byKey(Mirror.shared(), ""));
    }

    private static boolean onHomeNow(Activity activity) {
        return activity != null && home != null && home.isInstance(activity) && !activity.isFinishing();
    }

    private static void ask(Activity activity) {
        if (asked) return;
        File file = UpdateState.getFile();
        if (file == null || !file.exists()) return;
        if (showDialog(activity)) asked = true;
    }

    /** 跳出下載／安裝視窗（下載中顯示進度，下載完顯示「立即安裝」）。 */
    private static boolean showDialog(Activity activity) {
        if (!(activity instanceof FragmentActivity)) return false;
        try {
            FragmentManager fm = ((FragmentActivity) activity).getSupportFragmentManager();
            if (fm.isStateSaved()) return false;
            announce = false;
            if (fm.findFragmentByTag(TAG) != null) return true;
            UpdateProgressDialog.create().show(fm, TAG);
            return true;
        } catch (Throwable e) {
            e.printStackTrace();
            return false;
        }
    }

    @Override
    public void onUpdateStateChanged() {
        Activity activity = App.activity();
        switch (UpdateState.getPhase()) {
            case UpdateState.PHASE_AVAILABLE:
                if (!auto) break;
                auto = false;
                Prefers.put(KEY_LAST, System.currentTimeMillis());
                // b110：自動更新只在背景下載，不跳「正在下載」視窗；下載好才問要不要安裝
                announce = false;
                startWhenIdle(0);
                break;
            case UpdateState.PHASE_DOWNLOADING:
                if (announce && onHomeNow(activity)) showDialog(activity);
                break;
            case UpdateState.PHASE_DOWNLOADED:
                // 新下載好的一包：這次開 App 還沒問過，回到首頁就問
                announce = false;
                asked = false;
                if (onHomeNow(activity)) ask(activity);
                break;
            case UpdateState.PHASE_LATEST:
                if (auto) Prefers.put(KEY_LAST, System.currentTimeMillis());
                auto = false;
                break;
            case UpdateState.PHASE_FAILED:
                // 檢查失敗不算查過：下次回首頁（間隔到了）再試
                if (announce) Notify.show(ResUtil.getString(R.string.update_download_failed));
                auto = false;
                announce = false;
                break;
            default:
                break;
        }
    }
}
