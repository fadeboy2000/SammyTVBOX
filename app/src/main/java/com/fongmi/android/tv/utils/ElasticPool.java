package com.fongmi.android.tv.utils;

import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 平常固定幾條執行緒，全部被卡住時才暫時加開的執行緒池（2026-12-24 壓力測試）。
 *
 * <p>站點程式卡在自己的原生／Python 程式裡時，逾時取消也叫不醒那條執行緒。以前池子固定 5 條，
 * 卡住 5 次之後，換倉口、首頁、搜尋都只能排隊等，畫面看起來就是「怎麼按都沒反應」，要重開程式才會好。
 * 現在有工作在排隊、而且 3 秒內沒有任何一件做完，就加開 2 條；排隊清空後縮回原本的數量。</p>
 */
final class ElasticPool extends ThreadPoolExecutor {

    private static final long CHECK = 3;
    private static final int STEP = 2;

    private final ScheduledExecutorService scheduler;
    private final AtomicBoolean checking = new AtomicBoolean();
    private final int base;
    private final int limit;

    ElasticPool(int base, int limit, ScheduledExecutorService scheduler) {
        super(base, limit, 30, TimeUnit.SECONDS, new LinkedBlockingQueue<>());
        this.base = base;
        this.limit = limit;
        this.scheduler = scheduler;
    }

    @Override
    public void execute(Runnable command) {
        super.execute(command);
        if (!getQueue().isEmpty()) watch();
    }

    private void watch() {
        if (!checking.compareAndSet(false, true)) return;
        long done = getCompletedTaskCount();
        scheduler.schedule(() -> check(done), CHECK, TimeUnit.SECONDS);
    }

    private void check(long done) {
        checking.set(false);
        if (getQueue().isEmpty()) {
            if (getCorePoolSize() > base) setCorePoolSize(base);
            return;
        }
        // 已經卡住的執行緒比基本數量多時，從實際忙碌的數量往上加；只從基本數量慢慢加的話，
        // 每次都要等十幾秒才真的多出一條（2026-12-24 反覆測試：打開影片一直轉圈）
        int size = Math.max(getCorePoolSize(), getActiveCount());
        if (getCompletedTaskCount() == done && size < limit) {
            android.util.Log.w("ElasticPool", "all " + size + " threads busy, queue=" + getQueue().size());
            setCorePoolSize(Math.min(limit, size + STEP));
        }
        watch();
    }
}
