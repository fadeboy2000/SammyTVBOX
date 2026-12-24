package com.fongmi.android.tv.utils;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.google.common.util.concurrent.FutureCallback;
import com.google.common.util.concurrent.ListeningExecutorService;
import com.google.common.util.concurrent.MoreExecutors;

import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

public class Task {

    private static final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor();
    private static final ListeningExecutorService executor = MoreExecutors.listeningDecorator(new ElasticPool(5, 31, scheduler));
    private static final ListeningExecutorService largeExecutor = MoreExecutors.listeningDecorator(new ElasticPool(20, 32, scheduler));
    /** 載入倉口／直播設定專用：不和站點的工作排隊，站點卡住時也一定能換倉口。 */
    private static final ListeningExecutorService configExecutor = MoreExecutors.listeningDecorator(Executors.newCachedThreadPool());
    private static final ListeningExecutorService serialExecutor = MoreExecutors.listeningDecorator(Executors.newSingleThreadExecutor());
    /**
     * 前景播放專用（b102，複審）：切台取播放網址不再和直播清單、節目表等背景工作搶同一個 5 條執行緒的池；
     * 以前排隊時間也算進 10 秒逾時，切台可能只剩 2 秒可用。
     */
    private static final ListeningExecutorService playbackExecutor = MoreExecutors.listeningDecorator(new ElasticPool(2, 8, scheduler));

    public static ListeningExecutorService playbackExecutor() {
        return playbackExecutor;
    }

    public static ListeningExecutorService executor() {
        return executor;
    }

    public static ListeningExecutorService largeExecutor() {
        return largeExecutor;
    }

    public static ScheduledExecutorService scheduler() {
        return scheduler;
    }

    public static Future<?> submit(Runnable task) {
        return executor.submit(task);
    }

    public static Future<?> submitConfig(Runnable task) {
        return configExecutor.submit(task);
    }

    public static Future<?> submitLarge(Runnable task) {
        return largeExecutor.submit(task);
    }

    public static void execute(Runnable task) {
        executor.execute(guard(task));
    }

    /**
     * 背景工作出錯不讓執行緒死掉（issue 13／b116 閃退）：execute 丟出的例外會讓那條執行緒結束、
     * 執行緒池再開一條補上；執行緒已經很多時補不上就整個 App 閃退（pthread_create failed）。
     */
    private static Runnable guard(Runnable task) {
        return () -> {
            try {
                task.run();
            } catch (Throwable e) {
                android.util.Log.e("Task", "background task failed", e);
            }
        };
    }

    public static void executeSerial(Runnable task) {
        serialExecutor.execute(task);
    }

    public static void schedule(Runnable task, long delay, TimeUnit unit) {
        scheduler.schedule(task, delay, unit);
    }

    public static <T> FutureCallback<T> callback(Consumer<T> onSuccess) {
        return callback(onSuccess, null);
    }

    public static <T> FutureCallback<T> callback(Consumer<T> onSuccess, @Nullable Consumer<Throwable> onFailure) {
        return new FutureCallback<>() {
            @Override
            public void onSuccess(T result) {
                onSuccess.accept(result);
            }

            @Override
            public void onFailure(@NonNull Throwable error) {
                if (onFailure != null) onFailure.accept(error);
            }
        };
    }
}
