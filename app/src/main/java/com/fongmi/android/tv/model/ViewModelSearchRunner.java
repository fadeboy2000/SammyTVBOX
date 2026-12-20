package com.fongmi.android.tv.model;

import androidx.annotation.NonNull;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.Constant;
import com.fongmi.android.tv.bean.Result;
import com.fongmi.android.tv.bean.Site;
import com.fongmi.android.tv.utils.Task;
import com.google.common.util.concurrent.FutureCallback;
import com.google.common.util.concurrent.Futures;
import com.google.common.util.concurrent.MoreExecutors;
import com.google.common.util.concurrent.SettableFuture;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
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
    private static final int THREADS = 6;

    /**
     * b104（issue 13 第 4 項）：不理會中斷、超過 30 秒還不退出的站點，最多額外補幾條執行緒。
     * 卡住的執行緒會一直佔著池子；以前 6 條全卡住時，同一輪排隊的站點和下一輪搜尋都輪不到。
     * 補位有上限（不會無限增開），卡住的站點真的退出後就收回。
     */
    private static final int MAX_EXTRA = 12;

    private static final ThreadPoolExecutor SEARCH_POOL = new ThreadPoolExecutor(THREADS, THREADS, 30, TimeUnit.SECONDS, new LinkedBlockingQueue<>());
    private static int extra;

    private static synchronized boolean borrow() {
        if (extra >= MAX_EXTRA) return false;
        extra++;
        SEARCH_POOL.setMaximumPoolSize(THREADS + extra);
        SEARCH_POOL.setCorePoolSize(THREADS + extra);
        return true;
    }

    private static synchronized void giveBack() {
        if (extra <= 0) return;
        extra--;
        SEARCH_POOL.setCorePoolSize(THREADS + extra);
        SEARCH_POOL.setMaximumPoolSize(THREADS + extra);
    }

    /**
     * b103：一輪搜尋裡，站點最晚要在送出後這麼久「開始跑」，超過就略過（算逾時）。
     *
     * <p>b102 把 30 秒改成「開始跑才計時」，但沒有整輪上限：站點一多（100+ 站、6 條執行緒），
     * 一輪搜尋會連跑好幾分鐘、每個站點（包括會讓程式整個關掉的）都真的被執行，
     * 點進影片後背景還在搜、搶詳情頁換源的執行緒。電視盒記憶體小，就是「搜尋到一半黑畫面、跳回搜尋頁」。
     * 現在：開始跑的站點仍各有完整 30 秒；但送出 30 秒後還沒輪到的就不跑了，整輪最長約 60 秒。</p>
     *
     * <p>b104：這個期限改由獨立排程器在送出後 30 秒主動結算（以前要等到取得執行緒才檢查，
     * 執行緒全卡住時永遠檢查不到）；另有整輪 60 秒的總結算，保證每輪都會收尾一次。</p>
     */
    private static final long START_WINDOW = Constant.TIMEOUT_SEARCH;
    private static final long ROUND_LIMIT = START_WINDOW + Constant.TIMEOUT_SEARCH;

    /**
     * b106（Mina：站點很多時 60 秒根本搜不完）：搜尋頁改用「完整模式」—— 每個站點都會輪到，沒有整輪上限。
     * 不會卡住靠三件事：開始跑的站點各 30 秒逾時；不退出的執行緒有上限地補位；
     * 萬一連補位都用完、這麼久都沒有任何站點開始或結束（{@link #STALL}），剩下的才一次略過。
     */
    private static final long STALL = Constant.TIMEOUT_SEARCH + 15_000;

    /** 搜尋進度：已結束幾站／共幾站／幾站有結果；finished = 這輪全部結束。在主執行緒回呼。 */
    interface Progress {
        void onProgress(int done, int total, int hits, boolean finished);
    }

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
        start(sites, taskFactory, onResult, onDone, null, false);
    }

    /**
     * @param progress 進度回呼（可為 null）
     * @param full     true = 完整模式（搜尋頁）：所有站點都會跑到，沒有 30 秒開始期限與 60 秒整輪上限；
     *                 false = 詳情頁換站點等要快速結論的地方，維持 60 秒內結算
     */
    void start(List<Site> sites, Function<Site, Callable<Result>> taskFactory, Consumer<Result> onResult, Runnable onDone, Progress progress, boolean full) {
        int current = nextEpoch();
        cancelFutures();
        int total = sites.size();
        if (sites.isEmpty()) {
            if (onDone != null) post(current, onDone);
            if (progress != null) post(current, () -> progress.onProgress(0, 0, 0, true));
            return;
        }
        AtomicInteger remaining = new AtomicInteger(total);
        AtomicInteger hits = new AtomicInteger();
        AtomicBoolean done = new AtomicBoolean(false);
        AtomicLong active = new AtomicLong(System.currentTimeMillis());
        AtomicReference<Future<?>> watchdog = new AtomicReference<>();
        Runnable touch = () -> active.set(System.currentTimeMillis());
        Runnable finish = () -> {
            touch.run();
            int left = remaining.decrementAndGet();
            boolean last = left == 0 && done.compareAndSet(false, true);
            if (progress != null) {
                int finished = total - Math.max(0, left);
                int found = hits.get();
                post(current, () -> progress.onProgress(finished, total, found, last));
            }
            // 整輪只結算一次；結算回主執行緒前再核對輪次，換了一輪就丟掉
            if (last) {
                Future<?> dog = watchdog.get();
                if (dog != null) dog.cancel(false);
                if (onDone != null) post(current, onDone);
                // issue 13 P2：整輪結束就放掉工作紀錄（每站 2~3 個 Future 與結果），不必等下一輪或離開頁面
                if (epoch.get() == current) futures.clear();
            }
        };
        Consumer<Result> counted = result -> {
            if (result != null && result.getList() != null && !result.getList().isEmpty()) hits.incrementAndGet();
        };
        List<SettableFuture<Result>> round = new ArrayList<>();
        // 初始進度要在派工前送出：以前派工後才送，單站很快完成時畫面會先顯示 1/1 再退回 0/1（issue 13 P2）
        if (progress != null) post(current, () -> progress.onProgress(0, total, 0, false));
        sites.forEach(site -> round.add(execute(taskFactory.apply(site), current, onResult, counted, finish, touch, full)));
        if (full) {
            // 完整模式的保險：補位用完、長時間沒有任何站點開始或結束時，把剩下的一次略過，這輪照樣收尾
            ScheduledFuture<?> dog = Task.scheduler().scheduleWithFixedDelay(() -> {
                if (remaining.get() <= 0 || System.currentTimeMillis() - active.get() < STALL) return;
                for (SettableFuture<Result> future : round) future.setException(new TimeoutException("search stalled"));
            }, 5, 5, TimeUnit.SECONDS);
            watchdog.set(dog);
            // 站點在排程器建好前就全部結束：finish 拿不到 dog，這裡補取消，不留定期檢查
            if (done.get()) dog.cancel(false);
            else futures.add(dog);
        } else {
            // 整輪總時限：不管站點有沒有回應中斷，60 秒時把還沒結束的全部算逾時，這輪一定會收尾
            futures.add(Task.scheduler().schedule(() -> {
                for (SettableFuture<Result> future : round) future.setException(new TimeoutException("search round limit"));
            }, ROUND_LIMIT, TimeUnit.MILLISECONDS));
        }
    }

    /** 回主執行緒前再核對一次輪次：排在主執行緒佇列裡的舊結果不會蓋到新一輪的畫面。 */
    private void post(int current, Runnable action) {
        App.post(() -> {
            if (epoch.get() == current) action.run();
        });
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
     *
     * <p>b104：三道期限都由排程器主動觸發，不依賴搜尋執行緒：送出 30 秒還沒開始 → 略過（佇列裡的工作取消）；
     * 開始後 30 秒 → 逾時並中斷，執行緒不退出就補一條（有上限）；整輪 60 秒 → 全部結算（見 {@link #start}）。</p>
     */
    private SettableFuture<Result> execute(Callable<Result> callable, int current, Consumer<Result> onResult, Consumer<Result> counted, Runnable finish, Runnable touch, boolean full) {
        SettableFuture<Result> future = SettableFuture.create();
        AtomicBoolean started = new AtomicBoolean(false);
        // 0 = 執行中、1 = 已退出、2 = 逾時仍未退出（已補一條執行緒）
        AtomicInteger state = new AtomicInteger(0);
        AtomicReference<Future<?>> task = new AtomicReference<>();
        Runnable job = () -> {
            if (future.isDone() || epoch.get() != current || !started.compareAndSet(false, true)) return;
            touch.run();
            ScheduledFuture<?> timer = Task.scheduler().schedule(() -> {
                // 這輪可能已被取消（換了關鍵字）：照樣中斷並視情況補位，卡住的執行緒不能拖住下一輪
                future.setException(new TimeoutException("search timeout"));
                Future<?> running = task.get();
                if (running != null) running.cancel(true);
                // 中斷後這條執行緒可能還是不退出（站點忽略中斷）：先補一條，讓排隊的站點和下一輪不被卡住
                if (state.get() == 0 && borrow() && !state.compareAndSet(0, 2)) giveBack();
            }, Constant.TIMEOUT_SEARCH, TimeUnit.MILLISECONDS);
            try {
                future.set(callable.call());
            } catch (Throwable e) {
                future.setException(e);
            } finally {
                timer.cancel(false);
                if (state.getAndSet(1) == 2) giveBack();
            }
        };
        task.set(SEARCH_POOL.submit(job));
        futures.add(task.get());
        // 送出 30 秒還沒開始跑：由排程器結算，佇列裡的工作取消（以前要等取得執行緒才檢查）。完整模式不設這個期限。
        if (!full) {
            ScheduledFuture<?> startTimer = Task.scheduler().schedule(() -> {
                if (started.compareAndSet(false, true) && future.setException(new TimeoutException("search not started in time"))) {
                    Future<?> queued = task.get();
                    if (queued != null) queued.cancel(false);
                }
            }, START_WINDOW, TimeUnit.MILLISECONDS);
            futures.add(startTimer);
        }
        futures.add(future);
        Futures.addCallback(future, new FutureCallback<>() {
            @Override
            public void onSuccess(Result result) {
                if (epoch.get() != current) return;
                counted.accept(result);
                if (result != null && onResult != null) post(current, () -> onResult.accept(result));
                finish.run();
            }

            @Override
            public void onFailure(@NonNull Throwable error) {
                // 取消（换了一轮搜索 / 页面关闭）不算「这轮到齐」：epoch 已变，直接丢掉。
                if (epoch.get() != current) return;
                finish.run();
            }
        }, MoreExecutors.directExecutor());
        return future;
    }
}
