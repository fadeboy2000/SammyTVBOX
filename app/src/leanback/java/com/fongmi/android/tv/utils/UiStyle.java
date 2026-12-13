package com.fongmi.android.tv.utils;

import android.content.ComponentName;
import android.content.pm.PackageManager;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.R;
import com.github.catvod.utils.Prefers;

/**
 * 電視版介面風格：日式「和紙」（預設）、台灣「夜市」、大陸「宮廷」、昭和「復古電視」、「電影院之夜」、「繪本森林」、
 * 「學習・教室」、「魔法・學院」、「愛情・信箱」、「極簡」。
 *
 * <p>後三種除了配色還會改首頁擺法（{@link com.fongmi.android.tv.ui.custom.HomeDecor}）：
 * 復古電視＝按鈕在右邊控制面板；電影院＝按鈕在左邊售票口＋今日上映大圖；繪本森林＝只換按鈕/分類/海報外觀。
 * 設定值 0~2 跟舊版一樣，舊版存下的設定不受影響。</p>
 *
 * <p>各風格只換主題屬性（顏色、圓角、底圖、標題字體，見 values/attrs_style.xml 與 Theme.App.*），
 * 由 BaseActivity 在 onCreate 前套用；切換後回到前台的頁面會自動重建。</p>
 *
 * <p>⛔ 桌面圖示（activity-alias）<b>不能</b>在 App 開著的時候切換：使用者是從桌面圖示（alias）啟動的，
 * 一停用那個 alias，系統會把整個任務收掉 —— 看起來就是「切換風格就當機」。
 * 所以只記下設定，等使用者離開首頁（{@link #applyLauncher()} 由 HomeActivity 結束時呼叫）才換圖示。</p>
 */
public class UiStyle {

    private static final String KEY = "ui_style";
    public static final int JAPAN = 0;
    public static final int TAIWAN = 1;
    public static final int CHINA = 2;
    public static final int RETRO = 3;
    public static final int CINEMA = 4;
    public static final int FOREST = 5;
    public static final int STUDY = 6;
    public static final int MAGIC = 7;
    public static final int LOVE = 8;
    public static final int MINIMAL = 9;
    private static final int COUNT = 10;
    private static final String[] LAUNCHERS = {"LauncherJapan", "LauncherTaiwan", "LauncherChina", "LauncherRetro", "LauncherCinema", "LauncherForest", "LauncherStudy", "LauncherMagic", "LauncherLove", "LauncherMinimal"};

    public static int get() {
        int value = Prefers.getInt(KEY, JAPAN);
        return value < 0 || value >= COUNT ? JAPAN : value;
    }

    public static void put(int style) {
        Prefers.put(KEY, style);
    }

    public static int next() {
        int value = (get() + 1) % COUNT;
        put(value);
        return value;
    }

    public static int getTheme() {
        return switch (get()) {
            case TAIWAN -> R.style.Theme_App_Taiwan;
            case CHINA -> R.style.Theme_App_China;
            case RETRO -> R.style.Theme_App_Retro;
            case CINEMA -> R.style.Theme_App_Cinema;
            case FOREST -> R.style.Theme_App_Forest;
            case STUDY -> R.style.Theme_App_Study;
            case MAGIC -> R.style.Theme_App_Magic;
            case LOVE -> R.style.Theme_App_Love;
            case MINIMAL -> R.style.Theme_App_Minimal;
            default -> R.style.Theme_App;
        };
    }

    public static String getName() {
        return getName(get());
    }

    /** 全部風格的名字（設定 → 介面風格 清單用）。 */
    public static String[] getNames() {
        String[] names = new String[COUNT];
        for (int i = 0; i < COUNT; i++) names[i] = getName(i);
        return names;
    }

    public static String getName(int style) {
        return ResUtil.getString(switch (style) {
            case TAIWAN -> R.string.ui_style_taiwan;
            case CHINA -> R.string.ui_style_china;
            case RETRO -> R.string.ui_style_retro;
            case CINEMA -> R.string.ui_style_cinema;
            case FOREST -> R.string.ui_style_forest;
            case STUDY -> R.string.ui_style_study;
            case MAGIC -> R.string.ui_style_magic;
            case LOVE -> R.string.ui_style_love;
            case MINIMAL -> R.string.ui_style_minimal;
            default -> R.string.ui_style_japan;
        });
    }

    public static boolean is(int style) {
        return get() == style;
    }

    /** 桌面圖示／橫幅跟著風格換：十個 activity-alias 只啟用目前風格那一個。只在離開 App 時呼叫。 */
    /** true＝桌面圖示固定不變（首頁捷徑永遠按得開）；false＝跟著風格換。 */
    private static final boolean FIXED_ICON = true;

    public static void applyLauncher() {
        try {
            PackageManager pm = App.get().getPackageManager();
            // 2026-12-13 Mina 的小米盒子：首頁那一排的捷徑綁在某一個圖示（activity-alias）上，
            // 換風格時把那個圖示停用，捷徑就變成按不下去的舊圖示。所以桌面圖示固定用第一個（紅色「肥」），不再跟風格換。
            int current = FIXED_ICON ? JAPAN : get();
            // 先啟用新的，再停用舊的，避免中間出現「沒有任何桌面入口」
            setLauncher(pm, current, true);
            for (int i = 0; i < LAUNCHERS.length; i++) if (i != current) setLauncher(pm, i, false);
        } catch (Throwable ignored) {
        }
    }

    private static void setLauncher(PackageManager pm, int index, boolean enabled) {
        ComponentName name = new ComponentName(App.get().getPackageName(), "com.fongmi.android.tv." + LAUNCHERS[index]);
        int state = enabled ? PackageManager.COMPONENT_ENABLED_STATE_ENABLED : PackageManager.COMPONENT_ENABLED_STATE_DISABLED;
        int current = pm.getComponentEnabledSetting(name);
        boolean on = current == PackageManager.COMPONENT_ENABLED_STATE_ENABLED || (current == PackageManager.COMPONENT_ENABLED_STATE_DEFAULT && index == JAPAN);
        if (on == enabled) return;
        pm.setComponentEnabledSetting(name, state, PackageManager.DONT_KILL_APP);
    }
}
