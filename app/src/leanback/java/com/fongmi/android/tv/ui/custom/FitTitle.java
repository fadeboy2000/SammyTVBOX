package com.fongmi.android.tv.ui.custom;

import android.text.TextUtils;
import android.util.TypedValue;
import android.view.View;
import android.widget.TextView;

/**
 * 首頁左上角「肥山米看電影」：整句永遠完整顯示、不再跑馬燈。
 *
 * <p>原本是 singleLine + marquee：換風格（字體不同）或調大字級後，標題欄位比字短，
 * 跑馬燈就開始捲，而且常停在半途（只看到「山米看電影」），看起來像字被切掉。</p>
 *
 * <p>現在的做法：每次版面變動時量一下欄位寬度，字放得下就用原本字級；放不下就把字級等比縮小到
 * 剛好放得下（用該風格實際的字型量，所以每種風格都準）。縮到原字級一半仍放不下（極端情況）才在
 * 最後加「…」，但絕不捲動。</p>
 */
public final class FitTitle implements View.OnLayoutChangeListener {

    private static final float MIN_RATIO = 0.5f;

    private final TextView view;
    private final float baseSize;

    private FitTitle(TextView view) {
        this.view = view;
        this.baseSize = view.getTextSize();
    }

    public static void install(TextView view) {
        if (view.getTag(view.getId()) instanceof FitTitle) return;
        FitTitle fit = new FitTitle(view);
        view.setTag(view.getId(), fit);
        view.setSelected(false);
        view.setHorizontallyScrolling(false);
        view.setMaxLines(1);
        view.setEllipsize(TextUtils.TruncateAt.END);
        view.addOnLayoutChangeListener(fit);
        view.post(fit::fit);
    }

    @Override
    public void onLayoutChange(View v, int l, int t, int r, int b, int ol, int ot, int or, int ob) {
        if (r - l != or - ol) v.post(this::fit);
    }

    private void fit() {
        int avail = view.getWidth() - view.getCompoundPaddingLeft() - view.getCompoundPaddingRight();
        CharSequence text = view.getText();
        if (avail <= 0 || TextUtils.isEmpty(text)) return;
        android.text.TextPaint paint = new android.text.TextPaint(view.getPaint());
        paint.setTextSize(baseSize);
        float need = paint.measureText(text, 0, text.length());
        // 留 2% 餘量，避免字距四捨五入後最後一個字被「…」吃掉
        float target = need <= avail ? baseSize : baseSize * avail / need * 0.98f;
        target = Math.max(target, baseSize * MIN_RATIO);
        if (Math.abs(view.getTextSize() - target) > 0.5f) view.setTextSize(TypedValue.COMPLEX_UNIT_PX, target);
    }
}
