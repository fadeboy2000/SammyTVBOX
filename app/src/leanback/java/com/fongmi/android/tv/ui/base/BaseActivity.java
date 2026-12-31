package com.fongmi.android.tv.ui.base;

import static android.view.ViewGroup.LayoutParams.MATCH_PARENT;

import android.content.Intent;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.graphics.Color;
import android.os.Bundle;
import android.os.Looper;
import android.os.SystemClock;
import android.util.DisplayMetrics;
import android.util.Log;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;

import androidx.activity.OnBackPressedCallback;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.fragment.app.FragmentActivity;
import androidx.recyclerview.widget.RecyclerView;
import androidx.viewbinding.ViewBinding;

import com.fongmi.android.tv.R;
import com.fongmi.android.tv.setting.PlayerSetting;
import com.fongmi.android.tv.setting.Setting;
import com.fongmi.android.tv.ui.activity.HomeActivity;
import com.fongmi.android.tv.ui.custom.CustomWallView;
import com.fongmi.android.tv.utils.KeyUtil;
import com.fongmi.android.tv.utils.SoundFx;
import com.fongmi.android.tv.utils.Util;

import org.greenrobot.eventbus.EventBus;
import org.greenrobot.eventbus.Subscribe;
import org.greenrobot.eventbus.ThreadMode;

public abstract class BaseActivity extends AppCompatActivity {

    /**
     * 全局适配的设计宽度（dp）。按宽度等比：density = 实时屏幕宽px ÷ 1920。
     * 16:9 的 4K/1080p 屏幕上 UI 占屏比例恒定；不再使用 AndroidAutoSize 的
     * 进程启动快照 —— 那会在输出模式变化（4K↔1080p、HDMI 重协商、开机直达
     * 时显示管线未就绪）后给出过期的宽度，导致同一台设备两次打开比例不同。
     */
    private static final float DESIGN_WIDTH = 1920f;

    private long lastBackTime;
    /**
     * 首页「连按三次返回键退出」：**相邻两次**按键的最大间隔（超过则重新计数）。
     *
     * <p>2026-10-29（R99）由 2500ms 放宽到 4000ms：老人按遥控器本来就慢，2.5 秒的间隔
     * 常常「第二下还没按下去计数就清零了」，体感就是「连着按返回键根本不退出」。
     * 三次 × 4 秒 = 最长 12 秒的宽容窗口，而误触触发三次连按仍然极不可能。</p>
     */
    private static final long EXIT_TAP_WINDOW = 4000L;
    /** 退出所需连按次数。 */
    private static final int EXIT_TAPS = 3;
    /** 已连按次数。 */
    private int backTaps;
    /** 本页创建时的字号倍率：用于回前台时检测「字号档位是否已变」，变了就重建以应用新倍率。 */
    private float scaleOnCreate = 1f;

    /** 本页创建时的图片尺寸档位：用于回前台时检测「图片尺寸是否已变」，变了就重建以应用新列数。 */
    private int sizeOnCreate;

    /** 本頁建立時的介面風格：回前台時若已切換就重建。 */
    private int styleOnCreate;

    /** 全局焦点监听：电视遥控器导航移动焦点时给出短促滴声反馈（适老化操作反馈音）。 */
    private final ViewTreeObserver.OnGlobalFocusChangeListener focusSoundListener = (oldFocus, newFocus) -> {
        if (oldFocus != null && newFocus != null && oldFocus != newFocus) SoundFx.tick();
    };

    private boolean handedOver;

    protected abstract ViewBinding getBinding();

    /**
     * 頁面被系統回收後重建時，要不要把當時開著的視窗也還原。
     * 播放頁一律不還原：字幕、倍速這些視窗要有播放器才能開，系統只會用空的參數重建它們，一重建程式就關掉。
     */
    protected boolean restoreDialogs() {
        return true;
    }

    /** 多出來的頁面把工作轉交給已經在的那一頁，自己不建立畫面直接結束（首頁用，見 ExternalOpen）。 */
    protected boolean handOver() {
        return false;
    }

    protected boolean isHandedOver() {
        return handedOver;
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        // 介面風格（明亮清爽／影院深色／長輩大字）：必須在 super.onCreate 與 setContentView 之前套用
        styleOnCreate = com.fongmi.android.tv.utils.UiStyle.get();
        setTheme(com.fongmi.android.tv.utils.UiStyle.getTheme());
        super.onCreate(restoreDialogs() ? savedInstanceState : null);
        if (savedInstanceState == null && handOver()) {
            handedOver = true;
            finish();
            return;
        }
        scaleOnCreate = Setting.getFontScale();
        sizeOnCreate = PlayerSetting.getSize();
        setContentView(getBinding().getRoot());
        EventBus.getDefault().register(this);
        initView(savedInstanceState);
        Util.hideSystemUI(this);
        setBackCallback();
        initEvent();
    }

    @Override
    protected void onSaveInstanceState(@androidx.annotation.NonNull Bundle outState) {
        super.onSaveInstanceState(outState);
        com.fongmi.android.tv.utils.StateGuard.trim(outState);
    }

    @Override
    protected void onResume() {
        super.onResume();
        // 字号档位 / 图片尺寸在别处（长辈设置页）切换后，回到前台的页面重建以应用新的全局倍率 / 新列数。
        // 播放页覆写 autoRecreateOnFontChange() / autoRecreateOnSizeChange() 为 false，不重建以免打断播放；
        // 电视首页只覆写 autoRecreateOnSizeChange()（它自己响应 RefreshEvent.SIZE，重建只会白丢焦点与滚动位置），
        // **字号这一项不覆写** —— hackResources 只在 Activity 创建时生效，不重建就换不了倍率。
        // ⛔ 别为了「重建会重载数据源」把 autoRecreateOnFontChange 也改成 false：那个副作用已在
        //    HomeActivity#initView 的暖启动判据里根治（R101/P0，见那边的注释），改这里只会让字号失效。
        boolean scaleChanged = autoRecreateOnFontChange() && Setting.getFontScale() != scaleOnCreate;
        boolean sizeChanged = autoRecreateOnSizeChange() && PlayerSetting.getSize() != sizeOnCreate;
        boolean styleChanged = autoRecreateOnFontChange() && com.fongmi.android.tv.utils.UiStyle.get() != styleOnCreate;
        if (scaleChanged || sizeChanged || styleChanged) {
            styleOnCreate = com.fongmi.android.tv.utils.UiStyle.get();
            scaleOnCreate = Setting.getFontScale();
            sizeOnCreate = PlayerSetting.getSize();
            onBeforeRecreate();
            recreate();
        }
        // 操作反馈音：只在本页前台期间监听焦点移动
        getWindow().getDecorView().getViewTreeObserver().addOnGlobalFocusChangeListener(focusSoundListener);
    }

    @Override
    protected void onPause() {
        getWindow().getDecorView().getViewTreeObserver().removeOnGlobalFocusChangeListener(focusSoundListener);
        super.onPause();
    }

    /**
     * 遥控器「确定」键按下时给一声确认音（适老化操作反馈音）。
     * 子类（如播放页）覆写 dispatchKeyEvent 时会先处理自己的按键再交给本方法。
     */
    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (event.getAction() == KeyEvent.ACTION_DOWN && KeyUtil.isEnterKey(event)) SoundFx.confirm();
        return super.dispatchKeyEvent(event);
    }

    /** 字号档位变化后是否自动重建本页以应用新倍率（默认 true；播放页覆写为 false，避免打断播放）。 */
    protected boolean autoRecreateOnFontChange() {
        return true;
    }

    /**
     * 图片尺寸档位变化后是否自动重建本页以应用新列数（默认 true）。
     *
     * <p>与 {@link #autoRecreateOnFontChange()} 同一机制：图片尺寸在长辈设置页被切换后，
     * 回前台时按需重建。<b>列数</b>（{@code GridLayoutManager} 的 spanCount、
     * {@code SpaceItemDecoration} 的 spanCount、{@code Lists.partition} 的分组长度）由
     * {@code Product#getColumn()}（← {@link PlayerSetting#getSize()}）在 {@code initView} 期定下，
     * 已 inflate 的列表不会自己改列数 —— 所以必须重建。</p>
     *
     * <p>注意<b>封面尺寸</b>（{@code Product#getSpec}）已经不靠重建兜底了：presenter / adapter
     * 改成在每次 {@code onCreateViewHolder} 时按当前档位重算（见 {@code VodPresenter}）。
     * 但「每行几列」变了必须重新 group 数据，重建仍是唯一正确的做法。</p>
     *
     * <p>播放页覆写为 false 以免打断播放；电视首页覆写为 false —— 它自己响应
     * {@code RefreshEvent.SIZE}（重建推荐区与「最近观看」行），再重建一次只会白丢焦点与滚动位置。</p>
     *
     * <p>⚠ 电视首页<b>只</b>覆写本方法，<b>不</b>覆写 {@link #autoRecreateOnFontChange()}：
     * 字号倍率在 {@code hackResources} 里算、只在 Activity 创建时生效，不重建根本换不了。
     * 至于「重建会顺带重载数据源」——那是另一个问题，已在 {@code HomeActivity#initView}
     * 的暖启动判据里根治（R101/P0）。</p>
     */
    protected boolean autoRecreateOnSizeChange() {
        return true;
    }

    /**
     * 重建（字号档位切换触发）之前的钩子。首页用它声明「这是内部重建、不是用户打开软件」，
     * 否则重建出的新实例会被开机直达误判成一次普通启动。
     */
    protected void onBeforeRecreate() {
    }

    @Override
    public void setContentView(View view) {
        super.setContentView(view);
        // 三種介面風格都有自己的底圖（windowBackground = ?attr/ag_window_bg），不再疊壁紙
        if (!customWall() || !USE_WALLPAPER) return;
        ((ViewGroup) findViewById(android.R.id.content)).addView(new CustomWallView(this, null), 0, new ViewGroup.LayoutParams(MATCH_PARENT, MATCH_PARENT));
    }

    protected FragmentActivity getActivity() {
        return this;
    }

    /** 介面風格接管了底圖；要恢復壁紙功能時改成 true。 */
    private static final boolean USE_WALLPAPER = false;

    protected boolean customWall() {
        return true;
    }

    protected void initView(Bundle savedInstanceState) {
    }

    protected void initEvent() {
    }

    /**
     * 2026-11-10 R135 播放器画面「纯黑无框」兜底（点播 / 直播 / 投屏三个播放页共用）。
     *
     * <p>视频用 SurfaceView 渲染时会在窗口上挖一个洞，洞外一圈仍由 View 自己上色：
     * 容器或 PlayerView 上只要残留任何背景（浅色底、深色 chip 面、描边、圆角），
     * 4:3 等非满屏比例下那圈就会露出来，表现为「画面四周多出一个圆角边框」。
     * 更隐蔽的是背景 drawable 若带 &lt;padding&gt;（例如 shape_chip_dark_normal 的 12dp/8dp），
     * 系统会把 padding 灌进 View，画面被整体内缩 —— 于是既能看到框，画面又没铺满。</p>
     *
     * <p>XML 已显式声明 background=@color/black、padding=0dp；这里再做一次代码侧兜底，
     * 保证运行期（含全屏切布局参数、换源复用实例）不会被别处改回去。
     * ⚠ 只清背景/内边距/前景，不动 LayoutParams、不碰焦点环 shape_video_focus_ring。</p>
     */
    protected static void setPlayerSurfaceBlack(View container, View player) {
        for (View view : new View[]{container, player}) {
            if (view == null) continue;
            // 必须换成无 intrinsic padding 的纯色 drawable，再显式清零内边距：
            // 顺序不能反 —— 先设带 padding 的背景会覆盖掉刚设置的 padding。
            view.setBackgroundColor(Color.BLACK);
            view.setPadding(0, 0, 0, 0);
            view.setForeground(null);
        }
        // 同层浮层根（widget / progress）必须保持「无背景」：它们和 player 一样是 match_parent，
        // 一旦被别处塞了背景，就会在画面上方铺满一层底色，只在 SurfaceView 挖洞的位置露出画面。
        if (container instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) container;
            for (int i = 0; i < group.getChildCount(); i++) {
                View child = group.getChildAt(i);
                int id = child.getId();
                if (id == R.id.widget || id == R.id.progress) {
                    child.setBackground(null);
                    child.setPadding(0, 0, 0, 0);
                }
            }
        }
    }

    protected boolean isVisible(View view) {
        return view.getVisibility() == View.VISIBLE;
    }

    protected boolean isGone(View view) {
        return view.getVisibility() == View.GONE;
    }

    protected void notifyItemChanged(RecyclerView view, RecyclerView.Adapter<?> adapter) {
        view.post(() -> adapter.notifyDataSetChanged());
    }

    private void setBackCallback() {
        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                onBackInvoked();
            }
        });
    }

    /**
     * 全局密度自适应（方案 B + 字号档位 + 大屏补偿）：每次取 Resources 时用<b>实时</b>
     * 窗口宽度重算 density，不再依赖 AndroidAutoSize 在进程启动时缓存的屏幕宽度快照。
     *
     * <p>规则：</p>
     * <ul>
     *   <li>density = 当前 widthPixels ÷ 1920 × 字号倍率 × 大屏补偿 —— 输出模式随时变化都跟随；
     *       字号倍率（{@link Setting#getFontScale()}）让 文字/按钮/边框/圆角/间距 等全部 dp/sp
     *       元素等比缩放；大屏补偿（{@link #screenSizeFactor}）解决「同样 1080p、越大的屏幕字越小」
     *       的问题（28 寸以上按物理尺寸放大，系统 dpi 不可靠时自动回退）；</li>
     *   <li>sp 字号保持系统字体缩放比例不变（scaledDensity 按原 ratio 等比换算）；</li>
     *   <li>只在主线程写入（后台线程跳过，沿用上次主线程的值，与 AutoSize 行为一致）；</li>
     *   <li>失败不再静默：打日志，便于以后排查。</li>
     * </ul>
     */
    private Resources hackResources(Resources resources) {
        try {
            if (Looper.myLooper() != Looper.getMainLooper()) return resources;
            DisplayMetrics metrics = resources.getDisplayMetrics();
            float width = metrics.widthPixels;
            if (width <= 0 || metrics.density <= 0) return resources;
            float targetDensity = width / DESIGN_WIDTH * Setting.getFontScale() * screenSizeFactor(metrics);
            if (Math.abs(metrics.density - targetDensity) < 0.001f) return resources;
            float fontRatio = metrics.scaledDensity / metrics.density;
            metrics.density = targetDensity;
            metrics.densityDpi = Math.round(targetDensity * 160);
            metrics.scaledDensity = targetDensity * fontRatio;
        } catch (Exception e) {
            Log.w("ElderScale", "density adapt failed", e);
        }
        return resources;
    }

    /**
     * 28 寸以上电视的屏幕尺寸补偿：按系统上报的 xdpi/ydpi 估算物理对角线（英寸），
     * 以 28 寸为基准（不放大），越大的屏幕放大越多 —— 43 寸≈×1.17、55 寸≈×1.31、
     * 65 寸≈×1.43、75 寸≈×1.54，封顶 ×1.6。
     *
     * <p>系统 dpi 在多数电视/盒子上不可靠（常固定 160dpi，会算出十几寸的离谱对角线），
     * 此时回退 1.0、不做补偿，绝不误放大。</p>
     */
    private float screenSizeFactor(DisplayMetrics metrics) {
        try {
            float xdpi = metrics.xdpi;
            float ydpi = metrics.ydpi;
            if (xdpi <= 0 || ydpi <= 0) return 1f;
            float widthIn = metrics.widthPixels / xdpi;
            float heightIn = metrics.heightPixels / ydpi;
            float diagonal = (float) Math.sqrt(widthIn * widthIn + heightIn * heightIn);
            if (diagonal < 26 || diagonal > 120) return 1f;
            return Math.max(1f, Math.min(1.6f, 1f + (diagonal - 28f) * 0.0115f));
        } catch (Exception e) {
            return 1f;
        }
    }

    @Subscribe(threadMode = ThreadMode.MAIN)
    public void onSubscribe(Object o) {
    }

    @Override
    public Resources getResources() {
        return hackResources(super.getResources());
    }

    @Override
    public void onConfigurationChanged(@NonNull Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        Util.hideSystemUI(this);
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) Util.hideSystemUI(this);
    }

    protected void onBackInvoked() {
        // R171：删掉旧的「2 秒双击退出」—— 唯一 backToHome()=false 的首页已覆写本方法
        // （handleBack 走 3 次连按），那条 confirmExit 分支在现网不可达。
        // 契约：backToHome() 返回 false 的页面必须自行覆写 onBackInvoked。
        // 肥山米看電影：返回鍵一律回「上一頁」（Mina 要求）。只有這一頁已是任務最底層
        // （例如從投屏、推送直接打開）、後面沒有頁面可回時，才回首頁，避免直接跳出 App。
        if (!backToHome()) return;
        if (isTaskRoot()) goHome();
        else finish();
    }

    /**
     * 适老化：非首页按返回键一律回首页，而不是退出应用，
     * 避免老人误按返回键后「不知道跑到哪里去了」。首页返回 false。
     */
    protected boolean backToHome() {
        return true;
    }

    /** 清零「连按退出」计数：离开首页再回来、或走了不计数的分支（启动画面/删除模式）时调用。 */
    protected void resetBackTaps() {
        backTaps = 0;
        lastBackTime = 0L;
    }

    /**
     * 首页连按退出计数。
     *
     * <p>改成「三次」而不是两次，是为了让首页的返回键<b>只有一个含义</b>：
     * 不再需要判断焦点在不在第一行、列表有没有滚动、播放服务在不在跑 ——
     * 那些分支正是过去「按两次不退出、反而后退/回后台」的根源。
     * 相邻两次间隔不超过 {@link #EXIT_TAP_WINDOW}（4 秒）、累计三次才退出，老人误触几乎不可能触发。</p>
     *
     * @return 0 = 达到退出条件；1 = 本轮第一次（调用方需提示一次）；2 = 已提示过（静默）
     */
    protected int countBackTap() {
        // R168：进程内的「4 秒窗口」必须用单调时钟。系统开机校时（NTP）会让墙钟一次跳几秒到几分钟，
        // 窗口判断随之失真：往前跳会把连按清零（退不出去），往回跳会让窗口永不过期（误退）。
        long now = SystemClock.elapsedRealtime();
        if (lastBackTime != 0L && now - lastBackTime > EXIT_TAP_WINDOW) backTaps = 0;
        lastBackTime = now;
        if (++backTaps >= EXIT_TAPS) {
            resetBackTaps();
            return 0;
        }
        return backTaps;
    }


    /**
     * 「非首页按返回」→ 回首页。
     *
     * <p><b>回退标记不再写进 Intent</b>：改为进程内静态标记（{@code HomeActivity.markBackHome()}）。
     * 写进 Intent 时，若首页实例已被系统回收，这次新建的首页会带着该标记成为任务根，
     * AMS 会把这份 Intent 记进任务的 baseIntent，导致之后每一次「重新打开软件」（待机唤醒 / 最近任务恢复）
     * 都被误判成内部回退，开机直达长期失效。</p>
     */
    private void goHome() {
        HomeActivity.markBackHome();
        startActivity(new Intent(this, HomeActivity.class).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP));
        finish();
    }

    @Override
    protected void onDestroy() {
        if (!handedOver) EventBus.getDefault().unregister(this);
        super.onDestroy();
    }
}
