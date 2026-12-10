package com.fongmi.android.tv.playback.vod;

import androidx.annotation.Nullable;

import com.fongmi.android.tv.bean.Site;

import java.util.List;

public interface VodDataSource {

    void detailContent(String key, String id);

    void playerContent(VodPlayRequest request);

    void preloadContent(VodPlayRequest request);

    /**
     * 跨源搜索：每个站源各回调一次 {@code onResult}，<b>全部站源都到达终态</b>（成功、异常、超时都算）
     * 后回调一次 {@code onDone}。
     *
     * <p>R171：在 {@code onDone} 之前，调用方只能靠一个固定定时器猜「搜完了没有」——
     * 于是「所有源 2 秒就全失败」也要干等 15 秒才报错，而「慢源 18 秒才回」又会在 15 秒先误报
     * 一次「找不到」。完成计数把这两头都修掉了：结算时机由事实决定。</p>
     *
     * @param onDone 结算回调（可能为 null）。**必须**在主线程回调 —— 调用方会直接操作界面。
     */
    void searchContent(List<Site> sites, String keyword, boolean quick, @Nullable Runnable onDone);
}
