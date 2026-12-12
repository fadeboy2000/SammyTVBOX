package com.fongmi.android.tv.ui.activity;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.GestureDetector;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.TextView;

import com.fongmi.android.tv.R;

import java.io.InputStream;

/**
 * 使用說明（肥山米看電影）：assets/guide/01.jpg … 12.jpg，一頁一張。
 *
 * <p>遙控器：◀ ▲ 上一頁、▶ ▼ OK 下一頁（最後一頁按 OK 離開）、返回離開。
 * 手機：左右滑動或點畫面左右兩邊翻頁。</p>
 */
public class GuideActivity extends Activity {

    private static final int PAGES = 12;

    private ImageView image;
    private TextView hint;
    private Bitmap bitmap;
    private int page;

    public static void start(Context context) {
        Intent intent = new Intent(context, GuideActivity.class);
        if (!(context instanceof Activity)) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        context.startActivity(intent);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);
        image = new ImageView(this);
        image.setScaleType(ImageView.ScaleType.FIT_CENTER);
        image.setFocusable(true);
        root.addView(image, new FrameLayout.LayoutParams(-1, -1));
        hint = new TextView(this);
        hint.setTextColor(Color.WHITE);
        hint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        hint.setBackgroundColor(0x99000000);
        int pad = Math.round(8 * getResources().getDisplayMetrics().density);
        hint.setPadding(pad * 2, pad, pad * 2, pad);
        FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        params.bottomMargin = pad * 2;
        root.addView(hint, params);
        setContentView(root);
        GestureDetector detector = new GestureDetector(this, new GestureDetector.SimpleOnGestureListener() {
            @Override
            public boolean onDown(MotionEvent e) {
                return true;
            }

            @Override
            public boolean onFling(MotionEvent e1, MotionEvent e2, float vx, float vy) {
                if (Math.abs(vx) < Math.abs(vy)) return false;
                if (vx < 0) next(); else prev();
                return true;
            }

            @Override
            public boolean onSingleTapUp(MotionEvent e) {
                if (e.getX() < image.getWidth() / 2f) prev(); else next();
                return true;
            }
        });
        image.setOnTouchListener((v, e) -> detector.onTouchEvent(e));
        page = savedInstanceState == null ? 0 : savedInstanceState.getInt("page", 0);
        show();
        image.requestFocus();
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putInt("page", page);
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        switch (keyCode) {
            case KeyEvent.KEYCODE_DPAD_RIGHT:
            case KeyEvent.KEYCODE_DPAD_DOWN:
            case KeyEvent.KEYCODE_PAGE_DOWN:
            case KeyEvent.KEYCODE_MEDIA_NEXT:
                next();
                return true;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
                if (page >= PAGES - 1) finish(); else next();
                return true;
            case KeyEvent.KEYCODE_DPAD_LEFT:
            case KeyEvent.KEYCODE_DPAD_UP:
            case KeyEvent.KEYCODE_PAGE_UP:
            case KeyEvent.KEYCODE_MEDIA_PREVIOUS:
                prev();
                return true;
            default:
                return super.onKeyDown(keyCode, event);
        }
    }

    private void next() {
        if (page < PAGES - 1) {
            page++;
            show();
        }
    }

    private void prev() {
        if (page > 0) {
            page--;
            show();
        }
    }

    private void show() {
        Bitmap old = bitmap;
        try (InputStream in = getAssets().open(String.format(java.util.Locale.US, "guide/%02d.jpg", page + 1))) {
            bitmap = BitmapFactory.decodeStream(in);
            image.setImageBitmap(bitmap);
        } catch (Exception e) {
            bitmap = null;
            image.setImageDrawable(null);
        }
        if (old != null && old != bitmap) old.recycle();
        hint.setText(getString(R.string.guide_hint, page + 1, PAGES));
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        image.setImageDrawable(null);
        if (bitmap != null) bitmap.recycle();
    }
}
