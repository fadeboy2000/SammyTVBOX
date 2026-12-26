package com.fongmi.android.tv.ui.dialog;

import android.os.Bundle;
import android.view.KeyEvent;
import android.view.View;

import androidx.fragment.app.FragmentActivity;
import androidx.annotation.Nullable;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import androidx.viewbinding.ViewBinding;

import com.fongmi.android.tv.R;
import com.fongmi.android.tv.api.config.VodConfig;
import com.fongmi.android.tv.api.source.SiteCategory;
import com.fongmi.android.tv.bean.Site;
import com.fongmi.android.tv.databinding.DialogSitePickBinding;
import com.fongmi.android.tv.ui.adapter.SiteCategoryAdapter;
import com.fongmi.android.tv.ui.adapter.SiteManageAdapter;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import java.util.List;

/**
 * 「选择数据源」（2026-10-27 新增，586 初版 → 587 重构为 DialogFragment）。
 *
 * <p><b>为什么必须继承 {@link BaseAlertDialog}</b>：App 内其它弹窗全部是
 * {@code DialogFragment} + {@code MaterialAlertDialogBuilder} 这一套。初版直接
 * {@code create().show()} 裸弹窗，导致两个问题：① 外观与其它弹窗不同源；
 * ② <b>配置变更（切字号档位 / HDMI 重协商 / 改显示大小）时弹窗被系统重建后直接消失</b>，
 * 用户选源到一半就白选了。</p>
 *
 * <p><b>只列「已启用」的站源</b>（{@code VodConfig#getSites()}）：已停用的源在首页 / 搜索 / 换源里
 * 都看不到，能锁到它就是自相矛盾。全部停用时弹「没有可用的站源」，只给一个「知道了」。</p>
 *
 * <p><b>结果如何回传</b>：用 {@code setFragmentResult}（Fragment 官方推荐方式），
 * 而不是持有 Activity 引用 —— 后者在配置变更重建后会失效，点了没反应。</p>
 */
public class SitePickDialog extends BaseAlertDialog {

    /** FragmentResult 的请求键与数据键（双端一致）。 */
    public static final String RESULT_KEY = "site_pick";
    public static final String ARG_KEY = "key";

    private static final boolean LEANBACK = "leanback".equals(com.fongmi.android.tv.BuildConfig.FLAVOR);

    private DialogSitePickBinding binding;
    private SiteManageAdapter adapter;
    /** 选择模式下标「使用中」的站源 key：锁定页传入当前锁定/生效源；空 = 不标。 */
    private String currentKey;
    /** 打開時先停在哪一類（{@link SiteCategory} 名稱）；空 = 目前站點那一類。 */
    private String category;
    private SiteCategoryAdapter categories;
    private List<Site> sites;
    private boolean empty;

    public static SitePickDialog create() {
        return new SitePickDialog();
    }

    /** 把某行标成「使用中」。走 persist 约定：弹窗被系统重建后标记不丢。 */
    public SitePickDialog current(String key) {
        currentKey = key == null ? "" : key;
        persist("currentKey", currentKey);
        return this;
    }

    /** 首頁頻道列「更多」：直接停在那一類。 */
    public SitePickDialog category(SiteCategory item) {
        category = item == null ? "" : item.name();
        persist("category", category);
        return this;
    }

    @Override
    protected void restoreArguments() {
        category = persistedString("category", "");
        currentKey = persistedString("currentKey", "");
    }

    /** 与 App 内其它弹窗一致的调用方式（{@code BaseAlertDialog} 本身没有这个重载，是各弹窗自带的便捷方法）。 */
    public void show(FragmentActivity activity) {
        show(activity.getSupportFragmentManager(), null);
    }

    @Override
    protected ViewBinding getBinding() {
        return binding = DialogSitePickBinding.inflate(getLayoutInflater());
    }

    @Override
    protected MaterialAlertDialogBuilder getBuilder() {
        // ⚠ 空态在这里算：getBuilder() 在 onCreateDialog 里先于 initView() 执行，
        // 按钮是 builder 的一部分，必须在此之前决定加不加「知道了」。
        empty = VodConfig.get().getSites().isEmpty();

        MaterialAlertDialogBuilder builder = builder()
                .setTitle(R.string.site_pick_title)
                .setView(getBinding().getRoot());
        // 点一行即选中并关闭：底部不放任何按钮（「取消」对触屏只是原样关闭，没有实际作用；
        // 关闭弹窗 = 系统返回手势 / 点击弹窗外区域，已是通用习惯）。
        // 只有空态（没有列表可点）才给一个「知道了」当出口。
        if (empty) {
            builder.setPositiveButton(R.string.dialog_positive, (dialog, which) -> dismiss());
        }
        return builder;
    }

    @Override
    protected void initView() {
        adapter = new SiteManageAdapter();
        adapter.setPickMode(true);
        adapter.setCurrentKey(currentKey);
        binding.recycler.setLayoutManager(new LinearLayoutManager(requireContext()));
        binding.recycler.setAdapter(adapter);
        // 首頁空白的站點不列出來（SiteStatus：連續兩次確認是空的才隱藏；使用中的站點一定保留）。
        sites = com.fongmi.android.tv.api.source.SiteStatus.sortByServer(com.fongmi.android.tv.api.source.SiteStatus.visible(VodConfig.get().getSites(), currentKey));
        setCategories();
        // 這個倉口還沒檢查過（或超過 24 小時）就在背景檢查，下次打開清單就會把空站點藏起來。
        com.fongmi.android.tv.api.source.SourceManager.refreshSites();
        binding.empty.setVisibility(empty ? View.VISIBLE : View.GONE);
        binding.recycler.setVisibility(empty ? View.GONE : View.VISIBLE);
        // 列表高度不再在这里手算：交给布局里的 CustomRecyclerView + app:maxHeight，
        // 与「历史记录 / 收藏」弹窗同一套规则（内容少就收紧，超过上限才内部滚动）。
    }

    /** 有兩種以上的類別才分類；同名站點合併成一列。 */
    private void setCategories() {
        List<SiteCategory> items = SiteCategory.available(sites);
        SiteCategory start = null;
        if (items.size() > 1) {
            start = SiteCategory.of(VodConfig.get().getSite(currentKey));
            for (SiteCategory item : items) if (item.name().equals(category)) start = item;
            if (!items.contains(start)) start = null;
            int[] counts = new int[items.size() + 1];
            counts[0] = SiteCategory.merge(sites, currentKey).size();
            for (int i = 0; i < items.size(); i++) counts[i + 1] = SiteCategory.merge(SiteCategory.filter(sites, items.get(i)), currentKey).size();
            categories = new SiteCategoryAdapter(items, counts, start, this::onCategory);
            binding.category.setVisibility(View.VISIBLE);
            binding.category.setAdapter(categories);
            scrollTo(binding.category, categories.getSelected());
        }
        showCategory(start);
    }

    private void showCategory(SiteCategory item) {
        adapter.setMerged(SiteCategory.merge(SiteCategory.filter(sites, item), currentKey));
        scrollTo(binding.recycler, Math.max(0, adapter.indexOfCurrent()));
    }

    /** 只捲動、不搶焦點（CustomRecyclerView.scrollToPosition 會順便把焦點移過去，選類別時焦點就跳走了）。 */
    private static void scrollTo(RecyclerView view, int position) {
        if (view.getLayoutManager() != null) view.getLayoutManager().scrollToPosition(position);
    }

    private void onCategory(SiteCategory item, boolean enter) {
        if (!enter || !LEANBACK) showCategory(item);
        if (enter && LEANBACK) focusRow(binding.recycler, Math.max(0, adapter.indexOfCurrent()));
    }

    private void focusRow(RecyclerView view, int position) {
        scrollTo(view, position);
        view.post(() -> {
            RecyclerView.ViewHolder holder = view.findViewHolderForAdapterPosition(position);
            if (holder != null) holder.itemView.requestFocus();
        });
    }

    /**
     * 站點或類別多時直接指定視窗高度。高度交給系統算的話，它用「系統 dp × App 自訂密度」當上限，
     * 1080p 上只剩一半左右，八個類別只看得到四個。
     */
    private void setListHeight() {
        if (sites.size() <= 6 || getDialog().getWindow() == null) return;
        android.view.WindowManager.LayoutParams params = getDialog().getWindow().getAttributes();
        params.height = (int) (getResources().getDisplayMetrics().heightPixels * 0.88f);
        getDialog().getWindow().setAttributes(params);
    }

    @Override
    public void onStart() {
        super.onStart();
        if (!LEANBACK || categories == null || getDialog() == null) return;
        setWidth(0.62f);
        setListHeight();
        // 左右鍵固定在「目前類別」和「站點」之間來回：照系統的找法會跳到同高度的別的類別，清單就跟著換掉
        getDialog().setOnKeyListener((dialog, keyCode, event) -> {
            boolean left = keyCode == KeyEvent.KEYCODE_DPAD_LEFT, right = keyCode == KeyEvent.KEYCODE_DPAD_RIGHT;
            if (!left && !right) return false;
            if (event.getAction() != KeyEvent.ACTION_DOWN) return true;
            if (left && binding.recycler.hasFocus()) focusRow(binding.category, categories.getSelected());
            else if (right && binding.category.hasFocus()) focusRow(binding.recycler, Math.max(0, adapter.indexOfCurrent()));
            return true;
        });
        if (!binding.recycler.hasFocus() && !binding.category.hasFocus()) focusRow(binding.recycler, Math.max(0, adapter.indexOfCurrent()));
    }

    @Override
    protected void initEvent() {
        adapter.setOnPickListener(site -> {
            Bundle result = new Bundle();
            result.putString(ARG_KEY, site.getKey());
            getParentFragmentManager().setFragmentResult(RESULT_KEY, result);
            dismiss();
        });
    }
}
