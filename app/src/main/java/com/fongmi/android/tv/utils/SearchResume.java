package com.fongmi.android.tv.utils;

import android.os.Process;

import com.github.catvod.utils.Prefers;

/**
 * 搜尋到一半程式被關掉，重開後接著搜（Mina 2026-12-24：黑畫面幾秒後跳回還沒輸入片名的搜尋頁）。
 *
 * <p>結果頁在最前面時程式突然沒了，系統來不及保存這一頁，只會把底下的搜尋頁重建回來。這裡在搜尋開始時記下片名，
 * 使用者自己離開結果頁就清掉；搜尋頁被系統重建、又發現上一個程序留下的片名 ⇒ 自動重新搜尋。</p>
 */
public final class SearchResume {

    private static final String KEY = "search_resume";
    /** 接著搜以後在這段時間內又被關掉：不再自動搜，只把片名填回去，避免一直循環。 */
    private static final long LOOP = 10 * 60 * 1000L;

    private SearchResume() {
    }

    /** 開始搜尋（結果頁打開）。 */
    public static void begin(String keyword) {
        if (keyword != null && !keyword.isEmpty()) Prefers.put(KEY, Process.myPid() + "|" + keyword);
    }

    /** 使用者自己離開結果頁。 */
    public static void end() {
        Prefers.remove(KEY);
    }

    /** @return 上一個程序搜到一半的片名；沒有就回傳空字串。只回傳一次。 */
    public static String take() {
        String value = Prefers.getString(KEY);
        int index = value.indexOf('|');
        if (index < 0 || value.substring(0, index).equals(String.valueOf(Process.myPid()))) return "";
        Prefers.remove(KEY);
        return value.substring(index + 1);
    }

    /** 可不可以自動重新搜尋：剛剛才自動搜過又被關掉就不要。 */
    public static boolean allowAuto() {
        long now = System.currentTimeMillis();
        long last = Prefers.getLong(KEY + "_time");
        Prefers.put(KEY + "_time", now);
        return now - last > LOOP || now < last;
    }
}
