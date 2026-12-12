package com.fongmi.android.tv.utils;

import android.provider.Settings;

import com.fongmi.android.tv.App;

/**
 * 开机身份（R171）：只回答「这条开机证据是否属于<b>同一次</b>开机」。
 *
 * <p><b>为什么需要它</b>：QUICKBOOT / 开机广播这两类证据原先靠「90 秒 / 10 分钟有效期」判断，
 * 而有效期是时间猜测 —— 慢机型（TCL 实测进程开机后 5 分 19 秒才起）会漏，放宽又会把
 * 「开机很久之后的普通启动」误判成开机。{@link Settings.Global#BOOT_COUNT} 每次开机 +1，
 * 用它校验「证据打标时的那次开机 == 现在这次开机」，跨重启自动失效，不需要时间。
 *
 * <p><b>⛔ 绝不能拿它替代 {@link BootSession#inBootPhase()}</b>：
 * bootCount 在同一次开机内<b>恒定</b>，开机 8 小时后仍然相等。它只能证明「同一开机」，
 * 不能证明「现在还是开机阶段」。开机阶段的定义仍由 {@code inBootPhase()}（进程启动 uptime ≤ 15 分钟）
 * 负责；两者是「身份校验」与「时间窗」的分工，不能互换。</p>
 *
 * <p><b>读不到时</b>：部分 ROM / 解锁前可能取不到 BOOT_COUNT（返回 -1）。
 * {@link #sameBoot(int)} 此时返回 {@code true} —— 不做额外限制，交由各自的时间窗兜底，
 * 行为与改造前一致。</p>
 */
public final class BootEpoch {

    private BootEpoch() {
    }

    /** 当前开机序号（每次开机 +1）；读不到返回 -1。 */
    public static int count() {
        try {
            return Settings.Global.getInt(App.get().getContentResolver(), Settings.Global.BOOT_COUNT, -1);
        } catch (Throwable t) {
            return -1;
        }
    }

    /**
     * 证据打标时的那次开机，是否就是现在这次。
     *
     * @param evidenceCount 打标时记录的 {@link #count()}；-1 表示当时也没读到
     * @return 同一开机返回 true；读不到任一侧时也返回 true（退回时间窗兜底）
     */
    public static boolean sameBoot(int evidenceCount) {
        int now = count();
        if (now < 0 || evidenceCount < 0) return true;
        return now == evidenceCount;
    }
}
