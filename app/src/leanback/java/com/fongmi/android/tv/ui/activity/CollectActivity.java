package com.fongmi.android.tv.ui.activity;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import androidx.fragment.app.FragmentManager;
import androidx.fragment.app.FragmentTransaction;
import androidx.leanback.widget.OnChildViewHolderSelectedListener;
import androidx.lifecycle.ViewModelProvider;
import androidx.recyclerview.widget.RecyclerView;
import androidx.viewbinding.ViewBinding;
import androidx.viewpager.widget.PagerAdapter;
import androidx.viewpager.widget.ViewPager;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.Product;
import com.fongmi.android.tv.R;
import com.fongmi.android.tv.api.config.VodConfig;
import com.fongmi.android.tv.bean.Collect;
import com.fongmi.android.tv.bean.Site;
import com.fongmi.android.tv.databinding.ActivityCollectBinding;
import com.fongmi.android.tv.model.SiteViewModel;
import com.fongmi.android.tv.setting.Setting;
import com.fongmi.android.tv.ui.adapter.CollectAdapter;
import com.fongmi.android.tv.ui.base.BaseActivity;
import com.fongmi.android.tv.ui.fragment.CollectFragment;
import com.fongmi.android.tv.utils.ElderLock;
import com.fongmi.android.tv.utils.Notify;
import com.fongmi.android.tv.utils.TouchGridAlign;
import com.google.gson.reflect.TypeToken;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

public class CollectActivity extends BaseActivity {

    private ActivityCollectBinding mBinding;
    private CollectAdapter mAdapter;
    private SiteViewModel mViewModel;
    private List<Site> mSites;
    /** 還沒搜的其他類別站點（兒童、體育、直播、雜項）：按「也搜其他類別」才搜，第一輪完全沒結果就自動搜。 */
    private List<Site> mRest = Collections.emptyList();
    private int mBaseTotal;
    private int mBaseHits;
    private boolean mWaited;
    private boolean mInserting;
    private View mOldView;

    public static void start(Activity activity, String keyword) {
        Intent intent = new Intent(activity, CollectActivity.class);
        intent.putExtra("keyword", keyword);
        activity.startActivity(intent);
    }

    private CollectFragment getFragment() {
        return (CollectFragment) mBinding.pager.getAdapter().instantiateItem(mBinding.pager, 0);
    }

    private String getKeyword() {
        return getIntent().getStringExtra("keyword");
    }

    @Override
    protected ViewBinding getBinding() {
        return mBinding = ActivityCollectBinding.inflate(getLayoutInflater());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        getIntent().putExtras(intent);
        mAdapter.clear();
        setSites();
        removeFragments();
        setPager();
        search();
    }

    @Override
    protected void initView(Bundle savedInstanceState) {
        setRecyclerView();
        setViewModel();
        saveKeyword();
        setSites();
        removeFragments();
        setPager();
        search();
    }

    @Override
    protected void initEvent() {
        updateViewMode();
        mBinding.searchMore.setOnClickListener(v -> searchMore());
        mBinding.viewMode.setOnClickListener(v -> {
            com.fongmi.android.tv.utils.TextList.toggle();
            updateViewMode();
            for (androidx.fragment.app.Fragment fragment : getSupportFragmentManager().getFragments()) {
                if (fragment instanceof com.fongmi.android.tv.ui.fragment.CollectFragment collect) collect.rebuild();
            }
        });
        mBinding.pager.addOnPageChangeListener(new ViewPager.SimpleOnPageChangeListener() {
            @Override
            public void onPageSelected(int position) {
                // 前面插入最愛站點的分頁：頁碼變了但畫面沒換，不能把焦點從影片上搶走
                if (mInserting) return;
                mBinding.recycler.setSelectedPosition(position);
                mBinding.recycler.requestFocus();
            }
        });
        mBinding.recycler.addOnChildViewHolderSelectedListener(new OnChildViewHolderSelectedListener() {
            @Override
            public void onChildViewHolderSelected(@NonNull RecyclerView parent, @Nullable RecyclerView.ViewHolder child, int position, int subposition) {
                onChildSelected(child);
            }
        });
    }

    /** 按鈕文字顯示「按下去會變成什麼」。 */
    private void updateViewMode() {
        mBinding.viewMode.setText(com.fongmi.android.tv.utils.TextList.isOn() ? R.string.search_view_poster : R.string.search_view_text);
    }

    private void setRecyclerView() {
        // 间距走 Product.gap(this)（Activity 侧 density），与首页行间距 / 封面网格同源；
        // ResUtil.dp2px 是 Application 侧，档位越高越挤。
        mBinding.recycler.setHorizontalSpacing(Product.gap(this));
        mBinding.recycler.setRowHeight(ViewGroup.LayoutParams.WRAP_CONTENT);
        TouchGridAlign.attach(mBinding.recycler);
        mBinding.recycler.setAdapter(mAdapter = new CollectAdapter());
    }

    private void setViewModel() {
        mViewModel = new ViewModelProvider(this).get(SiteViewModel.class);
        mViewModel.getSearch().observe(this, result -> {
            // 只有資料夾、沒有影片可列的站點不開分頁：進去是空白的，方向鍵按下去就沒有反應（2026-12-24 反覆測試）
            if (CollectFragment.playable(result.getList()).isEmpty()) return;
            getFragment().addVideo(result.getList());
            mAdapter.add(Collect.create(result.getList()));
            mInserting = true;
            mBinding.pager.getAdapter().notifyDataSetChanged();
            mInserting = false;
        });
        // b106：標題列顯示「搜尋中 n／總數 站」或「已搜尋完畢」
        mViewModel.getSearchProgress().observe(this, this::showProgress);
    }

    private void showProgress(int[] p) {
        if (p == null || p.length < 4 || mBinding == null) return;
        if (p[3] == 1) mBinding.result.setText(getString(R.string.collect_result_done, getKeyword(), mBaseTotal + p[1], mBaseHits + p[2]));
        else mBinding.result.setText(getString(R.string.collect_result_running, getKeyword(), mBaseTotal + p[0], mBaseTotal + p[1]));
        if (p[3] != 1 || mRest.isEmpty()) return;
        mBaseTotal = p[1];
        mBaseHits = p[2];
        if (p[2] == 0) searchMore();
        else {
            mBinding.searchMore.setText(getString(R.string.search_more_sites, mRest.size()));
            mBinding.searchMore.setVisibility(android.view.View.VISIBLE);
        }
    }

    private void searchMore() {
        if (mRest.isEmpty()) return;
        List<Site> sites = mRest;
        mRest = Collections.emptyList();
        if (mBinding.searchMore.hasFocus()) mBinding.viewMode.requestFocus();
        mBinding.searchMore.setVisibility(android.view.View.GONE);
        mBinding.result.setText(getString(R.string.collect_result_running, getKeyword(), mBaseTotal, mBaseTotal + sites.size()));
        mViewModel.searchAll(sites, getKeyword());
    }

    private void saveKeyword() {
        List<String> items = Setting.getKeyword().isEmpty() ? new ArrayList<>() : App.gson().fromJson(Setting.getKeyword(), TypeToken.getParameterized(List.class, String.class).getType());
        items.remove(getKeyword());
        items.add(0, getKeyword());
        if (items.size() > 9) items.remove(9);
        Setting.putKeyword(App.gson().toJson(items));
    }

    private void setSites() {
        // 搜索范围与原生一致：始终是「全部可搜索源」。
        // 唯一差别是顺序 —— 数据源已锁定且搜索优先开关开启时，锁定的源被排到首位，
        // 它的结果因「按提交顺序追加」而天然显示在最前面（见 ElderLock#searchSites）。
        List<Site> all = ElderLock.searchSites();
        Site current = VodConfig.get().getHome();
        mSites = com.fongmi.android.tv.api.source.SiteCategory.searchFirst(all, current);
        mRest = com.fongmi.android.tv.api.source.SiteCategory.searchRest(all, current);
        mBaseTotal = mBaseHits = 0;
        mBinding.searchMore.setVisibility(android.view.View.GONE);
        // 兜底（2026-10-15）：整个配置里一个「可搜索」的源都没有时（常见于只导入 index 类源的配置，
        // 这类源通常 searchable:0），把当前首页源也纳入搜索范围。
        // 搜索请求本身与 searchable 无关 —— 它只是「是否允许在搜索结果里勾选」的用户开关，
        // 置 0 的源照样能正常发起搜索。没有这一步，老人点「快速搜索」只会看到一个空白页。
        if (mSites.isEmpty()) {
            Site home = VodConfig.get().getHome();
            if (!home.isEmpty()) mSites = Collections.singletonList(home);
        }
    }

    /** 頁面被系統重建、或換片名重搜時，先前的結果分頁已經沒有對應的站點：移除，不要留在畫面後面。 */
    private void removeFragments() {
        FragmentManager manager = getSupportFragmentManager();
        if (manager.getFragments().isEmpty()) return;
        FragmentTransaction transaction = manager.beginTransaction();
        for (Fragment fragment : manager.getFragments()) if (fragment instanceof CollectFragment) transaction.remove(fragment);
        transaction.commitNowAllowingStateLoss();
    }

    private void setPager() {
        mBinding.pager.setAdapter(new PageAdapter(getSupportFragmentManager()));
    }

    private void search() {
        // 连首页源都取不到（配置还没装载完）时给一句明确提示并退回上一页。
        // 原实现直接 return：pager 一个 fragment 都不会建，紧随其后的 getFragment() 取
        // position 0 会抛异常闪退 —— 空白页和闪退都不能留给老人。
        if (mSites.isEmpty()) {
            // 程式剛被站點關掉重開時配置還沒載入：先等它載好再搜（ConfigWait），等不到才退回
            if (mWaited) {
                Notify.show(R.string.elder_search_no_source);
                finish();
                return;
            }
            mWaited = true;
            com.fongmi.android.tv.utils.ConfigWait.whenReady(() -> !isFinishing() && !isDestroyed(), () -> {
                setSites();
                search();
            }, () -> {
                Notify.show(R.string.elder_search_no_source);
                finish();
            });
            return;
        }
        com.fongmi.android.tv.utils.SearchResume.begin(getKeyword());
        mAdapter.add(Collect.all());
        mBinding.pager.getAdapter().notifyDataSetChanged();
        mBinding.result.setText(getString(R.string.collect_result_running, getKeyword(), 0, mSites.size()));
        // b106：完整搜尋，所有站點都會搜到（以前 60 秒後沒輪到的站就略過）
        mViewModel.searchAll(mSites, getKeyword());
    }

    private void onChildSelected(@Nullable RecyclerView.ViewHolder child) {
        if (mOldView != null) mOldView.setSelected(false);
        if ((mOldView = child != null ? child.itemView : null) == null) return;
        mOldView.setSelected(true);
        App.post(mRunnable, 100);
    }

    private final Runnable mRunnable = new Runnable() {
        @Override
        public void run() {
            mBinding.pager.setCurrentItem(mBinding.recycler.getSelectedPosition());
        }
    };

    @Override
    protected void onBackInvoked() {
        mViewModel.stopSearch();
        super.onBackInvoked();
    }

    @Override
    protected void onDestroy() {
        if (isFinishing()) com.fongmi.android.tv.utils.SearchResume.end();
        super.onDestroy();
    }

    /**
     * 分頁跟著 {@link Collect} 走，不跟著位置走：最愛站點的分頁會插到前面，
     * FragmentStatePagerAdapter 以位置記 fragment，中間插入後會顯示到別的站點。
     */
    class PageAdapter extends PagerAdapter {

        private final Map<Collect, Fragment> fragments = new IdentityHashMap<>();
        private final FragmentManager fm;
        private FragmentTransaction transaction;
        private Fragment primary;

        PageAdapter(@NonNull FragmentManager fm) {
            this.fm = fm;
        }

        @Override
        public int getCount() {
            return mAdapter.getItemCount();
        }

        @NonNull
        @Override
        public Object instantiateItem(@NonNull ViewGroup container, int position) {
            Collect item = mAdapter.get(position);
            Fragment fragment = fragments.get(item);
            if (fragment != null) return fragment;
            fragment = CollectFragment.newInstance(getKeyword(), item);
            fragment.setMenuVisibility(false);
            fragment.setUserVisibleHint(false);
            fragments.put(item, fragment);
            if (transaction == null) transaction = fm.beginTransaction();
            transaction.add(container.getId(), fragment);
            return fragment;
        }

        @Override
        public int getItemPosition(@NonNull Object object) {
            for (Map.Entry<Collect, Fragment> entry : fragments.entrySet()) {
                if (entry.getValue() != object) continue;
                int index = mAdapter.indexOf(entry.getKey());
                return index < 0 ? POSITION_NONE : index;
            }
            return POSITION_NONE;
        }

        @Override
        public void setPrimaryItem(@NonNull ViewGroup container, int position, @NonNull Object object) {
            Fragment fragment = (Fragment) object;
            if (fragment == primary) return;
            if (primary != null) {
                primary.setMenuVisibility(false);
                primary.setUserVisibleHint(false);
            }
            fragment.setMenuVisibility(true);
            fragment.setUserVisibleHint(true);
            primary = fragment;
        }

        @Override
        public void finishUpdate(@NonNull ViewGroup container) {
            if (transaction == null) return;
            FragmentTransaction current = transaction;
            transaction = null;
            current.commitNowAllowingStateLoss();
        }

        @Override
        public boolean isViewFromObject(@NonNull View view, @NonNull Object object) {
            return ((Fragment) object).getView() == view;
        }

        @Override
        public void destroyItem(@NonNull ViewGroup container, int position, @NonNull Object object) {
        }
    }
}
