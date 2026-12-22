package com.fongmi.android.tv.utils;

import com.fongmi.android.tv.Constant;
import com.fongmi.android.tv.R;

import java.util.concurrent.TimeUnit;

/**
 * 播放控制列「片頭」「片尾」按鈕的文字與提示（電視、手機共用）。
 *
 * <p>每一種按法都要有提示：設定成功、清除、不在可設定的範圍、片長還沒讀到。
 * 以前不在範圍內時直接略過，看起來像按鈕壞掉（Mina 2026-12-22）。</p>
 */
public class SkipMark {

    public static String openingLabel(long opening) {
        return label(R.string.play_op, opening);
    }

    public static String endingLabel(long ending) {
        return label(R.string.play_ed, ending);
    }

    private static String label(int name, long time) {
        return time <= 0 ? ResUtil.getString(name) : ResUtil.getString(name) + " " + Util.timeMs(time);
    }

    public static void showOpeningSet(long opening) {
        Notify.show(ResUtil.getString(R.string.play_op_set, Util.timeMs(opening)));
    }

    public static void showEndingSet(long ending) {
        Notify.show(ResUtil.getString(R.string.play_ed_set, Util.timeMs(ending)));
    }

    public static void showOpeningDenied(long duration) {
        showDenied(R.string.play_op_denied, duration);
    }

    public static void showEndingDenied(long duration) {
        showDenied(R.string.play_ed_denied, duration);
    }

    private static void showDenied(int resId, long duration) {
        if (duration <= 0) Notify.show(R.string.play_skip_not_ready);
        else Notify.show(ResUtil.getString(resId, (int) TimeUnit.MILLISECONDS.toMinutes(Constant.getOpEdLimit(duration))));
    }
}
