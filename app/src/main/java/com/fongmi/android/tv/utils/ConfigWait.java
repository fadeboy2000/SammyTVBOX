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
        // 先用本機存的上一份配置（2026-12-24 反覆測試：倉口下載太慢，等滿 40 秒後又被送回空白搜尋頁），
        // 再到背景比對線上內容。已經有人在下載就只等它，不要兩邊同時改寫配置。
        boolean busy = VodConfig.get().isLoading();
        if (busy) poll(alive, ready, failed, 0, false);
        else Task.execute(() -> {
            boolean cached = false;
            try {
                cached = VodConfig.get().loadFromCache();
            } catch (Throwable e) {
                e.printStackTrace();
            }
            boolean ok = cached;
            App.post(() -> {
                if (ok) {
                    if (!VodConfig.get().isLoading()) VodConfig.get().quietNext().init().load(new Callback());
                    if (alive.getAsBoolean()) ready.run();
                } else {
                    poll(alive, ready, failed, 0, false);
                }
            });
        });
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
