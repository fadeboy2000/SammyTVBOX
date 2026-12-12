package com.fongmi.android.tv.ui.adapter;

import android.annotation.SuppressLint;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.core.content.ContextCompat;
import androidx.recyclerview.widget.RecyclerView;

import com.fongmi.android.tv.R;
import com.fongmi.android.tv.api.source.SourceHealth;
import com.fongmi.android.tv.api.source.SourceManager;
import com.fongmi.android.tv.databinding.ItemSourceBinding;

import java.util.ArrayList;
import java.util.List;

public class SourceAdapter extends RecyclerView.Adapter<SourceAdapter.ViewHolder> {

    public interface OnClickListener {

        void onItemClick(SourceHealth item);
    }

    private final OnClickListener listener;
    private final List<SourceHealth> items;
    private String current;

    public SourceAdapter(OnClickListener listener) {
        this.listener = listener;
        this.items = new ArrayList<>();
        this.current = "";
    }

    @SuppressLint("NotifyDataSetChanged")
    public void setItems(List<SourceHealth> items, String current) {
        this.items.clear();
        this.items.addAll(items);
        this.current = current == null ? "" : current;
        notifyDataSetChanged();
    }

    @Override
    public int getItemCount() {
        return items.size();
    }

    @NonNull
    @Override
    public ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        return new ViewHolder(ItemSourceBinding.inflate(LayoutInflater.from(parent.getContext()), parent, false));
    }

    @Override
    public void onBindViewHolder(@NonNull ViewHolder holder, int position) {
        SourceHealth item = items.get(position);
        holder.binding.name.setText(item.getName());
        holder.binding.detail.setText(getDetail(holder.itemView, item));
        holder.binding.current.setVisibility(item.getUrl().equals(current) ? View.VISIBLE : View.GONE);
        holder.binding.dot.setBackground(getDot(holder.itemView, item));
        holder.binding.getRoot().setOnClickListener(v -> listener.onItemClick(item));
    }

    private String getDetail(View view, SourceHealth item) {
        if (!item.isChecked()) return item.getUrl();
        if (!item.isOk()) return view.getContext().getString(R.string.source_item_fail, TextUtils.isEmpty(item.getError()) ? "-" : item.getError());
        return view.getContext().getString(R.string.source_item_ok, item.getScore(), item.getLatency(), item.getSites());
    }

    private GradientDrawable getDot(View view, SourceHealth item) {
        int color;
        if (!item.isChecked()) color = R.color.source_unknown;
        else if (!item.isOk()) color = R.color.source_bad;
        else if (item.getScore() < SourceManager.MIN_SCORE) color = R.color.source_warn;
        else color = R.color.source_good;
        GradientDrawable drawable = new GradientDrawable();
        drawable.setShape(GradientDrawable.OVAL);
        drawable.setColor(ContextCompat.getColor(view.getContext(), color));
        return drawable;
    }

    static class ViewHolder extends RecyclerView.ViewHolder {

        private final ItemSourceBinding binding;

        ViewHolder(@NonNull ItemSourceBinding binding) {
            super(binding.getRoot());
            this.binding = binding;
        }
    }
}
