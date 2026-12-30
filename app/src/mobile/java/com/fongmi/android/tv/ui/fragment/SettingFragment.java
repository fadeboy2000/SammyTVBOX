package com.fongmi.android.tv.ui.fragment;

import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.viewbinding.ViewBinding;

import com.fongmi.android.tv.BuildConfig;
import com.fongmi.android.tv.R;
import com.fongmi.android.tv.api.config.LiveConfig;
import com.fongmi.android.tv.api.config.VodConfig;
import com.fongmi.android.tv.api.config.WallConfig;
import com.fongmi.android.tv.bean.Config;
import com.fongmi.android.tv.bean.Site;
import com.fongmi.android.tv.databinding.FragmentSettingBinding;
import com.fongmi.android.tv.db.BackupManager;
import com.fongmi.android.tv.event.ConfigEvent;
import com.fongmi.android.tv.event.RefreshEvent;
import com.fongmi.android.tv.impl.Callback;
import com.fongmi.android.tv.impl.ConfigListener;
import com.fongmi.android.tv.setting.Setting;
import com.fongmi.android.tv.ui.activity.ElderSettingsActivity;
import com.fongmi.android.tv.utils.ElderLock;
import com.fongmi.android.tv.ui.activity.HomeActivity;
import com.fongmi.android.tv.ui.base.BaseFragment;
import com.fongmi.android.tv.ui.dialog.ArrayPickDialog;
import com.fongmi.android.tv.ui.dialog.ConfigDialog;
import com.fongmi.android.tv.ui.dialog.ConfirmDialog;
import com.fongmi.android.tv.ui.dialog.HistoryDialog;
import com.fongmi.android.tv.ui.dialog.RestoreDialog;
import com.fongmi.android.tv.ui.dialog.ThemeDialog;
import com.fongmi.android.tv.utils.FileUtil;
import com.fongmi.android.tv.utils.Notify;
import com.fongmi.android.tv.utils.PermissionUtil;
import com.fongmi.android.tv.ui.dialog.UpdateDialog;
import com.fongmi.android.tv.ui.dialog.UpdateProgressDialog;
import com.fongmi.android.tv.update.UpdateCenter;
import com.fongmi.android.tv.update.UpdateInfo;
import com.fongmi.android.tv.update.UpdateState;
import com.fongmi.android.tv.utils.ResUtil;
import com.google.android.material.color.MaterialColors;
import com.github.catvod.bean.Doh;
import com.github.catvod.net.OkHttp;

import org.greenrobot.eventbus.EventBus;
import org.greenrobot.eventbus.Subscribe;
import org.greenrobot.eventbus.ThreadMode;

import java.util.ArrayList;
import java.util.List;

/**
 * 手机端设置页。
 *
 * <p><b>2026-10-22 换源入口去重</b>：原「点播源 / 直播源」两行各有一个 🏠 图标，
 * 打开 {@code SiteDialog.search().change()} / {@code LiveDialog.show()}，与「长辈设置 → 一键锁定」里
 * 的数据源 / 直播源选择<b>完全重复</b>（同一弹窗、同一套参数），且不受锁定约束 ——
 * 与 {@code ElderLockActivity} 类注释「全站唯一的换源入口」直接矛盾。现移除这两个图标与
 * {@code setSite}/{@code setLive} 回调，换源统一收敛到「一键锁定」；
 * 同时给 {@link #setConfig(Config)} 补上点播源的锁定判断（原来只拦直播源配置）。</p>
 */
public class SettingFragment extends BaseFragment implements ConfigListener, ThemeDialog.Listener {

    private FragmentSettingBinding mBinding;

    /** 用户本次主动点了「检查更新」：只有这种情况下结果回来才自动弹窗。 */
    private boolean awaitingResult;
    /** XML 里声明的版本号默认色（首次读到时缓存），用于「无状态」时恢复原样。 */
    private int versionDefaultColor;
    /** 监听器持有成字段，便于在 onPause 用同一个实例反注册。 */
    private final UpdateState.Listener updateListener = this::updateVersionRow;

    public static SettingFragment newInstance() {
        return new SettingFragment();
    }

    private String getThemeText() {
        int color = Setting.getThemeColor();
        if (color == -1) return getString(R.string.setting_off);
        return getString(color == 0 ? R.string.setting_auto : R.string.setting_custom);
    }

    private int getDohIndex() {
        return Math.max(0, VodConfig.get().getDoh().indexOf(Doh.objectFrom(Setting.getDoh())));
    }

    private String[] getDohList() {
        List<String> list = new ArrayList<>();
        for (Doh item : VodConfig.get().getDoh()) list.add(item.getName());
        return list.toArray(new String[0]);
    }

    private HomeActivity getRoot() {
        return (HomeActivity) requireActivity();
    }

    @Override
    protected ViewBinding getBinding(@NonNull LayoutInflater inflater, @Nullable ViewGroup container) {
        return mBinding = FragmentSettingBinding.inflate(inflater, container, false);
    }

    @Override
    protected void initView() {
        EventBus.getDefault().register(this);
        // 锁定后右侧换成「已锁定」提示（对齐电视端 SettingActivity 的口径）；
        // 之前手机端直接显示真实 URL，老人点进去还能改，等于锁定没生效。
        mBinding.vodUrl.setText(ElderLock.isLocked() ? getString(R.string.elder_site_locked_hint) : VodConfig.getDesc());
        mBinding.sourceText.setText(com.fongmi.android.tv.ui.dialog.SourceDialog.getSummary());
        mBinding.minQualityText.setText(com.fongmi.android.tv.api.source.MinQuality.getName());
        mBinding.autoUpdateText.setText(com.fongmi.android.tv.setting.Setting.getSwitch(com.fongmi.android.tv.update.AutoUpdate.isOn()));
        mBinding.liveUrl.setText((ElderLock.isLiveLocked() || ElderLock.isLocked()) ? getString(R.string.elder_live_locked_hint) : LiveConfig.getDisplayDesc());
        mBinding.wallUrl.setText(WallConfig.getDesc());
        // 版本行不再是「只显示版本号」：它承载检查/下载的六种状态（见 updateVersionRow）
        updateVersionRow();
        setOtherText();
        setCacheText();
    }

    private void setOtherText() {
        mBinding.themeColorText.setText(getThemeText());
        mBinding.dohText.setText(getDohList()[getDohIndex()]);
        mBinding.incognitoText.setText(Setting.getSwitch(Setting.isIncognito()));
        setElderSettingsText();
    }

    /** 长辈设置入口的摘要：直接显示当前锁定状态，老人一眼可见。 */
    private void setElderSettingsText() {
        Site locked = ElderLock.home();
        mBinding.elderSettingsText.setText(locked == null ? getString(R.string.elder_lock_none) : getString(R.string.elder_lock_on, locked.getName()));
    }

    private void setCacheText() {
        FileUtil.getCacheSize(new Callback() {
            @Override
            public void success(String result) {
                mBinding.cacheText.setText(result);
            }
        });
    }

    @Override
    protected void initEvent() {
        mBinding.vod.setOnClickListener(this::onVod);
        mBinding.source.setOnClickListener(this::onSource);
        mBinding.guide.setOnClickListener(view -> com.fongmi.android.tv.ui.activity.GuideActivity.start(requireActivity()));
        mBinding.clearSearch.setOnClickListener(view -> com.fongmi.android.tv.utils.ClearRecords.search(requireActivity(), null));
        mBinding.clearHistory.setOnClickListener(view -> com.fongmi.android.tv.utils.ClearRecords.history(requireActivity(), null));
        mBinding.cloudAccount.setOnClickListener(view -> com.fongmi.android.tv.ui.activity.CloudAccountActivity.start(requireActivity()));
        mBinding.selfTest.setOnClickListener(view -> com.fongmi.android.tv.ui.activity.SelfTestActivity.start(requireActivity()));
        mBinding.selfTestReport.setOnClickListener(view -> new com.google.android.material.dialog.MaterialAlertDialogBuilder(requireActivity()).setTitle(R.string.self_test_report).setMessage(com.fongmi.android.tv.api.source.SelfTest.reportText()).setPositiveButton(R.string.dialog_positive, null).show());
        mBinding.deviceStress.setOnClickListener(view -> com.fongmi.android.tv.ui.activity.DeviceStressActivity.start(requireActivity()));
        mBinding.deviceStressReport.setOnClickListener(view -> new com.google.android.material.dialog.MaterialAlertDialogBuilder(requireActivity()).setTitle(R.string.device_stress_report).setMessage(com.fongmi.android.tv.api.source.DeviceStress.reportText()).setPositiveButton(R.string.dialog_positive, null).show());
        mBinding.autoUpdate.setOnClickListener(view -> {
            com.fongmi.android.tv.update.AutoUpdate.toggle();
            mBinding.autoUpdateText.setText(com.fongmi.android.tv.setting.Setting.getSwitch(com.fongmi.android.tv.update.AutoUpdate.isOn()));
        });
        mBinding.minQuality.setOnClickListener(view -> {
            com.fongmi.android.tv.api.source.MinQuality.next();
            mBinding.minQualityText.setText(com.fongmi.android.tv.api.source.MinQuality.getName());
        });
        mBinding.doh.setOnClickListener(this::setDoh);
        mBinding.live.setOnClickListener(this::onLive);
        mBinding.elderSettings.setOnClickListener(this::onElderSettings);
        mBinding.wall.setOnClickListener(this::onWall);
        mBinding.cache.setOnClickListener(this::onCache);
        mBinding.backup.setOnClickListener(this::onBackup);
        mBinding.player.setOnClickListener(this::onPlayer);
        mBinding.danmaku.setOnClickListener(this::onDanmaku);
        mBinding.restore.setOnClickListener(this::onRestore);
        mBinding.version.setOnClickListener(this::onVersion);
        mBinding.vod.setOnLongClickListener(this::onVodEdit);
        mBinding.live.setOnLongClickListener(this::onLiveEdit);
        mBinding.wall.setOnLongClickListener(this::onWallEdit);
        mBinding.incognito.setOnClickListener(this::setIncognito);
        mBinding.vodHistory.setOnClickListener(this::onVodHistory);
        mBinding.themeColor.setOnClickListener(this::onThemeColor);
        mBinding.liveHistory.setOnClickListener(this::onLiveHistory);
        mBinding.wallDefault.setOnClickListener(this::setWallDefault);
        mBinding.wallRefresh.setOnClickListener(this::setWallRefresh);
        mBinding.wallRefresh.setOnLongClickListener(this::onWallHistory);
    }

    @Override
    public void setConfig(Config config) {
        // 直播源被锁定时，拦截其它直播源配置的加载（与锁定的配置相同的除外，保证重载不被误拦）。
        if (config.getType() == 1 && ElderLock.isLiveLocked() && !config.getUrl().equals(ElderLock.getLiveKey())) {
            Notify.show(R.string.elder_live_blocked);
            return;
        }
        // 数据源锁定：同理拦截「换整套点播配置」。原来只拦直播源，点播配置可以整体换掉 ⇒ 锁定形同虚设。
        // 判据是「要加载的配置 url 是否就是当前正在用的那个」：相同则放行（自动重载不会被误拦）。
        if (config.getType() == 0 && ElderLock.isLocked()) {
            Config current = VodConfig.get().getConfig();
            if (current != null && !config.getUrl().equals(current.getUrl())) {
                Notify.show(R.string.elder_site_blocked);
                return;
            }
        }
        if (config.getUrl().startsWith("file")) {
            PermissionUtil.requestFile(this, allGranted -> load(config));
        } else {
            load(config);
        }
    }

    private void load(Config config) {
        switch (config.getType()) {
            case 0:
                VodConfig.load(config, getCallback());
                break;
            case 1:
                LiveConfig.load(config, getCallback());
                break;
            case 2:
                Setting.putWall(0);
                WallConfig.load(config, getCallback());
                break;
        }
    }

    private Callback getCallback() {
        return new Callback() {
            @Override
            public void start() {
                Notify.progress(requireActivity());
            }

            @Override
            public void success() {
                Notify.dismiss();
                setCacheText();
            }

            @Override
            public void error(String msg) {
                Notify.dismiss();
                Notify.show(msg);
            }
        };
    }

    @Override
    public void setTheme(int color) {
        Setting.putThemeColor(color);
        RefreshEvent.theme();
    }

    /** 数据源锁生效时提示并拦截（与电视端 blockedBySiteLock 同语义）。 */
    private boolean blockedBySiteLock() {
        if (!ElderLock.isLocked()) return false;
        Notify.show(R.string.elder_site_blocked);
        return true;
    }

    /** 直播源锁生效时提示并拦截；数据源锁定同样拦设置页的管理入口（与电视端同语义）。 */
    private boolean blockedByLiveLock() {
        if (!ElderLock.isLiveLocked() && !ElderLock.isLocked()) return false;
        Notify.show(R.string.elder_live_blocked);
        return true;
    }

    private void onVod(View view) {
        if (blockedBySiteLock()) return;
        ConfigDialog.create().vod().show(this);
    }

    private void onSource(View view) {
        if (blockedBySiteLock()) return;
        com.fongmi.android.tv.ui.dialog.SourceDialog.create().onChanged(() -> mBinding.sourceText.setText(com.fongmi.android.tv.ui.dialog.SourceDialog.getSummary())).show(requireActivity());
    }

    private void onLive(View view) {
        if (blockedByLiveLock()) return;
        ConfigDialog.create().live().show(this);
    }

    /**
     * 长辈设置：适老化相关选项（一键锁定、点播自动全屏、退出自动续播、图片尺寸、
     * 底部导航直播入口、恢复默认设置）的<b>唯一入口</b>。
     */
    private void onElderSettings(View view) {
        ElderSettingsActivity.start(requireActivity());
    }

    private void onWall(View view) {
        ConfigDialog.create().wall().show(this);
    }

    private boolean onVodEdit(View view) {
        if (blockedBySiteLock()) return true;
        ConfigDialog.create().vod().edit().show(this);
        return true;
    }

    private boolean onLiveEdit(View view) {
        if (blockedByLiveLock()) return true;
        ConfigDialog.create().live().edit().show(this);
        return true;
    }

    private boolean onWallEdit(View view) {
        ConfigDialog.create().wall().edit().show(this);
        return true;
    }

    private void onVodHistory(View view) {
        HistoryDialog.create().vod().show(this);
    }

    private void onLiveHistory(View view) {
        HistoryDialog.create().live().show(this);
    }

    private void onPlayer(View view) {
        getRoot().change(2);
    }

    private void onDanmaku(View view) {
        getRoot().change(3);
    }

    private void onThemeColor(View view) {
        ThemeDialog.show(this);
    }

    private void onVersion(View view) {
        // 下载中 / 已下载：这次点击是「回到进度」，不要重新发一次检查请求
        if (UpdateState.isDownloading() || UpdateState.isDownloaded()) {
            UpdateProgressDialog.create().show(getParentFragmentManager(), null);
            UpdateCenter.checkBeyondCached(() -> awaitingResult = true);
            return;
        }
        // 用户主动点了才置位：只有「本次点出来的结果」才自动弹窗，
        // 页面重建（切深浅色 / 旋转 / 从后台回来）时不会莫名弹一个更新窗
        awaitingResult = true;
        UpdateCenter.check();
    }

    /**
     * 版本行（R161）：在线更新的唯一入口 + 状态显示位，不新增设置行。
     *
     * <p>六种状态的颜色沿用现有资源：正常 / 可更新 / 下载中 / 已下载 = 主色、
     * 检查中 = white_60、检查失败 = colorError（手机版没有橙/红文字色令牌，
     * 这里直接用主题的 error 语义色，不新建颜色）。</p>
     */
    private void updateVersionRow() {
        if (mBinding == null) return;
        TextView text = mBinding.versionText;
        // 首次调用时把 XML 里声明的文字色记下来：无状态时原样恢复，
        // 避免「只想改点击行为」却顺手把版本号的颜色也改了。
        if (versionDefaultColor == 0) versionDefaultColor = text.getCurrentTextColor();
        int phase = UpdateState.getPhase();
        switch (phase) {
            case UpdateState.PHASE_CHECKING:
                text.setText(R.string.update_checking);
                text.setTextColor(ResUtil.getColor(R.color.white_60));
                break;
            case UpdateState.PHASE_LATEST:
                text.setText(R.string.update_latest_short);
                text.setTextColor(primaryColor());
                break;
            case UpdateState.PHASE_AVAILABLE:
                UpdateInfo available = UpdateState.getInfo();
                text.setText(getString(R.string.update_available_short, available == null ? "" : available.getVersion()));
                text.setTextColor(primaryColor());
                break;
            case UpdateState.PHASE_DOWNLOADING:
                text.setText(getString(R.string.update_downloading_short, UpdateState.getProgress()));
                text.setTextColor(primaryColor());
                break;
            case UpdateState.PHASE_DOWNLOADED:
                text.setText(R.string.update_install_now);
                text.setTextColor(primaryColor());
                break;
            case UpdateState.PHASE_FAILED:
                text.setText(R.string.update_failed_short);
                text.setTextColor(errorColor());
                break;
            default:
                text.setText(BuildConfig.VERSION_NAME);
                text.setTextColor(versionDefaultColor);
                break;
        }
        handleCheckResult(phase);
    }

    /**
     * 检查结束的收尾：有新版本 → 弹窗；失败 → 用正文说明原因；已是最新 → 什么都不弹
     * （行尾已经写着「已是最新」，再弹一次纯打扰）。
     */
    private void handleCheckResult(int phase) {
        if (!awaitingResult) return;
        if (phase == UpdateState.PHASE_CHECKING) return;
        awaitingResult = false;
        if (!isAdded()) return;
        if (phase == UpdateState.PHASE_AVAILABLE) {
            UpdateDialog.create().show(getParentFragmentManager(), null);
        } else if (phase == UpdateState.PHASE_FAILED && !UpdateState.getError().isEmpty()) {
            Notify.show(UpdateState.getError());
        }
    }

    /** 主色：手机版是动态取色主题，只能运行时从主题属性取，不能写死色值。 */
    private int primaryColor() {
        return MaterialColors.getColor(mBinding.getRoot(), androidx.appcompat.R.attr.colorPrimary);
    }

    private int errorColor() {
        // ⛔ 不能用 com.google.android.material.R.attr.colorError：material 1.14.0 的 R.txt 里没有该 attr
        //    （编译报「找不到符号」）。colorError 由 appcompat 声明，与上面的 colorPrimary 同源。
        return MaterialColors.getColor(mBinding.getRoot(), androidx.appcompat.R.attr.colorError);
    }

    private void setWallDefault(View view) {
        // 上限跟随内置壁纸数量：写死 4 时新增的壁纸永远轮不到（getWall() 的 clamp 也会把它压回旧值）
        Setting.putWall(Setting.getWall() >= Setting.MAX_WALL ? 1 : Setting.getWall() + 1);
        Setting.putWallType(0);
        ConfigEvent.wall();
    }

    private void setWallRefresh(View view) {
        Setting.putWall(0);
        WallConfig.get().load(getCallback());
    }

    private boolean onWallHistory(View view) {
        HistoryDialog.create().wall().show(this);
        return true;
    }

    private void setIncognito(View view) {
        Setting.putIncognito(!Setting.isIncognito());
        mBinding.incognitoText.setText(Setting.getSwitch(Setting.isIncognito()));
    }

    private void setDoh(View view) {
        // 通用单选弹窗（行列表 + 「使用中」标注），替代系统 setSingleChoiceItems，与主数据源弹窗同构。
        ArrayPickDialog.create().title(R.string.setting_doh).items(getDohList()).select(getDohIndex()).listener(which -> setDoh(VodConfig.get().getDoh().get(which))).show(this);
    }

    private void setDoh(Doh doh) {
        OkHttp.dns().setDoh(doh);
        Setting.putDoh(doh.toString());
        mBinding.dohText.setText(doh.getName());
    }

    private void onCache(View view) {
        // R141 对齐电视端 SettingActivity#onCache：清掉的是全部播放/图片/EPG 缓存，
        // 误触后下次看片要重新缓冲，体感是「变慢了」，与删除历史/收藏同级的不可逆操作，需要二次确认。
        ConfirmDialog.create().message(getString(R.string.setting_cache_confirm)).callback(this::clearCache).show(requireActivity());
    }

    private void clearCache() {
        FileUtil.clearCache(new Callback() {
            @Override
            public void success() {
                setCacheText();
            }
        });
    }

    private void onBackup(View view) {
        PermissionUtil.requestFile(this, allGranted -> BackupManager.backup(new Callback() {
            @Override
            public void success() {
                Notify.show(R.string.backup_success);
            }

            @Override
            public void error() {
                Notify.show(R.string.backup_fail);
            }
        }));
    }

    private void onRestore(View view) {
        PermissionUtil.requestFile(this, allGranted -> RestoreDialog.create().show(requireActivity(), new Callback() {
            @Override
            public void success() {
                Notify.show(R.string.restore_success);
                setOtherText();
                initConfig();
            }

            @Override
            public void error() {
                Notify.show(R.string.restore_fail);
            }
        }));
    }

    private void initConfig() {
        VodConfig.get().init().load(getCallback());
        LiveConfig.get().init().load();
        WallConfig.get().init().load();
    }

    @Subscribe(threadMode = ThreadMode.MAIN)
    public void onConfigEvent(ConfigEvent event) {
        if (event.type() != ConfigEvent.Type.COMMON) return;
        // 锁定后右侧换成「已锁定」提示（对齐电视端 SettingActivity 的口径）；
        // 之前手机端直接显示真实 URL，老人点进去还能改，等于锁定没生效。
        mBinding.vodUrl.setText(ElderLock.isLocked() ? getString(R.string.elder_site_locked_hint) : VodConfig.getDesc());
        mBinding.sourceText.setText(com.fongmi.android.tv.ui.dialog.SourceDialog.getSummary());
        mBinding.liveUrl.setText((ElderLock.isLiveLocked() || ElderLock.isLocked()) ? getString(R.string.elder_live_locked_hint) : LiveConfig.getDisplayDesc());
        mBinding.wallUrl.setText(WallConfig.getDesc());
    }

    @Override
    public void onHiddenChanged(boolean hidden) {
        if (hidden) return;
        setCacheText();
        setElderSettingsText();
    }

    @Override
    public void onResume() {
        super.onResume();
        // 下载跑在前台服务里，回来时状态可能已经变了（下载完 / 失败），重新订阅并同步一次
        UpdateState.addListener(updateListener);
        updateVersionRow();
        // 从长辈设置页返回后同步入口处的锁定状态
        if (mBinding != null) setElderSettingsText();
    }

    @Override
    public void onPause() {
        UpdateState.removeListener(updateListener);
        super.onPause();
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        EventBus.getDefault().unregister(this);
    }
}
