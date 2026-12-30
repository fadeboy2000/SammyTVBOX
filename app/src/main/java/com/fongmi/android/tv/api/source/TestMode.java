package com.fongmi.android.tv.api.source;

/** 有沒有自動測試在跑（站點連線測試、實機壓力測試）：背景檢查、自動換倉口、自動更新都要先讓開。 */
public final class TestMode {

    private TestMode() {
    }

    public static boolean isRunning() {
        return SelfTest.isRunning() || DeviceStress.isRunning();
    }

    /** 測試中，或剛結束不久（站點還可能跳視窗）。 */
    public static boolean isActive() {
        return SelfTest.isActive() || DeviceStress.isRunning();
    }
}
