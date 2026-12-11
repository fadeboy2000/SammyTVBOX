package com.fongmi.android.tv.utils;

import android.content.ComponentName;
import android.content.pm.PackageManager;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.R;
import com.github.catvod.utils.Prefers;

/**
 * 電視版介面風格：日式「和紙」（預設）、台灣「夜市」、大陸「宮廷」。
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
    private static final int COUNT = 3;
    private static final String[] LAUNCHERS = {"LauncherJapan", "LauncherTaiwan", "LauncherChina"};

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
            default -> R.style.Theme_App;
        };
    }

    public static String getName() {
        return ResUtil.getString(switch (get()) {
            case TAIWAN -> R.string.ui_style_taiwan;
            case CHINA -> R.string.ui_style_china;
            default -> R.string.ui_style_japan;
        });
    }

    /** 桌面圖示／橫幅跟著風格換：三個 activity-alias 只啟用目前風格那一個。只在離開 App 時呼叫。 */
    public static void applyLauncher() {
        try {
            PackageManager pm = App.get().getPackageManager();
            int current = get();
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
