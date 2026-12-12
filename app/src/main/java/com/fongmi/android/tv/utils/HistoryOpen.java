package com.fongmi.android.tv.utils;

import com.fongmi.android.tv.R;
import com.fongmi.android.tv.api.config.VodConfig;
import com.fongmi.android.tv.bean.Config;
import com.fongmi.android.tv.bean.History;
import com.fongmi.android.tv.impl.Callback;

/**
 * 打開一筆觀看紀錄。紀錄列表會顯示所有倉口的紀錄（{@link History#get()}）：
 * <ul>
 *   <li>目前倉口的紀錄 → 直接播放（原本的行為）。</li>
 *   <li>其他倉口的紀錄 → 先切回那個倉口（與「收藏」點其他倉口的做法相同），載入成功再播放，接續原本的集數與進度。</li>
 *   <li>那個倉口已經不在或載入失敗 → 改成搜尋同名影片。</li>
 * </ul>
 */
public final class HistoryOpen {

    private HistoryOpen() {
    }

    public static void open(History item, Runnable play, Runnable search) {
        int cid = item.getCid();
        if (cid == 0 || cid == VodConfig.getCid()) {
            play.run();
            return;
        }
        Config config = Config.find(cid);
        if (config == null || config.isEmpty()) {
            search.run();
            return;
        }
        Notify.show(R.string.history_switch_depot);
        VodConfig.load(config, new Callback() {
            @Override
            public void success() {
                play.run();
            }

            @Override
            public void error(String msg) {
                search.run();
            }
        });
    }
}
