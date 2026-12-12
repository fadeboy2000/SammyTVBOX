package com.fongmi.android.tv.ui.presenter;

import android.view.LayoutInflater;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.leanback.widget.Presenter;

import com.fongmi.android.tv.Product;
import com.fongmi.android.tv.bean.Style;
import com.fongmi.android.tv.bean.Vod;
import com.fongmi.android.tv.databinding.AdapterVodListBinding;
import com.fongmi.android.tv.databinding.AdapterVodOvalBinding;
import com.fongmi.android.tv.databinding.AdapterVodRectBinding;
import com.fongmi.android.tv.ui.base.BaseVodHolder;
import com.fongmi.android.tv.ui.base.ViewType;
import com.fongmi.android.tv.ui.holder.VodListHolder;
import com.fongmi.android.tv.ui.holder.VodOvalHolder;
import com.fongmi.android.tv.ui.holder.VodRectHolder;

public class VodPresenter extends Presenter {

    private final OnClickListener listener;
    private final Style style;
    /** 純文字列表：不載入封面，只顯示片名、站點、備註（搜尋結果的「純文字列表」模式）。 */
    private final boolean textOnly;

    public VodPresenter(OnClickListener listener) {
        this(listener, Style.rect());
    }

    public VodPresenter(OnClickListener listener, Style style) {
        this(listener, style, false);
    }

    public VodPresenter(OnClickListener listener, Style style, boolean textOnly) {
        this.listener = listener;
        this.style = style;
        this.textOnly = textOnly;
    }

    public boolean isTextOnly() {
        return textOnly;
    }

    public interface OnClickListener {

        void onItemClick(Vod item);

        boolean onLongClick(Vod item);
    }

    @NonNull
    @Override
    public Presenter.ViewHolder onCreateViewHolder(@NonNull ViewGroup parent) {
        // 尺寸在每次创建 holder 时按当前「图片尺寸」档位重算，不在构造期缓存。
        // ⛔ 原因：presenter 是页面级复用的（见 HomeActivity#vodPresenter），而首页在档位变化时
        // 不重建 Activity（autoRecreateOnSizeChange 返回 false，只走 RefreshEvent.SIZE）。
        // 构造期算一次 + final 缓存的老写法，会让这一行永远停在旧尺寸 —— 用户把「图片尺寸」
        // 调大或调小，分类与推荐列表毫无变化。Product.getSpec 是纯算术
        // （一次 getDisplayMetrics + 几次乘法），每个 holder 算一次的开销可忽略。
        int[] size = Product.getSpec(parent.getContext(), style);
        return switch (style.getViewType()) {
            case ViewType.LIST -> {
                VodListHolder holder = new VodListHolder(AdapterVodListBinding.inflate(LayoutInflater.from(parent.getContext()), parent, false), listener).textOnly(textOnly);
                // 橫向行裡 match_parent 量不出寬度：明確給寬（一列兩個）
                if (textOnly) holder.view.getLayoutParams().width = Product.textItemWidth(parent.getContext());
                yield holder;
            }
            case ViewType.OVAL -> new VodOvalHolder(AdapterVodOvalBinding.inflate(LayoutInflater.from(parent.getContext()), parent, false), listener).size(size);
            default -> new VodRectHolder(AdapterVodRectBinding.inflate(LayoutInflater.from(parent.getContext()), parent, false), listener).size(size);
        };
    }

    @Override
    public void onBindViewHolder(@NonNull Presenter.ViewHolder viewHolder, Object object) {
        ((BaseVodHolder) viewHolder).initView((Vod) object);
    }

    @Override
    public void onUnbindViewHolder(@NonNull Presenter.ViewHolder viewHolder) {
        ((BaseVodHolder) viewHolder).unbind();
    }
}