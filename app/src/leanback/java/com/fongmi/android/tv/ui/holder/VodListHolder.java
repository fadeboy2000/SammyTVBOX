package com.fongmi.android.tv.ui.holder;

import android.text.TextUtils;
import android.util.TypedValue;
import android.view.View;

import androidx.annotation.NonNull;

import com.fongmi.android.tv.R;
import com.fongmi.android.tv.api.source.SiteScore;

import com.fongmi.android.tv.bean.Vod;
import com.fongmi.android.tv.databinding.AdapterVodListBinding;
import com.fongmi.android.tv.ui.base.BaseVodHolder;
import com.fongmi.android.tv.ui.presenter.VodPresenter;
import com.fongmi.android.tv.utils.ImgUtil;

public class VodListHolder extends BaseVodHolder {

    private final VodPresenter.OnClickListener listener;
    private final AdapterVodListBinding binding;
    private boolean textOnly;

    public VodListHolder(@NonNull AdapterVodListBinding binding, VodPresenter.OnClickListener listener) {
        super(binding.getRoot());
        this.binding = binding;
        this.listener = listener;
    }

    /** 純文字模式：隱藏封面，片名放大，第二行顯示「站點 ★分數 · 備註」。 */
    public VodListHolder textOnly(boolean textOnly) {
        this.textOnly = textOnly;
        binding.image.setVisibility(textOnly ? View.GONE : View.VISIBLE);
        if (textOnly) {
            binding.name.setTextSize(TypedValue.COMPLEX_UNIT_PX, view.getResources().getDimension(R.dimen.ag_text_headline));
            binding.remark.setTextSize(TypedValue.COMPLEX_UNIT_PX, view.getResources().getDimension(R.dimen.ag_text_body));
            int pad = view.getResources().getDimensionPixelSize(R.dimen.ag_space_4);
            binding.name.setPadding(pad, pad / 2, 0, 0);
            binding.remark.setPadding(pad, 0, 0, pad / 2);
        }
        return this;
    }

    @Override
    public void initView(Vod item) {
        binding.name.setText(item.getName());
        binding.name.setVisibility(item.getNameVisible());
        if (textOnly) {
            String site = item.getSiteName() + SiteScore.label(item.getSiteKey());
            String remark = item.getRemarks();
            binding.remark.setText(TextUtils.isEmpty(remark) ? site : TextUtils.isEmpty(site) ? remark : site + " · " + remark);
            binding.remark.setVisibility(binding.remark.getText().length() == 0 ? View.GONE : View.VISIBLE);
        } else {
            binding.remark.setText(item.getRemarks());
            binding.remark.setVisibility(item.getRemarkVisible());
        }
        binding.getRoot().setOnClickListener(v -> listener.onItemClick(item));
        binding.getRoot().setOnLongClickListener(v -> listener.onLongClick(item));
        if (!textOnly) ImgUtil.load(item.getName(), item.getPic(), binding.image, true);
    }

    @Override
    public void unbind() {
        if (!textOnly) ImgUtil.clear(binding.image);
    }
}
