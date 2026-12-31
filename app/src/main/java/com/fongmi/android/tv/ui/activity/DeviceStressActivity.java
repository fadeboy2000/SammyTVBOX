package com.fongmi.android.tv.ui.activity;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.R;
import com.fongmi.android.tv.api.source.DeviceStress;
import com.fongmi.android.tv.api.source.DeviceStress.Plan;
import com.fongmi.android.tv.api.source.SelfTest;
import com.fongmi.android.tv.utils.Util;

/**
 * 實機壓力測試畫面（設定 → 實機壓力測試）：選測試長度 → 測試中 → 報告。
 *
 * <p>測試時播放頁會蓋在這個畫面上，說明文字由 {@link DeviceStress} 疊在每一頁。</p>
 *
 * <p>模擬器驗證：先 {@code setprop debug.sammytv.device CI} 再用 adb 打開這個畫面，就直接開始。</p>
 */
public class DeviceStressActivity extends Activity implements DeviceStress.Listener {

    private static final Plan[] PLANS = {Plan.SHORT, Plan.STANDARD, Plan.LONG, Plan.STANDBY};
    private static final int[] NOTES = {R.string.device_stress_short_note, R.string.device_stress_standard_note, R.string.device_stress_overnight_note, R.string.device_stress_sleep_note};

    private LinearLayout list;
    private ScrollView scroll;
    private boolean menu;

    public static void start(Context context) {
        Intent intent = new Intent(context, DeviceStressActivity.class);
        if (!(context instanceof Activity)) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        context.startActivity(intent);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        int pad = dp(40);
        list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(pad, pad, pad, pad);
        scroll = new ScrollView(this);
        scroll.setBackgroundColor(Color.BLACK);
        scroll.setFillViewport(true);
        scroll.addView(list);
        setContentView(scroll);
        if (DeviceStress.isRunning()) showRunning(DeviceStress.progress());
        else if ("CI".equals(property("debug.sammytv.device"))) {
            showText("CI");
            new Thread(() -> {
                DeviceStress.prepareCi(property("debug.sammytv.depot"));
                App.post(() -> {
                    if (DeviceStress.start(Plan.CI, this)) showRunning("");
                });
            }, "DeviceStressCi").start();
        } else showMenu();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (DeviceStress.isRunning()) DeviceStress.setListener(this);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        DeviceStress.clearListener(this);
        // 測試時這個畫面在播放頁底下；真的被關掉（不是系統暫時回收）才停
        if (isFinishing() && DeviceStress.isRunning()) DeviceStress.stop(getString(R.string.self_test_reason_closed));
    }

    private void showMenu() {
        menu = true;
        list.removeAllViews();
        add(getString(R.string.device_stress), 26, 0);
        add(getString(R.string.device_stress_intro), 17, dp(12));
        TextView first = null;
        for (int i = 0; i < PLANS.length; i++) {
            Plan plan = PLANS[i];
            TextView item = add(DeviceStress.planName(plan) + "\n" + getString(NOTES[i]), 18, dp(14));
            int pad = dp(14);
            item.setPadding(pad, pad, pad, pad);
            item.setFocusable(true);
            item.setFocusableInTouchMode(Util.isLeanback());
            item.setClickable(true);
            item.setBackground(shape(false));
            item.setOnFocusChangeListener((view, focus) -> view.setBackground(shape(focus)));
            item.setOnClickListener(view -> begin(plan));
            if (first == null) first = item;
        }
        if (first != null) first.requestFocus();
    }

    private void begin(Plan plan) {
        if (!menu) return;
        if (SelfTest.isRunning()) showText(getString(R.string.device_stress_busy));
        else if (DeviceStress.start(plan, this)) showRunning("");
    }

    private void showRunning(String text) {
        showText(getString(R.string.device_stress_banner, text));
        DeviceStress.catchBack(this);
    }

    private void showText(String text) {
        menu = false;
        list.removeAllViews();
        TextView view = add(text, 19, 0);
        // 報告很長：讓捲動區自己拿焦點，上下鍵就能捲
        view.setFocusable(false);
        scroll.setFocusable(true);
        scroll.requestFocus();
    }

    private TextView add(String text, int size, int top) {
        TextView view = new TextView(this);
        view.setText(text);
        view.setTextColor(Color.WHITE);
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, size);
        view.setLineSpacing(0, 1.25f);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        params.topMargin = top;
        list.addView(view, params);
        return view;
    }

    private GradientDrawable shape(boolean focus) {
        GradientDrawable shape = new GradientDrawable();
        shape.setCornerRadius(dp(8));
        shape.setColor(focus ? 0xFF2F6FDE : 0xFF2A2A2A);
        return shape;
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    @Override
    public void onProgress(String text) {
        if (!isFinishing()) showRunning(text);
    }

    @Override
    public void onFinish(String report) {
        if (!isFinishing()) showText(report + "\n\n" + getString(R.string.device_stress_leave));
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        return DeviceStress.onKey(event) || super.dispatchKeyEvent(event);
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent event) {
        if (!DeviceStress.isRunning()) return super.dispatchTouchEvent(event);
        if (event.getAction() == MotionEvent.ACTION_UP) DeviceStress.stop(getString(R.string.self_test_reason_touch));
        return true;
    }

    private static String property(String name) {
        try {
            return String.valueOf(Class.forName("android.os.SystemProperties").getMethod("get", String.class).invoke(null, name));
        } catch (Throwable e) {
            return "";
        }
    }
}
