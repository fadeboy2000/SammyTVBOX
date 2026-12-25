package com.fongmi.android.tv.ui.adapter;

import android.view.LayoutInflater;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import com.fongmi.android.tv.api.source.Favorites;
import com.fongmi.android.tv.bean.Collect;
import com.fongmi.android.tv.databinding.AdapterTypeBinding;

import java.util.ArrayList;
import java.util.List;

public class CollectAdapter extends RecyclerView.Adapter<CollectAdapter.ViewHolder> {

    private final List<Collect> mItems;

    public CollectAdapter() {
        mItems = new ArrayList<>();
    }

    /** 最愛站點接在「全部」和其他最愛站點後面，其餘排最後。 */
    public void add(Collect item) {
        int index = mItems.size();
        if (Favorites.isFavorite(item.getSite())) {
            index = Math.min(1, mItems.size());
            while (index < mItems.size() && Favorites.isFavorite(mItems.get(index).getSite())) index++;
        }
        mItems.add(index, item);
        notifyItemInserted(index);
    }

    public int indexOf(Collect item) {
        for (int i = 0; i < mItems.size(); i++) if (mItems.get(i) == item) return i;
        return -1;
    }

    public void clear() {
        mItems.clear();
        notifyDataSetChanged();
    }

    public Collect get(int position) {
        return mItems.get(position);
    }

    @Override
    public int getItemCount() {
        return mItems.size();
    }

    @NonNull
    @Override
    public ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        return new ViewHolder(AdapterTypeBinding.inflate(LayoutInflater.from(parent.getContext()), parent, false));
    }

    @Override
    public void onBindViewHolder(@NonNull ViewHolder holder, int position) {
        Collect item = mItems.get(position);
        holder.binding.getRoot().setOnClickListener(null);
        holder.binding.text.setText(com.fongmi.android.tv.api.source.SiteCategory.cleanName(item.getSite()));
    }

    public static class ViewHolder extends RecyclerView.ViewHolder {

        private final AdapterTypeBinding binding;

        ViewHolder(@NonNull AdapterTypeBinding binding) {
            super(binding.getRoot());
            this.binding = binding;
        }
    }
}
