package com.fongmi.android.tv.ui.fragment;

import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.Menu;
import android.view.MenuInflater;
import android.view.MenuItem;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.view.MenuProvider;
import androidx.lifecycle.Lifecycle;
import androidx.lifecycle.ViewModelProvider;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.viewbinding.ViewBinding;

import com.fongmi.android.tv.R;
import com.fongmi.android.tv.api.config.VodConfig;
import com.fongmi.android.tv.bean.Collect;
import com.fongmi.android.tv.bean.Result;
import com.fongmi.android.tv.bean.Site;
import com.fongmi.android.tv.bean.Vod;
import com.fongmi.android.tv.databinding.FragmentCollectBinding;
import com.fongmi.android.tv.model.SiteViewModel;
import com.fongmi.android.tv.ui.activity.FolderActivity;
import com.fongmi.android.tv.ui.activity.VideoActivity;
import com.fongmi.android.tv.ui.adapter.CollectAdapter;
import com.fongmi.android.tv.ui.adapter.SearchAdapter;
import com.fongmi.android.tv.ui.base.BaseFragment;
import com.fongmi.android.tv.ui.custom.CustomScroller;
import com.fongmi.android.tv.utils.ElderLock;
import com.fongmi.android.tv.utils.Notify;
import com.fongmi.android.tv.utils.ResUtil;

import java.util.Collections;
import java.util.List;

public class CollectFragment extends BaseFragment implements MenuProvider, CollectAdapter.OnClickListener, SearchAdapter.OnClickListener, CustomScroller.Callback {

    private FragmentCollectBinding mBinding;
    private CollectAdapter mCollectAdapter;
    private SearchAdapter mSearchAdapter;
    private CustomScroller mScroller;
    private SiteViewModel mViewModel;
    private List<Site> mSites;
    private boolean mWaited;

    public static CollectFragment newInstance(String keyword) {
        Bundle args = new Bundle();
        args.putString("keyword", keyword);
        CollectFragment fragment = new CollectFragment();
        fragment.setArguments(args);
        return fragment;
    }

    private String getKeyword() {
        return getArguments().getString("keyword");
    }

    @Override
    protected ViewBinding getBinding(@NonNull LayoutInflater inflater, @Nullable ViewGroup container) {
        return mBinding = FragmentCollectBinding.inflate(getLayoutInflater());
    }

    @Override
    protected void initMenu() {
        if (isHidden()) return;
        AppCompatActivity activity = (AppCompatActivity) requireActivity();
        activity.setSupportActionBar(mBinding.toolbar);
        activity.getSupportActionBar().setDisplayHomeAsUpEnabled(true);
        activity.addMenuProvider(this, getViewLifecycleOwner(), Lifecycle.State.RESUMED);
        activity.setTitle(getKeyword());
    }

    @Override
    protected void initView() {
        mScroller = new CustomScroller(this);
        setRecyclerView();
        setViewModel();
        setSites();
        setWidth();
        search();
    }

    @Override
    protected void initEvent() {
        mBinding.toolbar.setOnClickListener(v -> {
            Bundle result = new Bundle();
            result.putBoolean("edit", true);
            getParentFragmentManager().setFragmentResult("result", result);
            getParentFragmentManager().popBackStack();
        });
    }

    private void setRecyclerView() {
        mBinding.collect.setItemAnimator(null);
        mBinding.collect.setHasFixedSize(true);
        mBinding.collect.setAdapter(mCollectAdapter = new CollectAdapter(this));
        mBinding.recycler.setHasFixedSize(true);
        mBinding.recycler.addOnScrollListener(mScroller);
        mBinding.recycler.setAdapter(mSearchAdapter = new SearchAdapter(this));
        ((GridLayoutManager) (mBinding.recycler.getLayoutManager())).setSpanCount(getCount());
    }

    private void setViewModel() {
        mViewModel = new ViewModelProvider(this).get(SiteViewModel.class).init();
        // ⛔ 2026-11-06（R116）：改用 getViewLifecycleOwner()。
        //   原来用 this（Fragment 生命周期）—— onDestroyView 之后 Fragment 还活着，
        //   此时若搜索结果刚好回来，回调会去操作已经销毁的 mBinding（BaseFragment 不清空它，
        //   但 View 已 detach / 被回收）⇒ 偶发 NPE。视图级观察者能自动切断这条路径。
        mViewModel.getSearch().observe(getViewLifecycleOwner(), this::setCollect);
        mViewModel.getResult().observe(getViewLifecycleOwner(), this::setSearch);
        // b106：工具列副標題顯示「搜尋中 n／總數 站」或「已搜尋完畢」
        mViewModel.getSearchProgress().observe(getViewLifecycleOwner(), this::showProgress);
    }

    private void showProgress(int[] p) {
        if (p == null || p.length < 4 || mBinding == null) return;
        String text = p[3] == 1 ? getString(R.string.search_progress_done, p[1], p[2]) : getString(R.string.search_progress_running, p[0], p[1], p[2]);
        mBinding.toolbar.setSubtitle(text);
    }

    private void setSites() {
        // 与电视端同口径（2026-10-15 同步）：
        // ① 搜索范围始终是「全部可搜索源」，锁定与否都不限制范围；
        // ② 差别只在顺序 —— 数据源已锁定且搜索优先开关开启时，锁定的源被排到首位，
        //    它的结果因「按提交顺序追加」而天然显示在最前面（见 ElderLock#searchSites）。
        // 看劇看片的站點先搜，兒童、體育、直播、雜項排後面（Mina 2026-12-25）
        List<Site> all = ElderLock.searchSites();
        Site current = VodConfig.get().getHome();
        mSites = new java.util.ArrayList<>(com.fongmi.android.tv.api.source.SiteCategory.searchFirst(all, current));
        mSites.addAll(com.fongmi.android.tv.api.source.SiteCategory.searchRest(all, current));
        // 兜底：整个配置里一个「可搜索」的源都没有时（常见于只导入 index 类源的配置，
        // 这类源通常 searchable:0），把当前首页源也纳入搜索范围 —— 搜索请求本身与
        // searchable 无关，它只是「是否允许在搜索结果里勾选」的用户开关。
        if (mSites.isEmpty()) {
            Site home = VodConfig.get().getHome();
            if (!home.isEmpty()) mSites = Collections.singletonList(home);
        }
    }

    private void setWidth() {
        int width = 0;
        int space = ResUtil.dp2px(48);
        int maxWidth = ResUtil.getScreenWidth() / (getCount() + 1) - ResUtil.dp2px(40);
        for (Site site : mSites) width = Math.max(width, ResUtil.getTextWidth(com.fongmi.android.tv.api.source.SiteCategory.cleanName(site), 14));
        int contentWidth = width + space;
        int minWidth = ResUtil.dp2px(120);
        int finalWidth = Math.clamp(contentWidth, minWidth, Math.max(minWidth, maxWidth));
        ViewGroup.LayoutParams params = mBinding.collect.getLayoutParams();
        params.width = finalWidth;
        mBinding.collect.setLayoutParams(params);
    }

    private void search() {
        // 连首页源都取不到（配置还没装载完）时给一句明确提示并退回上一页 ——
        // 原实现直接 return，搜索结果页会停在只剩一个空壳的状态。
        if (mSites.isEmpty()) {
            // 程式剛被站點關掉重開時配置還沒載入：先等它載好再搜（ConfigWait），等不到才退回
            if (mWaited) {
                Notify.show(R.string.elder_search_no_source);
                getParentFragmentManager().popBackStack();
                return;
            }
            mWaited = true;
            com.fongmi.android.tv.utils.ConfigWait.whenReady(() -> isAdded() && !isDetached() && !isRemoving(), () -> {
                setSites();
                search();
            }, () -> {
                if (!isAdded()) return;
                Notify.show(R.string.elder_search_no_source);
                getParentFragmentManager().popBackStack();
            });
            return;
        }
        mCollectAdapter.setItems(List.of(Collect.all()), () -> mViewModel.searchAll(mSites, getKeyword()));
    }

    private int getCount() {
        int count = ResUtil.isLand(requireActivity()) ? 2 : 1;
        if (ResUtil.isPad()) count++;
        return count;
    }

    private void setCollect(Result result) {
        if (result == null || result.getList().isEmpty()) return;
        boolean favorite = com.fongmi.android.tv.api.source.Favorites.isFavorite(result.getVod().getSiteKey());
        if (mCollectAdapter.getPosition() == 0) addToAll(result.getList(), favorite);
        mCollectAdapter.add(result.getList(), favorite);
        mCollectAdapter.addSite(Collect.create(result.getList()));
    }

    /** 「全部」頁：最愛站點的結果插到最上面；使用者還停在頂端時跟著回到頂端，已往下捲就不動。 */
    private void addToAll(List<Vod> items, boolean first) {
        if (!first) {
            mSearchAdapter.addAll(items);
            return;
        }
        boolean top = !mBinding.recycler.canScrollVertically(-1);
        List<Vod> current = new java.util.ArrayList<>(items);
        current.addAll(mSearchAdapter.getItems());
        mSearchAdapter.setItems(current, () -> {
            if (top) mBinding.recycler.scrollToPosition(0);
        });
    }

    private void setSearch(Result result) {
        if (result == null) return;
        mScroller.endLoading(result);
        boolean same = !result.getList().isEmpty() && mCollectAdapter.getActivated().getSite().equals(result.getVod().getSite());
        if (same) mCollectAdapter.getActivated().getList().addAll(result.getList());
        if (same) mSearchAdapter.addAll(result.getList());
    }

    @Override
    public void onItemClick(int position, Collect item) {
        mSearchAdapter.setItems(item.getList(), () -> mBinding.recycler.scrollToPosition(0));
        mCollectAdapter.setSelected(position);
        mScroller.setPage(item.getPage());
    }

    @Override
    public void onItemClick(Vod item) {
        if (item.isFolder()) FolderActivity.start(requireActivity(), item.getSiteKey(), Result.folder(item));
        else VideoActivity.start(requireActivity(), item.getSiteKey(), item.getId(), item.getName(), item.getPic());
    }

    @Override
    public boolean onLoadMore(String page) {
        Collect activated = mCollectAdapter.getActivated();
        if ("all".equals(activated.getSite().getKey())) return false;
        mViewModel.searchContent(activated.getSite(), getKeyword(), false, page);
        activated.setPage(Integer.parseInt(page));
        return true;
    }

    /** 累计条目已达分页上限：只提示一次。 */
    @Override
    public void onLimitReached() {
        Notify.show(R.string.list_no_more);
    }

    @Override
    public void onCreateMenu(@NonNull Menu menu, @NonNull MenuInflater menuInflater) {
    }

    @Override
    public boolean onMenuItemSelected(@NonNull MenuItem menuItem) {
        if (menuItem.getItemId() == android.R.id.home) requireActivity().getOnBackPressedDispatcher().onBackPressed();
        return true;
    }

    @Override
    public void onHiddenChanged(boolean hidden) {
        if (hidden) requireActivity().removeMenuProvider(this);
        else initMenu();
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        mViewModel.stopSearch();
        requireActivity().removeMenuProvider(this);
    }
}
