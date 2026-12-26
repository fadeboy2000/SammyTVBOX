package com.fongmi.android.tv.ui.presenter;

import android.text.SpannableString;
import android.text.Spanned;
import android.text.style.RelativeSizeSpan;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import androidx.leanback.widget.Presenter;

import com.fongmi.android.tv.R;
import com.fongmi.android.tv.api.source.SiteCategory;
import com.fongmi.android.tv.bean.Class;
import com.fongmi.android.tv.bean.Site;
import com.fongmi.android.tv.utils.UiStyle;

import java.util.Collections;
import java.util.List;

/**
 * 首页站源分类 chips（推荐 + 各分类）：焦点落入即加载对应内容，点按仍可强制走同一入口。
 * 首项为「推荐」（String），其余为站源分类（{@link Class}，含 typeId 用于 categoryContent）。
 * 选中态由 HomeActivity 通过 {@link #setSelected(Object)} 驱动，随 bind 刷新。
 *
 * <p><b>为什么用 setOnFocusChangeListener 而不是 leanback 的选中监听：</b>
 * chip 是 ListRow 内的普通电视焦点控件，{@code selector_home_chip} 的 {@code state_focused}
 * 分支已经生效（说明焦点事件可靠），用原生焦点回调最简单、且完全不碰现有焦点行为。
 * 防抖与去重由 HomeActivity 负责，本类只负责把「焦点落入哪一项」如实抛出去。</p>
 */
public class HomeChipPresenter extends Presenter {

    public interface OnClickListener {

        void onItemClick(Object item);
    }

    /** 焦点落入某个 chip（遥控器移到即加载）。与点击分开成两个单方法接口，两者都能用方法引用传入。 */
    public interface OnFocusListener {

        void onItemFocus(Object item);
    }

    private final OnClickListener listener;
    private final OnFocusListener focusListener;
    /** 当前选中的 chip（推荐为 String，分类为 Class 对象），用于选中高亮。 */
    private Object selected = "";
    private List<Object> order = Collections.emptyList();

    public HomeChipPresenter(OnClickListener listener, OnFocusListener focusListener) {
        this.listener = listener;
        this.focusListener = focusListener;
    }

    /** 分類順序（復古電視「第N台」、學習教室「第N節」用）。 */
    public void setOrder(List<Object> order) {
        this.order = order == null ? Collections.emptyList() : order;
    }

    public void setSelected(Object selected) {
        this.selected = selected == null ? "" : selected;
    }

    @Override
    public ViewHolder onCreateViewHolder(ViewGroup parent) {
        View view = LayoutInflater.from(parent.getContext()).inflate(R.layout.adapter_home_chip, parent, false);
        if (UiStyle.is(UiStyle.FOREST)) {
            // 繪本森林：分類是掛在繩子上的木牌（上面 12dp 留給吊繩）
            view.setBackgroundResource(R.drawable.selector_forest_sign);
            ((TextView) view).setTextColor(androidx.core.content.ContextCompat.getColorStateList(parent.getContext(), R.color.forest_sign_text));
            int extra = Math.round(12 * view.getResources().getDisplayMetrics().density);
            view.setPadding(view.getPaddingLeft(), view.getPaddingTop() + extra, view.getPaddingRight(), view.getPaddingBottom());
            view.setMinimumHeight(view.getMinimumHeight() + extra);
        } else if (UiStyle.is(UiStyle.MINIMAL)) {
            // 極簡：分類像分頁標籤，選中的藍底、遙控器停在上面的白底
            view.setBackgroundResource(R.drawable.selector_minimal_chip);
            ((TextView) view).setTextColor(androidx.core.content.ContextCompat.getColorStateList(parent.getContext(), R.color.minimal_chip_text));
        } else if (UiStyle.is(UiStyle.STUDY)) {
            // 學習・教室：分類是黑板上的粉筆虛線框（課表「第N節」）
            view.setBackgroundResource(R.drawable.selector_study_chip);
            ((TextView) view).setTextColor(androidx.core.content.ContextCompat.getColorStateList(parent.getContext(), R.color.study_chip_text));
        }
        return new ViewHolder(view, listener, focusListener);
    }

    @Override
    public void onBindViewHolder(Presenter.ViewHolder viewHolder, Object item) {
        int label = UiStyle.is(UiStyle.RETRO) ? R.string.home_channel : UiStyle.is(UiStyle.STUDY) ? R.string.home_period : 0;
        ((ViewHolder) viewHolder).bind(item, selected, label == 0 ? 0 : order.indexOf(item) + 1, label);
    }

    @Override
    public void onUnbindViewHolder(Presenter.ViewHolder viewHolder) {
    }

    /**
     * 頻道列、站點列各用自己的類別：{@code CustomSelector} 依類別配一個 CustomRowPresenter，
     * 而回收池是「一個 CustomRowPresenter 一個」。共用的話，回收到的 chip 會帶著別列的
     * 按鍵處理與選中狀態（leanback 用建立它的 presenter 綁定），按「更多…」會變成重新載入推薦。
     */
    public static class Channel extends HomeChipPresenter {
        public Channel(OnClickListener listener) {
            super(listener, item -> {});
        }
    }

    public static class SiteRow extends HomeChipPresenter {
        public SiteRow(OnClickListener listener) {
            super(listener, item -> {});
        }
    }

    static class ViewHolder extends Presenter.ViewHolder implements View.OnClickListener, View.OnFocusChangeListener {

        private final OnClickListener listener;
        private final OnFocusListener focusListener;

        ViewHolder(View view, OnClickListener listener, OnFocusListener focusListener) {
            super(view);
            this.listener = listener;
            this.focusListener = focusListener;
            view.setOnClickListener(this);
            view.setOnFocusChangeListener(this);
        }

        void bind(Object item, Object selected, int channel, int labelRes) {
            // 有篩選條件的分類名後面加 ▾：在它上面按 OK 就能篩選
            String text = item instanceof SiteCategory category ? category.getIcon() + " " + category.getLabel() : item instanceof Site site ? SiteCategory.cleanName(site) : item instanceof Class type ? type.getTypeName() + (type.getFilters().isEmpty() ? "" : " ▾") : String.valueOf(item);
            if (channel > 0) {
                // 復古電視：分類變成「頻道」，上面一行小字「第N台」
                String label = view.getContext().getString(labelRes, channel);
                SpannableString span = new SpannableString(label + "\n" + text);
                span.setSpan(new RelativeSizeSpan(0.62f), 0, label.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                ((TextView) view).setText(span);
            } else {
                ((TextView) view).setText(text);
            }
            view.setTag(item);
            view.setSelected(item.equals(selected));
        }

        @Override
        public void onClick(View v) {
            listener.onItemClick(v.getTag());
        }

        @Override
        public void onFocusChange(View v, boolean hasFocus) {
            // view 会被复用，所以取事件发生时刻的 tag（bind 时写入），而不是构造时的快照
            if (hasFocus) focusListener.onItemFocus(v.getTag());
        }
    }
}
