package com.fongmi.android.tv.utils;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.R;
import com.fongmi.android.tv.api.config.VodConfig;
import com.fongmi.android.tv.impl.Callback;

import java.util.function.BooleanSupplier;

/**
 * 等資料來源載入好再做事（Mina 2026-12-14）。
 *
 * <p>程式被站點關掉後系統會把搜尋頁直接重建，這時配置還沒載入 ⇒ 以前立刻顯示「未配置資料來源」
 * 並跳回首頁。現在先等：配置正在下載就等它；1.5 秒後還沒人在下載就自己觸發一次；最多等 40 秒。</p>
 */
public final class ConfigWait {

    private static final long STEP = 500;
    private static final long MAX = 40_000;

    private ConfigWait() {
    }

    public static boolean isReady() {
        return !VodConfig.get().getRawSites().isEmpty();
    }

    /**
     * @param alive  頁面是否還在（關掉就停止等待）
     * @param ready  配置好了
     * @param failed 等太久仍沒有配置
     */
    public static void whenReady(BooleanSupplier alive, Runnable ready, Runnable failed) {
        if (isReady()) {
            ready.run();
            return;
        }
        Notify.show(R.string.search_wait_config);
        poll(alive, ready, failed, 0, false);
    }

    private static void poll(BooleanSupplier alive, Runnable ready, Runnable failed, long waited, boolean kicked) {
        App.post(() -> {
            if (!alive.getAsBoolean()) return;
            if (isReady()) {
                ready.run();
                return;
            }
            long next = waited + STEP;
            if (next >= MAX) {
                failed.run();
                return;
            }
            boolean kick = kicked;
            if (!kicked && next >= 1500 && !VodConfig.get().isLoading()) {
                kick = true;
                VodConfig.get().init().load(new Callback());
            }
            poll(alive, ready, failed, next, kick);
        }, STEP);
    }
}
