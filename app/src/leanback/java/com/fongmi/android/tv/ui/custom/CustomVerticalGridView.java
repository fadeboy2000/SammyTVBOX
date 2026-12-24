package com.fongmi.android.tv.ui.custom;

import android.content.Context;
import android.graphics.Rect;
import android.util.AttributeSet;
import android.view.KeyEvent;
import android.view.View;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.leanback.widget.VerticalGridView;

import com.fongmi.android.tv.utils.KeyUtil;
import com.fongmi.android.tv.utils.TouchGridAlign;

import java.util.ArrayList;

/**
 * 分类页与搜索结果页共用的海报网格。
 *
 * <p>2026-10-12 定案：<b>移除「收起 header」机制</b>。原先在构造期注册的
 * {@code OnChildViewHolderSelectedListener} 会在「焦点进入网格后按向下走到第 2 行」时把
 * {@code setHeader(...)} 传进来的视图（Activity 级的结果标题 + 站源行）设成 {@code GONE}，
 * 按向上回到第 1 行再设回 {@code VISIBLE}。这两个视图是 {@code pager} 的上方兄弟节点，
 * {@code GONE} 会让高度归零、下方海报网格整体上移，{@code VISIBLE} 又整体下移 ——
 * 表现为「站源行与封面列表第一行的上下间距在切换站源时跳变」。
 *
 * <p>改为方案「恒显」：结果标题与站源行始终显示，网格位置恒定（零位移、零留白），
 * 站源也随时可见可切。因此 {@code hideHeader}/{@code showHeader}/{@code isHeaderVisible}
 * 与 {@code pressUp}/{@code pressDown} 两个粘滞标志一并删除。
 *
 * <p>保留的能力：网格内按 BACK 先把列表滚回顶部（{@code moveToTop}），再按一次才退出页面 ——
 * 与改动前一致（原实现里的 {@code requestFocus()} 目标是 Activity 的站源行，header 收起时
 * 该视图是 GONE 本来就拿不到焦点，故「焦点留在网格」是既有行为，未回归）。
 */
public class CustomVerticalGridView extends VerticalGridView {

    private boolean moveTop;

    public CustomVerticalGridView(@NonNull Context context) {
        this(context, null);
    }

    public CustomVerticalGridView(@NonNull Context context, @Nullable AttributeSet attrs) {
        this(context, attrs, 0);
    }

    public CustomVerticalGridView(@NonNull Context context, @Nullable AttributeSet attrs, int defStyle) {
        super(context, attrs, defStyle);
        setMoveTop(true);
        TouchGridAlign.attach(this);
    }

    public void setMoveTop(boolean moveTop) {
        this.moveTop = moveTop;
    }

    @Override
    public boolean dispatchKeyEvent(@NonNull KeyEvent event) {
        if (!KeyUtil.isActionDown(event)) return super.dispatchKeyEvent(event);
        if (KeyUtil.isBackKey(event)) return moveTop && moveToTop();
        if (isFocused() && rescueFocus()) return true;
        return super.dispatchKeyEvent(event);
    }

    /** 裡面沒有影片時不接焦點，不然畫面上看不到選到哪裡，方向鍵也沒反應。 */
    private boolean isBlank() {
        return getAdapter() == null || getAdapter().getItemCount() == 0;
    }

    @Override
    public boolean requestFocus(int direction, Rect previous) {
        return !isBlank() && super.requestFocus(direction, previous);
    }

    @Override
    public void addFocusables(ArrayList<View> views, int direction, int focusableMode) {
        if (!isBlank()) super.addFocusables(views, direction, focusableMode);
    }

    @Override
    protected void onFocusChanged(boolean gainFocus, int direction, @Nullable Rect previous) {
        super.onFocusChanged(gainFocus, direction, previous);
        if (gainFocus) post(this::rescueFocus);
    }

    /**
     * 焦點落在整個網格上、而不是某一部影片（2026-12-24 反覆測試：從播放頁回來後快按方向鍵）：
     * 畫面上沒有任何一格被選取，方向鍵和確定都沒有反應。把焦點還給目前選取的那一列，沒有就給看得到的第一列。
     */
    private boolean rescueFocus() {
        if (!isFocused() || getChildCount() == 0 || getLayoutManager() == null) return false;
        View selected = getLayoutManager().findViewByPosition(getSelectedPosition());
        boolean done = selected != null && selected.requestFocus();
        for (int i = 0; i < getChildCount() && !done; i++) done = getChildAt(i).requestFocus();
        com.fongmi.android.tv.api.source.StressTest.event("rescueFocus " + done);
        return done;
    }

    public boolean moveToTop() {
        if (getSelectedPosition() == 0 || getAdapter() == null || getAdapter().getItemCount() == 0) return false;
        scrollToPosition(0);
        return true;
    }
}
