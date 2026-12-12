package com.fongmi.android.tv.utils;

import com.fongmi.android.tv.Product;
import com.github.catvod.utils.Prefers;

/** 「純文字列表」開關：首頁與搜尋結果共用，開啟後影片清單不顯示封面，只列片名。 */
public class TextList {

    private static final String KEY = "vod_text_list";

    public static boolean isOn() {
        return Prefers.getBoolean(KEY, false);
    }

    public static boolean toggle() {
        boolean on = !isOn();
        Prefers.put(KEY, on);
        return on;
    }

    /** 目前模式下一行放幾個項目。 */
    public static int column() {
        return isOn() ? Product.TEXT_COLUMN : Product.getColumn();
    }
}
