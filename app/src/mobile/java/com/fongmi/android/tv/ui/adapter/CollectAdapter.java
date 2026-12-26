package com.fongmi.android.tv.ui.adapter;

import android.view.LayoutInflater;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import com.fongmi.android.tv.api.source.Favorites;
import com.fongmi.android.tv.bean.Collect;
import com.fongmi.android.tv.bean.Vod;
import com.fongmi.android.tv.databinding.AdapterCollectBinding;

import java.util.ArrayList;
import java.util.List;

public class CollectAdapter extends BaseDiffAdapter<Collect, CollectAdapter.ViewHolder> {

    private final OnClickListener listener;

    public CollectAdapter(OnClickListener listener) {
        this.listener = listener;
    }

    public interface OnClickListener {

        void onItemClick(int position, Collect item);
    }

    /** 併進「全部」；最愛站點的結果放最前面。 */
    public void add(List<Vod> items, boolean first) {
        if (getItemCount() == 0) return;
        if (first) getItem(0).getList().addAll(0, items);
        else getItem(0).getList().addAll(items);
    }

    /** 新的站點：最愛站點接在「全部」和其他最愛站點後面，其餘排最後。 */
    public void addSite(Collect item) {
        List<Collect> current = new ArrayList<>(getItems());
        int index = current.size();
        if (Favorites.isFavorite(item.getSite())) {
            index = Math.min(1, current.size());
            while (index < current.size() && Favorites.isFavorite(current.get(index).getSite())) index++;
        }
        current.add(index, item);
        setItems(current);
    }

    public int getPosition() {
        for (int i = 0; i < getItemCount(); i++) if (getItem(i).isSelected()) return i;
        return 0;
    }

    public Collect getActivated() {
        return getItems().get(getPosition());
    }

    public void setSelected(int position) {
        for (int i = 0; i < getItemCount(); i++) getItem(i).setSelected(i == position);
        notifyItemRangeChanged(0, getItemCount());
    }

    @NonNull
    @Override
    public ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        return new ViewHolder(AdapterCollectBinding.inflate(LayoutInflater.from(parent.getContext()), parent, false));
    }

    @Override
    public void onBindViewHolder(@NonNull ViewHolder holder, int position) {
        Collect item = getItem(position);
        holder.binding.text.setSelected(item.isSelected());
        holder.binding.text.setText(com.fongmi.android.tv.api.source.SiteCategory.cleanName(item.getSite()));
        holder.binding.text.setOnClickListener(v -> {
            // 最愛站點會插到前面，位置要在按下時才取
            int current = holder.getBindingAdapterPosition();
            if (current != RecyclerView.NO_POSITION) listener.onItemClick(current, item);
        });
    }

    public class ViewHolder extends RecyclerView.ViewHolder {

        private final AdapterCollectBinding binding;

        ViewHolder(@NonNull AdapterCollectBinding binding) {
            super(binding.getRoot());
            this.binding = binding;
        }
    }
}
