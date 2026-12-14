package com.fongmi.android.tv.ui.adapter;

import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.databinding.AdapterSearchRecordBinding;
import com.fongmi.android.tv.setting.Setting;
import com.google.gson.reflect.TypeToken;

import java.util.ArrayList;
import java.util.List;

public class RecordAdapter extends RecyclerView.Adapter<RecordAdapter.ViewHolder> {

    private final OnClickListener listener;
    private final List<String> mItems;

    public RecordAdapter(OnClickListener listener) {
        this.listener = listener;
        this.mItems = getItems();
        this.listener.onDataChanged(mItems.size());
    }

    public interface OnClickListener {

        void onItemClick(String text);

        void onDataChanged(int size);

        /** 最後一顆「清除全部」：由頁面跳確認，確認後呼叫 {@link #clearAll()}。 */
        default void onClearAll() {
        }
    }

    private List<String> getItems() {
        if (Setting.getKeyword().isEmpty()) return new ArrayList<>();
        return App.gson().fromJson(Setting.getKeyword(), TypeToken.getParameterized(List.class, String.class).getType());
    }

    private void checkToAdd(String item) {
        mItems.remove(item);
        mItems.add(0, item);
        if (mItems.size() > 9) mItems.remove(9);
    }

    public void add(String item) {
        checkToAdd(item);
        notifyDataSetChanged();
        listener.onDataChanged(mItems.size());
    }

    /** 清掉全部搜尋紀錄（已存的紀錄由 ClearRecords 清）。 */
    public void clearAll() {
        mItems.clear();
        notifyDataSetChanged();
        listener.onDataChanged(0);
    }

    private boolean isClear(int position) {
        return position == mItems.size();
    }

    @Override
    public int getItemCount() {
        return mItems.isEmpty() ? 0 : mItems.size() + 1;
    }

    @NonNull
    @Override
    public ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        return new ViewHolder(AdapterSearchRecordBinding.inflate(LayoutInflater.from(parent.getContext()), parent, false));
    }

    @Override
    public void onBindViewHolder(@NonNull ViewHolder holder, int position) {
        if (isClear(position)) {
            holder.binding.text.setText(com.fongmi.android.tv.R.string.clear_search_chip);
            holder.binding.text.setOnClickListener(v -> listener.onClearAll());
            return;
        }
        String text = mItems.get(position);
        holder.binding.text.setText(text);
        holder.binding.text.setOnClickListener(v -> listener.onItemClick(text));
    }

    public class ViewHolder extends RecyclerView.ViewHolder implements View.OnLongClickListener {

        private final AdapterSearchRecordBinding binding;

        public ViewHolder(@NonNull AdapterSearchRecordBinding binding) {
            super(binding.getRoot());
            this.binding = binding;
            itemView.setOnLongClickListener(this);
        }

        @Override
        public boolean onLongClick(View v) {
            // ViewHolder 失效时位置是 NO_POSITION(-1)：remove(-1) 抛 IndexOutOfBoundsException；
            // 且两次 getLayoutPosition() 之间若发生重排，删除与通知的下标会不一致。
            int position = getBindingAdapterPosition();
            if (position == RecyclerView.NO_POSITION || position >= mItems.size()) return true;
            mItems.remove(position);
            notifyItemRemoved(position);
            if (mItems.isEmpty()) notifyDataSetChanged();
            listener.onDataChanged(mItems.size());
            Setting.putKeyword(App.gson().toJson(mItems));
            return true;
        }
    }
}
