package com.fongmi.android.tv.ui.adapter;

import android.view.LayoutInflater;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import com.fongmi.android.tv.BuildConfig;
import com.fongmi.android.tv.R;
import com.fongmi.android.tv.api.source.SiteCategory;
import com.fongmi.android.tv.databinding.AdapterSiteCategoryBinding;
import com.google.android.material.color.MaterialColors;

import java.util.List;

/** 換站點視窗的類別清單：第 0 項是「全部」，其餘是 {@link SiteCategory}。電視移過去就切換，手機點一下切換。 */
public class SiteCategoryAdapter extends RecyclerView.Adapter<SiteCategoryAdapter.ViewHolder> {

    public interface Listener {
        /** category = null 代表全部；enter = 按了確定（電視要把焦點移到站點清單）。 */
        void onCategory(SiteCategory category, boolean enter);
    }

    private static final boolean LEANBACK = "leanback".equals(BuildConfig.FLAVOR);

    private final List<SiteCategory> items;
    private final int[] counts;
    private final Listener listener;
    private int selected;

    /** counts[0] 是全部，之後依序對應 items。 */
    public SiteCategoryAdapter(List<SiteCategory> items, int[] counts, SiteCategory current, Listener listener) {
        this.items = items;
        this.counts = counts;
        this.listener = listener;
        this.selected = items.indexOf(current) + 1;
    }

    public int getSelected() {
        return selected;
    }

    private void select(int position, boolean enter) {
        if (position < 0 || position >= getItemCount()) return;
        if (position != selected) {
            int old = selected;
            selected = position;
            // 只更新文字顏色（payload），不重建那一列，遙控器焦點才不會跳掉
            notifyItemChanged(old, Boolean.TRUE);
            notifyItemChanged(position, Boolean.TRUE);
            listener.onCategory(position == 0 ? null : items.get(position - 1), enter);
        } else if (enter) {
            listener.onCategory(position == 0 ? null : items.get(position - 1), true);
        }
    }

    @Override
    public int getItemCount() {
        return items.size() + 1;
    }

    @NonNull
    @Override
    public ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        ViewHolder holder = new ViewHolder(AdapterSiteCategoryBinding.inflate(LayoutInflater.from(parent.getContext()), parent, false));
        holder.itemView.setOnClickListener(v -> select(holder.getBindingAdapterPosition(), true));
        if (LEANBACK) holder.itemView.setOnFocusChangeListener((v, focus) -> {
            if (focus) v.post(() -> {
                if (v.hasFocus()) select(holder.getBindingAdapterPosition(), false);
            });
        });
        return holder;
    }

    @Override
    public void onBindViewHolder(@NonNull ViewHolder holder, int position) {
        SiteCategory item = position == 0 ? null : items.get(position - 1);
        holder.binding.text.setText(item == null ? holder.itemView.getContext().getString(R.string.site_category_all) : item.getIcon() + " " + item.getLabel());
        holder.binding.count.setText(String.valueOf(counts[position]));
        int normal = MaterialColors.getColor(holder.itemView, com.google.android.material.R.attr.colorOnSurface);
        int primary = MaterialColors.getColor(holder.itemView, androidx.appcompat.R.attr.colorPrimary);
        holder.binding.text.setTextColor(position == selected ? primary : normal);
        holder.binding.count.setTextColor(position == selected ? primary : normal);
    }

    public static class ViewHolder extends RecyclerView.ViewHolder {

        private final AdapterSiteCategoryBinding binding;

        ViewHolder(@NonNull AdapterSiteCategoryBinding binding) {
            super(binding.getRoot());
            this.binding = binding;
        }
    }
}
