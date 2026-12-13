package com.fongmi.android.tv.ui.holder;

import android.util.TypedValue;

import androidx.annotation.NonNull;

import com.fongmi.android.tv.bean.Vod;
import com.fongmi.android.tv.databinding.AdapterVodRectBinding;
import com.fongmi.android.tv.ui.base.BaseVodHolder;
import com.fongmi.android.tv.ui.presenter.VodPresenter;
import com.fongmi.android.tv.utils.CoverText;
import com.fongmi.android.tv.utils.ImgUtil;

public class VodRectHolder extends BaseVodHolder {

    private final VodPresenter.OnClickListener listener;
    private final AdapterVodRectBinding binding;
    /** 本 holder 的封面显示尺寸（px），由 {@link #size(int[])} 写入，供绑定期锁定解码尺寸用。 */
    private int coverWidth;
    private int coverHeight;
    private boolean polaroid;

    public VodRectHolder(@NonNull AdapterVodRectBinding binding, VodPresenter.OnClickListener listener) {
        super(binding.getRoot());
        this.binding = binding;
        this.listener = listener;
    }

    public VodRectHolder size(int[] size) {
        coverWidth = size[0];
        coverHeight = size[1];
        binding.image.getLayoutParams().height = size[1];
        binding.getRoot().getLayoutParams().width = size[0];
        // 封面文字跟随封面宽度，并叠加字号档位增益：档位越高字越大，且图文比例恒定不截断。
        // 全部走 CoverText —— 首页 / 分类页 / 搜索结果（CollectFragment 用同一个 holder）一处生效、全站同步。
        int sub = CoverText.sub(size[0]);
        binding.name.setTextSize(TypedValue.COMPLEX_UNIT_PX, CoverText.title(size[0]));
        binding.remark.setTextSize(TypedValue.COMPLEX_UNIT_PX, sub);
        binding.year.setTextSize(TypedValue.COMPLEX_UNIT_PX, sub);
        binding.site.setTextSize(TypedValue.COMPLEX_UNIT_PX, sub);
        // 角标超长兜底：框在封面宽度内，不溢到相邻列（常规短角标不触发）
        CoverText.clamp(binding.remark, binding.site, size[0]);
        decorate();
        return this;
    }

    /** 電影院＝底片外框（上下片孔）；繪本森林＝拍立得（白框、木夾、微微歪一點）；學習＝作業紙＋印章；魔法＝金框卡；愛情＝愛心框。 */
    private void decorate() {
        float density = binding.getRoot().getResources().getDisplayMetrics().density;
        if (com.fongmi.android.tv.utils.UiStyle.is(com.fongmi.android.tv.utils.UiStyle.CINEMA)) {
            int strip = Math.round(10 * density);
            binding.getRoot().setBackgroundResource(com.fongmi.android.tv.R.drawable.cinema_film);
            binding.getRoot().setPadding(0, strip, 0, strip);
        } else if (com.fongmi.android.tv.utils.UiStyle.is(com.fongmi.android.tv.utils.UiStyle.FOREST)) {
            polaroid = true;
            int side = Math.round(6 * density);
            binding.getRoot().setBackgroundResource(com.fongmi.android.tv.R.drawable.forest_polaroid);
            binding.getRoot().setPadding(side, side, side, Math.round(2 * density));
            binding.name.setBackground(null);
            binding.name.setTextColor(0xFF3B2A1A);
            binding.clip.setVisibility(android.view.View.VISIBLE);
        } else if (com.fongmi.android.tv.utils.UiStyle.is(com.fongmi.android.tv.utils.UiStyle.STUDY)) {
            // 學習・教室：作業紙（白框）＋上緣膠帶，選到蓋「100分」
            int side = Math.round(5 * density);
            binding.getRoot().setBackgroundResource(com.fongmi.android.tv.R.drawable.study_paper);
            binding.getRoot().setPadding(side, side, side, Math.round(2 * density));
            binding.name.setBackground(null);
            binding.name.setTextColor(0xFF333333);
            binding.clip.setImageResource(com.fongmi.android.tv.R.drawable.study_tape);
            android.view.ViewGroup.LayoutParams lp = binding.clip.getLayoutParams();
            lp.width = Math.round(36 * density);
            lp.height = Math.round(13 * density);
            binding.clip.setLayoutParams(lp);
            binding.clip.setVisibility(android.view.View.VISIBLE);
            binding.stamp.setVisibility(android.view.View.VISIBLE);
        } else if (com.fongmi.android.tv.utils.UiStyle.is(com.fongmi.android.tv.utils.UiStyle.MINIMAL)) {
            // 極簡：片名寫在圖片下面、不加底色，不擋圖
            binding.name.setBackground(null);
            binding.name.setTextColor(0xFFF2F3F5);
        } else if (com.fongmi.android.tv.utils.UiStyle.is(com.fongmi.android.tv.utils.UiStyle.MAGIC)) {
            // 魔法・學院：金框魔法卡
            int side = Math.round(4 * density);
            binding.getRoot().setBackgroundResource(com.fongmi.android.tv.R.drawable.magic_card);
            binding.getRoot().setPadding(side, side, side, side);
        } else if (com.fongmi.android.tv.utils.UiStyle.is(com.fongmi.android.tv.utils.UiStyle.LOVE)) {
            // 愛情・信箱：粉色圓角框，右上愛心，選到冒出「心動！」
            int side = Math.round(3 * density);
            binding.getRoot().setBackgroundResource(com.fongmi.android.tv.R.drawable.love_card);
            binding.getRoot().setPadding(side, side, side, side);
            binding.heart.setVisibility(android.view.View.VISIBLE);
            binding.badge.setVisibility(android.view.View.VISIBLE);
        }
    }

    @Override
    public void initView(Vod item) {
        binding.name.setText(item.getName());
        if (polaroid) binding.getRoot().setRotation(tilt(item.getName()));
        binding.year.setText(item.getYear());
        binding.site.setText(item.getSiteName() + com.fongmi.android.tv.api.source.SiteScore.label(item.getSiteKey()));
        binding.remark.setText(item.getRemarks());
        binding.site.setVisibility(item.getSiteVisible());
        binding.year.setVisibility(item.getYearVisible());
        binding.name.setVisibility(item.getNameVisible());
        binding.remark.setVisibility(item.getRemarkVisible());
        binding.getRoot().setOnClickListener(v -> listener.onItemClick(item));
        binding.getRoot().setOnLongClickListener(v -> listener.onLongClick(item));
        // 锁定解码尺寸到封面实际显示大小：避免首帧布局未完成时按原图解码，
        // 「极大字号 + 图片尺寸大」叠加时不会出现瞬时双份大位图（详见 ImgUtil 重载说明）。
        ImgUtil.load(item.getName(), item.getPic(), binding.image, true, coverWidth, coverHeight);
    }

    /** 同一部片每次都歪一樣的角度（-1.6° ~ +1.6°），不會一捲動就亂晃。 */
    private static float tilt(String name) {
        int h = name == null ? 0 : Math.abs(name.hashCode() % 5);
        return (h - 2) * 0.8f;
    }

    @Override
    public void unbind() {
        ImgUtil.clear(binding.image);
    }
}
