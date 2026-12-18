package com.fongmi.android.tv.model;

import androidx.annotation.NonNull;

import com.fongmi.android.tv.Constant;
import com.fongmi.android.tv.bean.Result;
import com.fongmi.android.tv.bean.Site;
import com.fongmi.android.tv.utils.Task;
import com.google.common.util.concurrent.FutureCallback;
import com.google.common.util.concurrent.Futures;
import com.google.common.util.concurrent.ListeningExecutorService;
import com.google.common.util.concurrent.MoreExecutors;
import com.google.common.util.concurrent.SettableFuture;

import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Function;

final class ViewModelSearchRunner {

    /**
     * 跨源搜索专用线程池（R128）。
     *
     * <p>⛔ <b>不要改回 {@code Task#largeExecutor()}</b>：那是 20 线程的全局池，
     * {@link #start} 会对每个站源各提交一个请求且无并发上限 ⇒ 站源多时瞬间几十个并发，
     * 把正在播放的视频流带宽打光（现象：换源那一刻播放速率骤降到几十 KB/s）。
     * 搜索是「并发越少越省带宽」的典型场景，6 线程足够在 1~2 秒内搜完常见配置。</p>
     *
     * <p>静态共享而非每 ViewModel 一个：详情页 ViewModel 生命周期短，频繁建池开销大；
     * 同时最多一两个页面在搜索，不会互相饿死。</p>
     */
    private static final ListeningExecutorService SEARCH_POOL = MoreExecutors.listeningDecorator(Executors.newFixedThreadPool(6));

    /**
     * b103：一輪搜尋裡，站點最晚要在送出後這麼久「開始跑」，超過就略過（算逾時）。
     *
     * <p>b102 把 30 秒改成「開始跑才計時」，但沒有整輪上限：站點一多（100+ 站、6 條執行緒），
     * 一輪搜尋會連跑好幾分鐘、每個站點（包括會讓程式整個關掉的）都真的被執行，
     * 點進影片後背景還在搜、搶詳情頁換源的執行緒。電視盒記憶體小，就是「搜尋到一半黑畫面、跳回搜尋頁」。
     * 現在：開始跑的站點仍各有完整 30 秒；但送出 30 秒後還沒輪到的就不跑了，整輪最長約 60 秒。</p>
     */
    private static final long START_WINDOW = Constant.TIMEOUT_SEARCH;

    private final List<Future<?>> futures;
    private final AtomicInteger epoch;

    ViewModelSearchRunner() {
        futures = new CopyOnWriteArrayList<>();
        epoch = new AtomicInteger(0);
    }

    /**
     * 发起一轮跨源搜索。
     *
     * @param onResult 单个站源的结果（只在<b>成功且非空</b>时回调，按到达顺序）
     * @param onDone   <b>本轮到齐</b>的回调：所有站源都到达终态（成功 / 异常 / 30 秒超时）后回调一次；
     *                 传 null 表示调用方不需要结算信号。R171 新增，见 {@code VodDataSource#searchContent}。
     */
    void start(List<Site> sites, Function<Site, Callable<Result>> taskFactory, Consumer<Result> onResult, Runnable onDone) {
        int current = nextEpoch();
        cancelFutures();
        if (sites.isEmpty()) {
            if (onDone != null) onDone.run();
            return;
        }
        AtomicInteger remaining = new AtomicInteger(sites.size());
        long startBy = android.os.SystemClock.elapsedRealtime() + START_WINDOW;
        sites.forEach(site -> execute(taskFactory.apply(site), current, onResult, remaining, onDone, startBy));
    }

    void stop() {
        nextEpoch();
        cancelFutures();
    }

    private int nextEpoch() {
        return epoch.incrementAndGet();
    }

    private void cancelFutures() {
        futures.forEach(future -> future.cancel(true));
        futures.clear();
    }

    /**
     * 单个站源：<b>无论成败都算一次终态</b>。
     *
     * <p>⛔ 旧写法只处理 {@code onSuccess}（{@code Task.callback(onSuccess)} 的 onFailure 传 null），
     * 于是「请求异常 / 30 秒超时」的站源<b>永远不会回报</b> —— 这正是「必须靠定时器猜搜完没有」的根因。
     * 现在失败也计入 {@code remaining}：到 0 就是「真的所有人都说过了」。</p>
     */
    private void execute(Callable<Result> callable, int current, Consumer<Result> onResult,
                         AtomicInteger remaining, Runnable onDone, long startBy) {
        // b102（複審）：30 秒改成「這站真的開始跑」才起算。以前提交當下就計時，6 條執行緒排不到的站
        //       還沒開始就逾時，結果被漏掉。
        SettableFuture<Result> future = SettableFuture.create();
        AtomicReference<Future<?>> task = new AtomicReference<>();
        task.set(SEARCH_POOL.submit(() -> {
            if (future.isDone()) return;
            if (epoch.get() != current || android.os.SystemClock.elapsedRealtime() > startBy) {
                future.setException(new TimeoutException("search not started in time"));
                return;
            }
            ScheduledFuture<?> timer = Task.scheduler().schedule(() -> {
                if (future.setException(new TimeoutException("search timeout"))) {
                    Future<?> running = task.get();
                    if (running != null) running.cancel(true);
                }
            }, Constant.TIMEOUT_SEARCH, TimeUnit.MILLISECONDS);
            try {
                future.set(callable.call());
            } catch (Throwable e) {
                future.setException(e);
            } finally {
                timer.cancel(false);
            }
        }));
        futures.add(task.get());
        futures.add(future);
        Futures.addCallback(future, new FutureCallback<>() {
            @Override
            public void onSuccess(Result result) {
                if (epoch.get() != current) return;
                if (result != null && onResult != null) onResult.accept(result);
                finish();
            }

            @Override
            public void onFailure(@NonNull Throwable error) {
                // 取消（换了一轮搜索 / 页面关闭）不算「这轮到齐」：epoch 已变，直接丢掉。
                if (epoch.get() != current) return;
                finish();
            }

            private void finish() {
                if (remaining.decrementAndGet() == 0 && onDone != null) onDone.run();
            }
        }, MoreExecutors.directExecutor());
    }
}
