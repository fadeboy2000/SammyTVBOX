package com.fongmi.android.tv.utils;

import android.content.ComponentName;
import android.content.pm.PackageManager;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.R;
import com.github.catvod.utils.Prefers;

/**
 * 電視版介面風格：A 明亮清爽（預設）、B 影院深色、C 長輩大字。
 *
 * <p>各風格只換主題裡的 ag_* 顏色屬性（見 values/attrs_style.xml 與 Theme.App.*），
 * 由 BaseActivity 在 onCreate 前套用；切換後回到前台的頁面會自動重建。</p>
 */
public class UiStyle {

    private static final String KEY = "ui_style";
    public static final int LIGHT = 0;
    public static final int CINEMA = 1;
    public static final int ELDER = 2;
    private static final int COUNT = 3;

    public static int get() {
        int value = Prefers.getInt(KEY, LIGHT);
        return value < 0 || value >= COUNT ? LIGHT : value;
    }

    public static void put(int style) {
        Prefers.put(KEY, style);
    }

    public static int next() {
        int value = (get() + 1) % COUNT;
        put(value);
        applyLauncher();
        return value;
    }

    /** 桌面圖示／橫幅跟著風格換：三個 activity-alias 只啟用目前風格那一個。 */
    private static final String[] LAUNCHERS = {"LauncherLight", "LauncherCinema", "LauncherElder"};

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
        if (pm.getComponentEnabledSetting(name) == state) return;
        pm.setComponentEnabledSetting(name, state, PackageManager.DONT_KILL_APP);
    }

    public static int getTheme() {
        return switch (get()) {
            case CINEMA -> R.style.Theme_App_Cinema;
            case ELDER -> R.style.Theme_App_Elder;
            default -> R.style.Theme_App;
        };
    }

    public static String getName() {
        return ResUtil.getString(switch (get()) {
            case CINEMA -> R.string.ui_style_cinema;
            case ELDER -> R.string.ui_style_elder;
            default -> R.string.ui_style_light;
        });
    }
}
