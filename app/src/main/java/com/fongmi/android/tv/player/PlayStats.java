package com.fongmi.android.tv.player;

import android.os.SystemClock;

/**
 * 播放數據（實機壓力測試用）：解碼器名稱、首幀時間、掉幀、聲音中斷、影音時間差。
 *
 * <p>平常 {@link #enabled} 是 false，播放器的回呼直接跳過，不多做任何事。</p>
 */
public final class PlayStats {

    public static volatile boolean enabled;

    public static volatile String decoder = "";
    /** 首幀出現的時間（elapsedRealtime），0 = 還沒有。 */
    public static volatile long firstFrameAt;
    public static volatile int dropped;
    public static volatile int underruns;
    /** EXO：影格平均提早多少毫秒送到畫面（負數 = 來不及）；MPV：聲音與畫面的時間差（毫秒）。沒有數據時是 null。 */
    public static volatile Long avMs;

    /** EXO：到目前為止送到畫面的張數；不知道時是 null。 */
    public static volatile java.util.function.IntSupplier rendered;

    private PlayStats() {
    }

    public static void reset() {
        decoder = "";
        firstFrameAt = 0;
        dropped = 0;
        underruns = 0;
        avMs = null;
        rendered = null;
    }

    public static void firstFrame() {
        if (enabled && firstFrameAt == 0) firstFrameAt = SystemClock.elapsedRealtime();
    }
}
