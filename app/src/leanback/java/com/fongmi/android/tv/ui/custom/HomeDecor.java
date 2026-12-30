package com.fongmi.android.tv.ui.custom;

import android.app.Activity;
import android.content.Context;
import android.content.ContextWrapper;
import android.graphics.Typeface;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.ViewTreeObserver;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.appcompat.widget.LinearLayoutCompat;
import androidx.core.content.ContextCompat;
import androidx.core.widget.TextViewCompat;
import androidx.leanback.widget.ItemBridgeAdapter;
import androidx.recyclerview.widget.RecyclerView;

import com.fongmi.android.tv.Product;
import com.fongmi.android.tv.R;
import com.fongmi.android.tv.bean.Func;
import com.fongmi.android.tv.bean.Vod;
import com.fongmi.android.tv.databinding.ActivityHomeBinding;
import com.fongmi.android.tv.ui.activity.HomeActivity;
import com.fongmi.android.tv.ui.presenter.FuncPresenter;
import com.fongmi.android.tv.utils.ImgUtil;
import com.fongmi.android.tv.utils.UiStyle;

import java.util.ArrayList;
import java.util.List;

/**
 * 首頁依介面風格換擺法（只有電視版）。
 *
 * <ul>
 *   <li>昭和復古電視：影片放進木頭電視的螢幕裡；直播/搜尋/收藏/歷史/設定與四顆小按鈕（海報模式、換倉口、換站點、重新整理）
 *       移到右邊「控制面板」，上面有兩顆裝飾旋鈕。</li>
 *   <li>電影院之夜：標題列變跑馬燈招牌；功能按鈕在左邊「售票口」；上方「今日上映」大圖跟著選到的影片換。</li>
 *   <li>魔法・學院：按鈕是左邊「魔藥櫃」的瓶子；上方水晶球「預言」選到的影片。</li>
 *   <li>愛情・信箱：按鈕是右邊「情書信箱」的信封；上面顯示選到影片的「緣分指數」。</li>
 *   <li>其他風格：版面不變，只換外觀（繪本森林的樹葉、學習教室的小按鈕在這裡套；樹洞、木牌、拍立得、課本、印章在各 Presenter 裡）。</li>
 * </ul>
 *
 * <p>穩定性原則：側邊面板的按鈕就是原本那一組（同一份 Func 清單、點了走同一個 onItemClick），
 * 原本首頁頂端的功能列此時不放進列表；HomeActivity 裡所有「回到功能列」的地方都改成回到面板第一顆。
 * 遙控器：在影片列最右（復古）/最左（電影院）再按一下就進面板，面板往回按就回到剛剛的影片。</p>
 */
public class HomeDecor {

    private final Activity activity;
    private final ActivityHomeBinding binding;
    private final FuncPresenter.OnClickListener listener;
    private final int style;
    private final List<View> funcViews = new ArrayList<>();
    private LinearLayout panel;
    private LinearLayout funcBox;
    private ImageView heroImage;
    private TextView heroName;
    private TextView heroInfo;
    private TextView heroHint;
    private Vod heroVod;
    private ViewTreeObserver.OnGlobalFocusChangeListener focusWatcher;

    public static HomeDecor create(Activity activity, ActivityHomeBinding binding, FuncPresenter.OnClickListener listener) {
        HomeDecor decor = new HomeDecor(activity, binding, listener);
        try {
            decor.build();
        } catch (Throwable e) {
            // 版面裝飾絕不能讓首頁開不起來：出錯就收起面板、退回原本的功能列（hasPanel() 會是 false）
            e.printStackTrace();
            if (decor.panel != null) decor.panel.setVisibility(View.GONE);
            decor.panel = null;
            decor.funcBox = null;
        }
        return decor;
    }

    private HomeDecor(Activity activity, ActivityHomeBinding binding, FuncPresenter.OnClickListener listener) {
        this.activity = activity;
        this.binding = binding;
        this.listener = listener;
        this.style = UiStyle.get();
    }

    /** 首頁側邊面板佔掉的寬度（px），封面寬度要扣掉它，不然一行放不下。其他頁面回傳 0。 */
    public static int reserve(Context context) {
        if (!(findActivity(context) instanceof HomeActivity)) return 0;
        return switch (UiStyle.get()) {
            case UiStyle.RETRO -> Product.gap(context, 236);
            case UiStyle.CINEMA -> Product.gap(context, 218);
            case UiStyle.MAGIC -> Product.gap(context, 206);
            case UiStyle.LOVE -> Product.gap(context, 240);
            case UiStyle.MINIMAL -> Product.gap(context, 292);
            default -> 0;
        };
    }

    private static Activity findActivity(Context context) {
        while (context instanceof ContextWrapper) {
            if (context instanceof Activity a) return a;
            context = ((ContextWrapper) context).getBaseContext();
        }
        return null;
    }

    public boolean hasPanel() {
        return panel != null;
    }

    private int dp(int value) {
        return Product.gap(activity, value);
    }

    private void build() {
        switch (style) {
            case UiStyle.RETRO -> buildRetro();
            case UiStyle.CINEMA -> buildCinema();
            case UiStyle.FOREST -> {
                for (TextView pill : pills()) pill.setBackgroundResource(R.drawable.selector_forest_leaf);
            }
            case UiStyle.STUDY -> stylePills(R.drawable.selector_study_pill, R.color.study_pill_text);
            case UiStyle.MAGIC -> buildMagic();
            case UiStyle.LOVE -> buildLove();
            case UiStyle.MINIMAL -> buildMinimal();
            default -> {
            }
        }
    }

    /** 右邊放面板的風格（復古電視、愛情信箱）；其他有面板的放左邊（電影院、魔法學院）。 */
    private boolean panelRight() {
        return style == UiStyle.RETRO || style == UiStyle.LOVE;
    }

    private void stylePills(int background, int textColor) {
        for (TextView pill : pills()) {
            pill.setBackgroundResource(background);
            pill.setTextColor(ContextCompat.getColorStateList(activity, textColor));
        }
    }

    private TextView[] pills() {
        return new TextView[]{binding.viewMode, binding.switchSource, binding.switchSite, binding.refresh};
    }

    // ---------------------------------------------------------------- 昭和復古電視

    private void buildRetro() {
        LinearLayout body = replaceContentWithBody();
        body.setPadding(dp(12), dp(2), dp(12), dp(12));
        binding.toolbar.setPadding(dp(20), dp(10), dp(20), dp(6));

        FrameLayout bezel = new FrameLayout(activity);
        bezel.setBackgroundResource(R.drawable.retro_bezel);
        FrameLayout screen = new FrameLayout(activity);
        screen.setBackgroundResource(R.drawable.retro_screen);
        screen.setPadding(dp(6), dp(6), dp(6), dp(6));
        screen.addView(binding.contentArea, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        bezel.addView(screen, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        binding.recycler.setPadding(dp(12), binding.recycler.getPaddingTop(), dp(12), binding.recycler.getPaddingBottom());
        body.addView(bezel, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));

        panel = new LinearLayout(activity);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setBackgroundResource(R.drawable.retro_panel);
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(dp(180), ViewGroup.LayoutParams.MATCH_PARENT);
        plp.setMarginStart(dp(12));
        body.addView(panel, plp);

        LinearLayout knobs = new LinearLayout(activity);
        knobs.setGravity(Gravity.CENTER);
        for (int i = 0; i < 2; i++) {
            ImageView knob = new ImageView(activity);
            knob.setImageResource(R.drawable.retro_knob);
            knob.setRotation(i == 0 ? -30 : 60);
            LinearLayout.LayoutParams klp = new LinearLayout.LayoutParams(dp(40), dp(40));
            klp.setMargins(dp(12), 0, dp(12), 0);
            knobs.addView(knob, klp);
        }
        panel.addView(knobs, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(46)));

        funcBox = new LinearLayout(activity);
        funcBox.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams flp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        flp.setMargins(0, dp(4), 0, dp(6));
        panel.addView(funcBox, flp);

        // 標題列有 animateLayoutChanges：移走的按鈕會先留在「消失動畫」裡、還掛著舊的 parent，
        // 這時加到面板會丟 IllegalStateException（b53~b58 的面板因此沒建成）。先關掉動畫再搬。
        binding.toolbar.setLayoutTransition(null);
        TextView[] pills = pills();
        for (int row = 0; row < 2; row++) {
            LinearLayout line = new LinearLayout(activity);
            for (int col = 0; col < 2; col++) {
                TextView pill = pills[row * 2 + col];
                detach(pill);
                pill.setBackgroundResource(R.drawable.selector_retro_small);
                pill.setTextColor(ContextCompat.getColorStateList(activity, R.color.retro_small_text));
                pill.setPadding(dp(4), 0, dp(4), 0);
                pill.setMinWidth(0);
                pill.setNextFocusDownId(View.NO_ID);
                TextViewCompat.setAutoSizeTextTypeUniformWithConfiguration(pill, 9, 16, 1, TypedValue.COMPLEX_UNIT_SP);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(38), 1f);
                lp.setMargins(dp(3), dp(3), dp(3), dp(3));
                line.addView(pill, lp);
            }
            panel.addView(line, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }
    }

    // ---------------------------------------------------------------- 電影院之夜

    private void buildCinema() {
        LinearLayoutCompat.LayoutParams tlp = (LinearLayoutCompat.LayoutParams) binding.toolbar.getLayoutParams();
        tlp.setMargins(dp(40), dp(10), dp(28), dp(6));
        binding.toolbar.setLayoutParams(tlp);
        binding.toolbar.setBackgroundResource(R.drawable.cinema_marquee);
        binding.toolbar.setPadding(dp(18), dp(14), dp(18), dp(14));
        for (TextView pill : pills()) {
            pill.setBackgroundResource(R.drawable.selector_cinema_pill);
            pill.setTextColor(ContextCompat.getColorStateList(activity, R.color.cinema_btn_text));
        }

        LinearLayout body = replaceContentWithBody();
        body.setPadding(dp(40), dp(4), dp(28), dp(10));

        panel = new LinearLayout(activity);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setBackgroundResource(R.drawable.cinema_rail);
        panel.setPadding(dp(10), dp(8), dp(10), dp(10));
        body.addView(panel, new LinearLayout.LayoutParams(dp(140), ViewGroup.LayoutParams.MATCH_PARENT));

        TextView booth = new TextView(activity);
        booth.setText(R.string.home_ticket_booth);
        booth.setGravity(Gravity.CENTER);
        booth.setTextColor(0xFFF5C542);
        booth.setTypeface(Typeface.SERIF, Typeface.BOLD);
        booth.setTextSize(TypedValue.COMPLEX_UNIT_PX, activity.getResources().getDimension(R.dimen.ag_text_body));
        panel.addView(booth, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(34)));

        funcBox = new LinearLayout(activity);
        funcBox.setOrientation(LinearLayout.VERTICAL);
        panel.addView(funcBox, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        LinearLayout right = new LinearLayout(activity);
        right.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
        rlp.setMarginStart(dp(10));
        body.addView(right, rlp);
        right.addView(buildHero(), new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(190)));
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        clp.topMargin = dp(4);
        right.addView(binding.contentArea, clp);
        watchFocus();
    }

    private View buildHero() {
        boolean magic = style == UiStyle.MAGIC;
        FrameLayout hero = new FrameLayout(activity);
        hero.setBackgroundResource(magic ? R.drawable.magic_hero_bg : R.drawable.cinema_hero_bg);
        hero.setPadding(dp(18), dp(12), dp(14), dp(12));
        if (magic) {
            ImageView orb = new ImageView(activity);
            orb.setImageResource(R.drawable.magic_orb);
            orb.setScaleType(ImageView.ScaleType.FIT_CENTER);
            hero.addView(orb, new FrameLayout.LayoutParams(dp(110), ViewGroup.LayoutParams.MATCH_PARENT, Gravity.START));
        }
        heroImage = new ImageView(activity);
        heroImage.setScaleType(ImageView.ScaleType.CENTER_CROP);
        heroImage.setVisibility(View.GONE);
        hero.addView(heroImage, new FrameLayout.LayoutParams(dp(120), ViewGroup.LayoutParams.MATCH_PARENT, Gravity.END));

        LinearLayout text = new LinearLayout(activity);
        text.setOrientation(LinearLayout.VERTICAL);
        text.setGravity(Gravity.CENTER_VERTICAL);
        FrameLayout.LayoutParams tlp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        tlp.setMarginEnd(dp(136));
        if (magic) tlp.setMarginStart(dp(126));
        hero.addView(text, tlp);

        float body = activity.getResources().getDimension(R.dimen.ag_text_body);
        float title = activity.getResources().getDimension(R.dimen.ag_text_title);
        TextView tag = heroText(body * 0.85f, magic ? 0xFFF6D77A : 0xFFF5C542, false);
        tag.setText(magic ? R.string.home_orb_tag : R.string.home_now_showing);
        text.addView(tag);
        heroName = heroText(title * 1.15f, 0xFFFFF4DC, true);
        heroName.setTypeface(Typeface.SERIF, Typeface.BOLD);
        heroName.setText(magic ? R.string.home_orb_hint : R.string.home_hero_hint);
        heroName.setTextSize(TypedValue.COMPLEX_UNIT_PX, body);
        text.addView(heroName);
        heroInfo = heroText(body * 0.9f, 0xFFD9CBB0, false);
        heroInfo.setVisibility(View.GONE);
        text.addView(heroInfo);
        heroHint = heroText(body * 0.85f, 0xFFF5C542, false);
        heroHint.setText(R.string.home_hero_ok);
        heroHint.setVisibility(View.GONE);
        text.addView(heroHint);
        return hero;
    }

    private TextView heroText(float px, int color, boolean bold) {
        TextView view = new TextView(activity);
        view.setTextSize(TypedValue.COMPLEX_UNIT_PX, px);
        view.setTextColor(color);
        view.setSingleLine(true);
        view.setEllipsize(TextUtils.TruncateAt.END);
        if (bold) view.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        return view;
    }

    private void onFocusMoved(View focused) {
        if (focused == null || !isIn(focused, binding.recycler)) return;
        Vod vod = findVod(focused);
        if (vod == null || vod == heroVod) return;
        heroVod = vod;
        if (fateHearts != null) {
            fateHearts.setText(fate(vod.getName()));
            fateName.setText(vod.getName());
            return;
        }
        if (heroName == null) return;
        float title = activity.getResources().getDimension(R.dimen.ag_text_title);
        heroName.setTextSize(TypedValue.COMPLEX_UNIT_PX, title * 1.15f);
        heroName.setText(style == UiStyle.MAGIC ? activity.getString(R.string.home_orb_name, vod.getName()) : vod.getName());
        String info = join(vod.getRemarks(), vod.getSiteName());
        heroInfo.setText(info);
        heroInfo.setVisibility(TextUtils.isEmpty(info) ? View.GONE : View.VISIBLE);
        heroHint.setVisibility(View.VISIBLE);
        if (TextUtils.isEmpty(vod.getPic())) {
            heroImage.setVisibility(View.GONE);
        } else {
            heroImage.setVisibility(View.VISIBLE);
            ImgUtil.load(vod.getName(), vod.getPic(), heroImage, true, dp(120), dp(166));
        }
    }

    private static String join(String a, String b) {
        a = a == null ? "" : a.trim();
        b = b == null ? "" : b.trim();
        if (a.isEmpty()) return b;
        if (b.isEmpty()) return a;
        return a + "　·　" + b;
    }

    private static Vod findVod(View view) {
        View child = view;
        ViewParent parent = view.getParent();
        while (parent instanceof View) {
            if (parent instanceof RecyclerView rv) {
                RecyclerView.ViewHolder holder = rv.getChildViewHolder(child);
                if (holder instanceof ItemBridgeAdapter.ViewHolder bridge && bridge.getItem() instanceof Vod vod) return vod;
                return null;
            }
            child = (View) parent;
            parent = parent.getParent();
        }
        return null;
    }

    // ---------------------------------------------------------------- 魔法・學院

    private void buildMagic() {
        stylePills(R.drawable.selector_magic_pill, R.color.magic_pill_text);
        LinearLayout body = replaceContentWithBody();
        body.setPadding(dp(24), dp(4), dp(24), dp(10));

        panel = new LinearLayout(activity);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setBackgroundResource(R.drawable.magic_shelf);
        panel.setPadding(dp(10), dp(8), dp(10), dp(10));
        body.addView(panel, new LinearLayout.LayoutParams(dp(140), ViewGroup.LayoutParams.MATCH_PARENT));
        panel.addView(panelTitle(R.string.home_potion_shelf, 0xFFF6D77A), new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(34)));
        funcBox = new LinearLayout(activity);
        funcBox.setOrientation(LinearLayout.VERTICAL);
        panel.addView(funcBox, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        LinearLayout right = new LinearLayout(activity);
        right.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
        rlp.setMarginStart(dp(10));
        body.addView(right, rlp);
        right.addView(buildHero(), new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(170)));
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        clp.topMargin = dp(4);
        right.addView(binding.contentArea, clp);
        watchFocus();
    }

    private TextView panelTitle(int text, int color) {
        TextView title = new TextView(activity);
        title.setText(text);
        title.setGravity(Gravity.CENTER);
        title.setTextColor(color);
        title.setTypeface(Typeface.SERIF, Typeface.BOLD);
        title.setTextSize(TypedValue.COMPLEX_UNIT_PX, activity.getResources().getDimension(R.dimen.ag_text_body));
        return title;
    }

    // ---------------------------------------------------------------- 愛情・信箱

    private TextView fateHearts;
    private TextView fateName;

    private void buildLove() {
        stylePills(R.drawable.selector_love_pill, R.color.love_pill_text);
        LinearLayout body = replaceContentWithBody();
        body.setPadding(dp(12), dp(2), dp(12), dp(12));

        FrameLayout area = new FrameLayout(activity);
        area.setBackgroundResource(R.drawable.love_area);
        area.setPadding(dp(6), dp(6), dp(6), dp(6));
        area.addView(binding.contentArea, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        body.addView(area, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));

        panel = new LinearLayout(activity);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setBackgroundResource(R.drawable.love_box);
        panel.setPadding(dp(10), dp(8), dp(10), dp(10));
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(dp(180), ViewGroup.LayoutParams.MATCH_PARENT);
        plp.setMarginStart(dp(12));
        body.addView(panel, plp);
        panel.addView(panelTitle(R.string.home_love_box, 0xFFFFFFFF), new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(32)));

        LinearLayout fate = new LinearLayout(activity);
        fate.setOrientation(LinearLayout.VERTICAL);
        fate.setGravity(Gravity.CENTER);
        fate.setBackgroundResource(R.drawable.love_fate);
        fate.setPadding(dp(6), dp(4), dp(6), dp(4));
        float small = activity.getResources().getDimension(R.dimen.ag_text_body) * 0.72f;
        TextView tag = heroText(small, 0xFFB83B5E, false);
        tag.setText(R.string.home_fate);
        tag.setGravity(Gravity.CENTER);
        fate.addView(tag);
        fateHearts = heroText(small * 1.3f, 0xFFE2557B, false);
        fateHearts.setText(fate(null).replace('♥', '♡'));
        fateHearts.setGravity(Gravity.CENTER);
        fate.addView(fateHearts);
        fateName = heroText(small, 0xFF8A6A76, false);
        fateName.setText(R.string.home_fate_hint);
        fateName.setGravity(Gravity.CENTER);
        fate.addView(fateName);
        LinearLayout.LayoutParams fl = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        fl.bottomMargin = dp(4);
        panel.addView(fate, fl);

        funcBox = new LinearLayout(activity);
        funcBox.setOrientation(LinearLayout.VERTICAL);
        panel.addView(funcBox, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        watchFocus();
    }

    /** 同一部片每次都一樣的緣分（3~5 顆心），不會每次移過去都變。 */
    private static String fate(String name) {
        int n = 3 + (name == null ? 0 : Math.abs(name.hashCode() % 3));
        StringBuilder sb = new StringBuilder();
        // \uFE0E：用文字樣式的愛心（不要彩色表情符號，太寬會被切掉）
        for (int i = 0; i < 5; i++) sb.append(i < n ? '♥' : '♡').append('\uFE0E');
        return sb.toString();
    }

    private void watchFocus() {
        focusWatcher = (oldFocus, newFocus) -> onFocusMoved(newFocus);
        binding.getRoot().getViewTreeObserver().addOnGlobalFocusChangeListener(focusWatcher);
    }

    /** 魔藥瓶：上圓下方的瓶身，選到時變亮＋金框。 */
    private android.graphics.drawable.Drawable potion(int color) {
        android.graphics.drawable.StateListDrawable states = new android.graphics.drawable.StateListDrawable();
        states.addState(new int[]{android.R.attr.state_focused}, bottle(androidx.core.graphics.ColorUtils.blendARGB(color, 0xFFFFFFFF, 0.25f), dp(4), 0xFFFFE48A));
        states.addState(new int[]{}, bottle(color, dp(2), 0x66FFFFFF));
        return states;
    }

    private android.graphics.drawable.Drawable bottle(int color, int stroke, int strokeColor) {
        android.graphics.drawable.GradientDrawable body = new android.graphics.drawable.GradientDrawable();
        body.setColor(color);
        float top = dp(30), bottom = dp(12);
        body.setCornerRadii(new float[]{top, top, top, top, bottom, bottom, bottom, bottom});
        body.setStroke(stroke, strokeColor);
        android.graphics.drawable.GradientDrawable neck = new android.graphics.drawable.GradientDrawable();
        neck.setColor(0xFFC9B79A);
        neck.setCornerRadius(dp(3));
        android.graphics.drawable.LayerDrawable layer = new android.graphics.drawable.LayerDrawable(new android.graphics.drawable.Drawable[]{body, neck});
        layer.setLayerInset(0, 0, dp(7), 0, 0);
        layer.setLayerGravity(1, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        layer.setLayerSize(1, dp(26), dp(10));
        return layer;
    }

    private static final int[] POTIONS = {0xFF3C8DD9, 0xFFD94C7A, 0xFF3DA86B, 0xFFD99A3C, 0xFF7A5BC8, 0xFF2BA7A0};

    // ---------------------------------------------------------------- 極簡

    private LinearLayout settingBox;
    private TextView crumb;

    /**
     * 極簡：所有按鈕集中在左邊一排、照用途分組（找片／播不出來時／顯示與設定），
     * 標題旁邊寫「目前：倉口 › 站點 › 分類」。不加任何裝飾。
     */
    private void buildMinimal() {
        // 標題旁的「目前位置」
        LinearLayoutCompat.LayoutParams titleLp = (LinearLayoutCompat.LayoutParams) binding.title.getLayoutParams();
        titleLp.width = ViewGroup.LayoutParams.WRAP_CONTENT;
        titleLp.weight = 0;
        binding.title.setLayoutParams(titleLp);
        crumb = new TextView(activity);
        crumb.setSingleLine(true);
        crumb.setEllipsize(TextUtils.TruncateAt.END);
        crumb.setTextColor(0xFFA9AFBA);
        crumb.setTextSize(TypedValue.COMPLEX_UNIT_PX, activity.getResources().getDimension(R.dimen.ag_text_body) * 0.9f);
        LinearLayoutCompat.LayoutParams clp = new LinearLayoutCompat.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        clp.setMarginStart(dp(20));
        clp.setMarginEnd(dp(12));
        binding.toolbar.setLayoutTransition(null);
        binding.toolbar.addView(crumb, binding.toolbar.indexOfChild(binding.title) + 1, clp);

        LinearLayout body = replaceContentWithBody();
        body.setPadding(dp(20), dp(4), dp(20), dp(12));
        // 按鈕多，小螢幕／大字時可能放不下：外面包一層會跟著焦點捲動的 ScrollView
        android.widget.ScrollView scroll = new android.widget.ScrollView(activity);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setFillViewport(true);
        panel = new LinearLayout(activity);
        panel.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(panel, new android.widget.FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(dp(236), ViewGroup.LayoutParams.MATCH_PARENT);
        plp.setMarginEnd(dp(16));
        body.addView(scroll, plp);
        LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
        body.addView(binding.contentArea, alp);

        panel.addView(section(R.string.home_group_find));
        funcBox = new LinearLayout(activity);
        funcBox.setOrientation(LinearLayout.VERTICAL);
        panel.addView(funcBox, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        panel.addView(divider());
        panel.addView(section(R.string.home_group_fix));
        minimalPill(binding.switchSite, R.drawable.ic_site_grid);
        minimalPill(binding.switchSource, R.drawable.ic_detail_change);
        minimalPill(binding.refresh, R.drawable.ic_setting_refresh);
        panel.addView(divider());
        minimalPill(binding.viewMode, R.drawable.ic_action_choose);
        settingBox = new LinearLayout(activity);
        settingBox.setOrientation(LinearLayout.VERTICAL);
        panel.addView(settingBox, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        updateCrumb(null);
    }

    private TextView section(int text) {
        TextView view = new TextView(activity);
        view.setText(text);
        view.setTextColor(0xFF7D8490);
        view.setTextSize(TypedValue.COMPLEX_UNIT_PX, activity.getResources().getDimension(R.dimen.ag_text_body) * 0.85f);
        view.setPadding(dp(14), dp(6), 0, dp(2));
        return view;
    }

    private View divider() {
        View line = new View(activity);
        line.setBackgroundColor(0xFF2A2E35);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(1)));
        lp.setMargins(dp(8), dp(6), dp(8), dp(4));
        line.setLayoutParams(lp);
        return line;
    }

    private void minimalItem(TextView view, int icon) {
        view.setBackgroundResource(R.drawable.selector_minimal_item);
        view.setTextColor(ContextCompat.getColorStateList(activity, R.color.minimal_item_text));
        view.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        view.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
        view.setSingleLine(true);
        view.setMinWidth(0);
        view.setPadding(dp(14), 0, dp(10), 0);
        view.setTextSize(TypedValue.COMPLEX_UNIT_PX, activity.getResources().getDimension(R.dimen.ag_text_body) * 1.1f);
        if (icon != 0) {
            android.graphics.drawable.Drawable d = ContextCompat.getDrawable(activity, icon);
            if (d != null) {
                d = d.mutate();
                d.setBounds(0, 0, dp(26), dp(26));
                view.setCompoundDrawables(d, null, null, null);
                view.setCompoundDrawablePadding(dp(12));
                view.setCompoundDrawableTintList(ContextCompat.getColorStateList(activity, R.color.minimal_item_text));
            }
        }
    }

    private void minimalPill(TextView pill, int icon) {
        detach(pill);
        minimalItem(pill, icon);
        pill.setNextFocusDownId(View.NO_ID);
        pill.setNextFocusUpId(View.NO_ID);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(48));
        lp.setMargins(0, dp(2), 0, dp(2));
        panel.addView(pill, lp);
    }

    /** 極簡標題旁「目前：倉口 › 站點 › 分類」。category 為 null 時只更新倉口與站點。 */
    private String crumbCategory = "";

    public void updateCrumb(String category) {
        if (crumb == null) return;
        try {
            if (category != null) crumbCategory = category;
            java.util.List<String> parts = new ArrayList<>();
            String depot = com.fongmi.android.tv.api.config.VodConfig.get().getConfig().getName();
            String site = com.fongmi.android.tv.api.source.SiteCategory.cleanName(com.fongmi.android.tv.api.config.VodConfig.get().getHome());
            if (!TextUtils.isEmpty(depot)) parts.add(depot);
            if (!TextUtils.isEmpty(site)) parts.add(site);
            if (!TextUtils.isEmpty(crumbCategory)) parts.add(crumbCategory);
            crumb.setText(parts.isEmpty() ? "" : activity.getString(R.string.home_crumb, TextUtils.join(" › ", parts)));
        } catch (Throwable ignored) {
        }
    }

    // ---------------------------------------------------------------- 共用

    /** 把 contentArea 從原本的直排拿出來，換成一條橫排（面板＋內容），回傳那條橫排。 */
    private LinearLayout replaceContentWithBody() {
        ViewGroup column = (ViewGroup) binding.contentArea.getParent();
        int index = column.indexOfChild(binding.contentArea);
        column.removeView(binding.contentArea);
        LinearLayout body = new LinearLayout(activity);
        body.setOrientation(LinearLayout.HORIZONTAL);
        column.addView(body, index, new LinearLayoutCompat.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        return body;
    }

    private static void detach(View view) {
        ViewParent parent = view.getParent();
        if (parent instanceof ViewGroup group) group.removeView(view);
    }

    /** 面板按鈕跟著功能列（直播/搜尋/收藏/歷史/推送/設定）重建。 */
    public void setFuncs(List<Func> items) {
        if (funcBox == null) return;
        View focused = activity.getCurrentFocus();
        int focusIndex = focused == null ? -1 : funcViews.indexOf(focused);
        funcBox.removeAllViews();
        if (settingBox != null) settingBox.removeAllViews();
        funcViews.clear();
        for (Func item : items) {
            TextView button = new TextView(activity);
            button.setText(item.getText());
            button.setGravity(Gravity.CENTER);
            button.setFocusable(true);
            button.setFocusableInTouchMode(true);
            button.setSingleLine(true);
            button.setTextSize(TypedValue.COMPLEX_UNIT_PX, activity.getResources().getDimension(R.dimen.ag_text_body));
            if (style == UiStyle.RETRO) {
                button.setBackgroundResource(R.drawable.selector_retro_btn);
                button.setTextColor(0xFF2A1B10);
                button.setTypeface(Typeface.SERIF, Typeface.BOLD);
            } else if (style == UiStyle.MAGIC) {
                button.setBackground(potion(POTIONS[funcViews.size() % POTIONS.length]));
                button.setTextColor(0xFFFFFFFF);
                button.setShadowLayer(dp(2), 0, dp(1), 0x99000000);
                button.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
                button.setPadding(0, dp(6), 0, 0);
            } else if (style == UiStyle.MINIMAL) {
                minimalItem(button, item.getDrawable());
            } else if (style == UiStyle.LOVE) {
                button.setBackgroundResource(R.drawable.selector_love_env);
                button.setTextColor(ContextCompat.getColorStateList(activity, R.color.love_env_text));
                button.setTypeface(Typeface.SERIF, Typeface.BOLD);
                button.setPadding(0, dp(8), 0, 0);
            } else {
                button.setBackgroundResource(R.drawable.selector_cinema_btn);
                button.setTextColor(ContextCompat.getColorStateList(activity, R.color.cinema_btn_text));
                button.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
            }
            button.setOnClickListener(v -> listener.onItemClick(item));
            if (style == UiStyle.MINIMAL) {
                // 極簡：固定高度的清單列；「設定」放在最下面那組
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(48));
                lp.setMargins(0, dp(2), 0, dp(2));
                (item.getResId() == R.string.home_setting && settingBox != null ? settingBox : funcBox).addView(button, lp);
            } else {
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
                lp.setMargins(dp(2), dp(4), dp(2), dp(4));
                funcBox.addView(button, lp);
            }
            funcViews.add(button);
        }
        if (focusIndex >= 0 && !funcViews.isEmpty()) funcViews.get(Math.min(focusIndex, funcViews.size() - 1)).requestFocus();
    }

    public boolean focusFirst() {
        if (funcViews.isEmpty()) return false;
        return funcViews.get(0).requestFocus();
    }

    public boolean isInPanel(View view) {
        return panel != null && view != null && isIn(view, panel);
    }

    private static boolean isIn(View view, View ancestor) {
        View current = view;
        while (current != null) {
            if (current == ancestor) return true;
            ViewParent parent = current.getParent();
            current = parent instanceof View ? (View) parent : null;
        }
        return false;
    }

    /**
     * 面板和影片區之間的方向鍵。回傳 true = 這裡處理掉了。
     * 面板裡上下左右先照一般規則在面板內移動；要離開面板時往影片那邊就回到剛剛的影片，其他方向不動。
     */
    public boolean dispatchKey(KeyEvent event) {
        if (panel == null || event.getAction() != KeyEvent.ACTION_DOWN) return false;
        int dir = switch (event.getKeyCode()) {
            case KeyEvent.KEYCODE_DPAD_LEFT -> View.FOCUS_LEFT;
            case KeyEvent.KEYCODE_DPAD_RIGHT -> View.FOCUS_RIGHT;
            case KeyEvent.KEYCODE_DPAD_UP -> View.FOCUS_UP;
            case KeyEvent.KEYCODE_DPAD_DOWN -> View.FOCUS_DOWN;
            default -> 0;
        };
        if (dir == 0) return false;
        View focused = activity.getCurrentFocus();
        if (focused == null) return false;
        int toward = panelRight() ? View.FOCUS_RIGHT : View.FOCUS_LEFT;
        int away = panelRight() ? View.FOCUS_LEFT : View.FOCUS_RIGHT;
        if (isIn(focused, panel)) {
            View next = focused.focusSearch(dir);
            if (next != null && isIn(next, panel)) return false;
            if (dir == away) {
                if (!binding.recycler.requestFocus()) focusFirstContent();
                return true;
            }
            // 電影院／魔法／愛情往上可以到標題列的小按鈕
            if (dir == View.FOCUS_UP && next != null && isIn(next, binding.toolbar)) return false;
            return true;
        }
        if (dir == toward && isIn(focused, binding.recycler) && atEdge(focused, toward)) {
            focusNearest(focused);
            return true;
        }
        return false;
    }

    private void focusFirstContent() {
        // 第一列可能是不能停焦點的標題（最近觀看），往下找第一個停得住的
        for (int i = 0; i < binding.recycler.getChildCount(); i++) if (binding.recycler.getChildAt(i).requestFocus()) return;
    }

    /** 焦點是否已在它那一列最靠面板的那一格。 */
    private boolean atEdge(View focused, int dir) {
        View child = focused;
        ViewParent parent = focused.getParent();
        while (parent instanceof View && parent != binding.recycler) {
            if (parent instanceof RecyclerView rv && rv.getAdapter() != null) {
                int pos = rv.getChildAdapterPosition(child);
                if (pos == RecyclerView.NO_POSITION) return false;
                return dir == View.FOCUS_RIGHT ? pos >= rv.getAdapter().getItemCount() - 1 : pos <= 0;
            }
            child = (View) parent;
            parent = parent.getParent();
        }
        View next = focused.focusSearch(dir);
        return next == null || next == focused || !isIn(next, binding.recycler);
    }

    /** 進面板時落在高度最接近的那顆按鈕，看起來就是「往旁邊走一格」。 */
    private void focusNearest(View from) {
        List<View> candidates = new ArrayList<>();
        collectFocusable(panel, candidates);
        if (candidates.isEmpty()) return;
        int[] loc = new int[2];
        from.getLocationOnScreen(loc);
        int y = loc[1] + from.getHeight() / 2;
        View best = null;
        int bestDist = Integer.MAX_VALUE;
        for (View view : candidates) {
            view.getLocationOnScreen(loc);
            int dist = Math.abs(loc[1] + view.getHeight() / 2 - y);
            if (dist < bestDist) {
                bestDist = dist;
                best = view;
            }
        }
        if (best != null) best.requestFocus();
    }

    private static void collectFocusable(View view, List<View> out) {
        if (view.getVisibility() != View.VISIBLE) return;
        if (view.isFocusable() && !(view instanceof ViewGroup)) {
            out.add(view);
            return;
        }
        if (view instanceof ViewGroup group) for (int i = 0; i < group.getChildCount(); i++) collectFocusable(group.getChildAt(i), out);
    }

    public void release() {
        if (focusWatcher != null) binding.getRoot().getViewTreeObserver().removeOnGlobalFocusChangeListener(focusWatcher);
        focusWatcher = null;
    }
}
