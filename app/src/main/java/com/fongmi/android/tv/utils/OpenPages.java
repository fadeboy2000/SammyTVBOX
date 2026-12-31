package com.fongmi.android.tv.utils;

import android.app.Activity;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

/**
 * 目前還活著（還沒被銷毀）的頁面。由 {@code App} 的生命週期回呼更新，只在主執行緒改動。
 *
 * <p>2026-12-30（issue 13）：從別的 App 連續開片，每次都多疊一組首頁＋播放頁，40 部之後留下 24 組，
 * 記憶體多用約 256 MiB。要能知道「是不是已經有一個在」，才能重複使用；實機壓力測試也用它檢查頁面有沒有累積。</p>
 */
public final class OpenPages {

    private static final List<WeakReference<Activity>> pages = new ArrayList<>();

    private OpenPages() {
    }

    public static synchronized void add(Activity activity) {
        pages.add(new WeakReference<>(activity));
    }

    public static synchronized void remove(Activity activity) {
        for (Iterator<WeakReference<Activity>> it = pages.iterator(); it.hasNext(); ) {
            Activity item = it.next().get();
            if (item == null || item == activity) it.remove();
        }
    }

    /** 除了 self 以外，還有幾個同一種、沒有正在結束的頁面。 */
    public static synchronized int count(Class<? extends Activity> type, Activity self) {
        int count = 0;
        for (WeakReference<Activity> page : pages) {
            Activity item = page.get();
            if (item != null && item != self && item.getClass() == type && !item.isFinishing() && !item.isDestroyed()) count++;
        }
        return count;
    }

    /** 還沒銷毀的某一種頁面有幾個（用類別名稱）。 */
    public static synchronized int alive(String simpleName) {
        int count = 0;
        for (WeakReference<Activity> page : pages) {
            Activity item = page.get();
            if (item != null && !item.isDestroyed() && item.getClass().getSimpleName().equals(simpleName)) count++;
        }
        return count;
    }

    public static synchronized int count() {
        int count = 0;
        for (WeakReference<Activity> page : pages) {
            Activity item = page.get();
            if (item != null && !item.isDestroyed()) count++;
        }
        return count;
    }
}
