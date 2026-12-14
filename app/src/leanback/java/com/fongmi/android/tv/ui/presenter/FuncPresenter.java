package com.fongmi.android.tv.ui.presenter;

import android.util.DisplayMetrics;
import android.view.LayoutInflater;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.leanback.widget.Presenter;

import com.fongmi.android.tv.bean.Func;
import com.fongmi.android.tv.databinding.AdapterFuncBinding;
import com.fongmi.android.tv.utils.ResUtil;

public class FuncPresenter extends Presenter {

    private final OnClickListener listener;

    public FuncPresenter(OnClickListener listener) {
        this.listener = listener;
    }

    public interface OnClickListener {
        void onItemClick(Func item);
    }

    @NonNull
    @Override
    public Presenter.ViewHolder onCreateViewHolder(@NonNull ViewGroup parent) {
        ViewHolder holder = new ViewHolder(AdapterFuncBinding.inflate(LayoutInflater.from(parent.getContext()), parent, false));
        ViewGroup.LayoutParams lp = holder.binding.getRoot().getLayoutParams();
        // 宽度铺满整行：屏宽 − 左右边距(24×2) − 4×间距(16)，均分 5 个按钮 —— 任何封面/字号档位恒定铺满不溢出。
        // 这里的 dp→px 与下面的 height 一样，取「本页 Resources」的密度：全局 ResUtil 的无参重载走
        // Application 侧 Resources，历史上会被 AndroidAutoSize 覆写成「屏宽/1920」（不含字号档位与
        // 大屏补偿），导致首屏按钮按错误密度算宽度、与行间距不同源（重建一次才恢复）。
        DisplayMetrics metrics = ResUtil.getDisplayMetrics(parent.getContext());
        int spacing = Math.round(16 * metrics.density);
        // ⚠ 2026-10-16 加固：加下限保护 —— 极大字号档位（density 可到数倍）下
        // `屏宽 − 边距 − 4×间距` 理论上可能被压到 0/负，负宽传入 getChildMeasureSpec
        // 属未定义行为（此处虽不抛异常，但会写出非法宽度）；与 Product.getSpec 的
        // `Math.max(1, …)` 同口径，正常档位下与原值完全一致。
        // ⚠ 2026-10-28：屏宽改用 Activity 侧 metrics.widthPixels（与 Product#screenWidth 同源）。
        // 原先用 ResUtil.getScreenWidth()（Application 侧），它在 orientation 判定为竖屏的机型上
        // 返回短边，会把 5 个按钮一起压窄、与封面行错开 —— 详见 Product#screenWidth 的说明。
        lp.width = Math.max(1, (metrics.widthPixels - Math.round(48 * metrics.density) - spacing * 4) / 5);
        // 高度：120dp 语义，用 Activity 密度（随字号档位等比放大），大字档位下图标+文字不溢出
        lp.height = Math.round(120f * metrics.density);
        if (com.fongmi.android.tv.utils.UiStyle.is(com.fongmi.android.tv.utils.UiStyle.FOREST)) {
            // 繪本森林：功能按鈕是樹洞（樹皮色膠囊），字與圖示用奶油色
            holder.binding.getRoot().setBackgroundResource(com.fongmi.android.tv.R.drawable.selector_forest_hole);
            holder.binding.text.setTextColor(0xFFFFF3DC);
            holder.binding.icon.setImageTintList(android.content.res.ColorStateList.valueOf(0xFFFFF3DC));
        } else if (com.fongmi.android.tv.utils.UiStyle.is(com.fongmi.android.tv.utils.UiStyle.STUDY)) {
            // 學習・教室：功能按鈕是一本本課本（顏色在 bind 時依按鈕決定），白字白圖示
            holder.binding.text.setTextColor(0xFFFFFFFF);
            holder.binding.icon.setImageTintList(android.content.res.ColorStateList.valueOf(0xFFFFFFFF));
        }
        return holder;
    }

    @Override
    public void onBindViewHolder(@NonNull Presenter.ViewHolder viewHolder, Object object) {
        Func item = (Func) object;
        ViewHolder holder = (ViewHolder) viewHolder;
        holder.binding.text.setText(item.getText());
        holder.binding.icon.setImageResource(item.getDrawable());
        if (com.fongmi.android.tv.utils.UiStyle.is(com.fongmi.android.tv.utils.UiStyle.STUDY)) holder.binding.getRoot().setBackground(book(holder.binding.getRoot().getContext(), bookColor(item.getResId())));
        setOnClickListener(holder, view -> listener.onItemClick(item));
    }

    private static int bookColor(int resId) {
        if (resId == com.fongmi.android.tv.R.string.home_live) return 0xFFD9822B;
        if (resId == com.fongmi.android.tv.R.string.home_search) return 0xFFC8553D;
        if (resId == com.fongmi.android.tv.R.string.home_keep) return 0xFF3D7CC8;
        if (resId == com.fongmi.android.tv.R.string.home_history_entry) return 0xFF4E9A5B;
        if (resId == com.fongmi.android.tv.R.string.home_push) return 0xFFC89A3D;
        return 0xFF8A5BC8;
    }

    /** 課本：書背（左邊深色）＋書頁線（右邊淡白），選到時外圈黃框。 */
    private static android.graphics.drawable.Drawable book(android.content.Context context, int color) {
        float d = context.getResources().getDisplayMetrics().density;
        android.graphics.drawable.StateListDrawable states = new android.graphics.drawable.StateListDrawable();
        states.addState(new int[]{android.R.attr.state_focused}, bookLayer(d, color, true));
        states.addState(new int[]{}, bookLayer(d, color, false));
        return states;
    }

    private static android.graphics.drawable.Drawable bookLayer(float d, int color, boolean focused) {
        android.graphics.drawable.GradientDrawable cover = new android.graphics.drawable.GradientDrawable();
        cover.setColor(color);
        cover.setCornerRadii(new float[]{4 * d, 4 * d, 12 * d, 12 * d, 12 * d, 12 * d, 4 * d, 4 * d});
        if (focused) cover.setStroke(Math.round(4 * d), 0xFFF2C14E);
        android.graphics.drawable.GradientDrawable spine = new android.graphics.drawable.GradientDrawable();
        spine.setColor(0x40000000);
        spine.setCornerRadii(new float[]{4 * d, 4 * d, 0, 0, 0, 0, 4 * d, 4 * d});
        android.graphics.drawable.GradientDrawable pages = new android.graphics.drawable.GradientDrawable();
        pages.setColor(0x66FFFFFF);
        android.graphics.drawable.LayerDrawable layer = new android.graphics.drawable.LayerDrawable(new android.graphics.drawable.Drawable[]{cover, spine, pages});
        int inset = focused ? Math.round(4 * d) : 0;
        layer.setLayerGravity(1, android.view.Gravity.START | android.view.Gravity.FILL_VERTICAL);
        layer.setLayerWidth(1, Math.round(12 * d));
        layer.setLayerInset(1, inset, inset, 0, inset);
        layer.setLayerGravity(2, android.view.Gravity.END | android.view.Gravity.FILL_VERTICAL);
        layer.setLayerWidth(2, Math.round(3 * d));
        layer.setLayerInset(2, 0, Math.round(10 * d), Math.round(10 * d), Math.round(10 * d));
        return layer;
    }

    @Override
    public void onUnbindViewHolder(@NonNull Presenter.ViewHolder viewHolder) {
    }

    public static class ViewHolder extends Presenter.ViewHolder {

        private final AdapterFuncBinding binding;

        public ViewHolder(@NonNull AdapterFuncBinding binding) {
            super(binding.getRoot());
            this.binding = binding;
        }
    }
}