package com.fongmi.android.tv.utils;

import android.os.Bundle;
import android.os.Parcel;
import android.util.Log;

/**
 * 頁面離開畫面時交給系統保存的狀態不能太大（2026-12-24 壓力測試：手機版從播放頁離開時閃退）。
 *
 * <p>系統上限約 500KB，超過就直接讓程式閃退（TransactionTooLargeException）。集數很多的片子，選集視窗會把
 * 每一頁的集數都放進狀態裡。這份狀態只用來在系統收掉頁面後還原視窗，播放進度另外存在歷史紀錄，
 * 所以太大時整份不存：下次照一般方式打開這一頁。</p>
 */
public final class StateGuard {

    private static final int LIMIT = 200 * 1024;

    private StateGuard() {
    }

    public static void trim(Bundle state) {
        if (state == null || state.isEmpty()) return;
        Parcel parcel = Parcel.obtain();
        int size;
        try {
            parcel.writeBundle(state);
            size = parcel.dataSize();
        } catch (Throwable e) {
            return;
        } finally {
            parcel.recycle();
        }
        if (size <= LIMIT) return;
        Log.w("StateGuard", "drop saved state " + size + " bytes " + state.keySet());
        state.clear();
    }
}
