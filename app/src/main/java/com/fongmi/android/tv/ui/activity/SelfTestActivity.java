package com.fongmi.android.tv.ui.activity;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.os.Bundle;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.WindowManager;
import android.widget.TextView;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.R;
import com.fongmi.android.tv.api.source.SelfTest;
import com.fongmi.android.tv.api.source.SiteStatus;
import com.github.catvod.net.OkHttp;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/**
 * 自主測試畫面（設定 → 自主測試）。
 *
 * <p>開始前先說明；按 OK 開始。測試中按遙控器任何鍵（或點一下畫面）就停止，並載回原本的倉口。
 * 測試期間保持螢幕不關。</p>
 *
 * <p>伺服器（CI 模擬器）用法：{@code am start -n <pkg>/.ui.activity.SelfTestActivity
 * --es ci_list <倉口清單網址> --ei ci_from 0 --ei ci_count 10}，結果寫到
 * 外部檔案目錄的 selftest.json，完成後再寫一個 selftest.done。</p>
 */
public class SelfTestActivity extends Activity implements SelfTest.Listener {

    private enum State {INTRO, RUNNING, STOPPING, DONE}

    private TextView text;
    private State state = State.INTRO;
    private List<String[]> depots;
    private boolean ci;

    public static void start(Context context) {
        Intent intent = new Intent(context, SelfTestActivity.class);
        if (!(context instanceof Activity)) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        context.startActivity(intent);
    }

    /** 上次測試被站點中斷（App 被關掉）：重新打開 App 時自動接著測。 */
    public static void startResume(Context context) {
        Intent intent = new Intent(context, SelfTestActivity.class);
        intent.putExtra("resume", true);
        if (!(context instanceof Activity)) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        context.startActivity(intent);
    }

    private static int relaunches;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        text = new TextView(this);
        text.setBackgroundColor(Color.BLACK);
        text.setTextColor(Color.WHITE);
        text.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22);
        text.setGravity(Gravity.CENTER);
        text.setLineSpacing(0, 1.3f);
        int pad = Math.round(48 * getResources().getDisplayMetrics().density);
        text.setPadding(pad, pad, pad, pad);
        text.setFocusable(true);
        setContentView(text);
        String list = getIntent().getStringExtra("ci_list");
        ci = !TextUtils.isEmpty(list);
        if (ci) startCi(list, getIntent().getIntExtra("ci_from", 0), getIntent().getIntExtra("ci_count", 1000));
        else if (SelfTest.isRunning()) {
            SelfTest.setListener(this);
            showRunning();
        } else if (getIntent().getBooleanExtra("resume", false) && SelfTest.resume(this)) {
            relaunches = 0;
            showRunning();
        } else showIntro();
    }

    private void showIntro() {
        depots = SelfTest.depots();
        state = depots.isEmpty() ? State.DONE : State.INTRO;
        text.setText(depots.isEmpty() ? getString(R.string.self_test_none) : getString(R.string.self_test_intro, SiteStatus.SELF_MIN, depots.size()));
    }

    private void showRunning() {
        state = State.RUNNING;
        text.setText(R.string.self_test);
    }

    private void begin() {
        relaunches = 0;
        if (SelfTest.start(depots, null, false, this)) showRunning();
    }

    /** 這次停止的原因，顯示在「已停止」畫面上，方便拍照看出是什麼打斷了測試。 */
    private static String reason = "";

    private void stopTest(String why) {
        reason = why;
        SelfTest.setStopReason(why);
        state = State.STOPPING;
        text.setText(R.string.self_test_stopping);
        SelfTest.stop();
        stoppingSince = android.os.SystemClock.uptimeMillis();
        text.postDelayed(this::checkStopped, 1000);
    }

    private long stoppingSince;

    /**
     * 「正在停止」不能只等測試通知（Mina 2026-12-16 卡在這個畫面出不去）：被叫回來好幾次時可能有
     * 兩個測試畫面，通知只送到其中一個。所以每秒自己看一次，測試停了就顯示結果；
     * 最多等 20 秒，之後倉口在背景換回去，畫面先讓使用者離開。
     */
    private void checkStopped() {
        if (state != State.STOPPING || isFinishing()) return;
        if (!SelfTest.isRunning()) {
            showStopped(false);
            return;
        }
        if (android.os.SystemClock.uptimeMillis() - stoppingSince > 20_000L) {
            showStopped(true);
            return;
        }
        text.postDelayed(this::checkStopped, 1000);
    }

    private void showStopped(boolean background) {
        state = State.DONE;
        String message = getString(R.string.self_test_stopped_title);
        if (background) message += "\n\n" + getString(R.string.self_test_restore_background);
        message += "\n\n" + getString(R.string.self_test_any_key);
        text.setText(message);
        reason = "";
    }

    @Override
    protected void onResume() {
        super.onResume();
        // 畫面在前面就由這個畫面接收測試進度／結束通知（避免通知送到已經被蓋住的舊畫面）
        if (!ci && SelfTest.isRunning()) SelfTest.setListener(this);
        if (state == State.STOPPING) text.postDelayed(this::checkStopped, 1000);
    }

    private void startCi(String list, int from, int count) {
        state = State.RUNNING;
        text.setText(R.string.self_test);
        File dir = getExternalFilesDir(null);
        File output = new File(dir, "selftest.json");
        File done = new File(dir, "selftest.done");
        done.delete();
        new Thread(() -> {
            List<String[]> items = new ArrayList<>();
            try {
                JsonObject root = JsonParser.parseString(OkHttp.string(list)).getAsJsonObject();
                int index = 0;
                for (JsonElement element : root.getAsJsonArray("urls")) {
                    if (index++ < from) continue;
                    if (items.size() >= count) break;
                    JsonObject item = element.getAsJsonObject();
                    items.add(new String[]{item.get("url").getAsString(), item.has("name") ? item.get("name").getAsString() : ""});
                }
            } catch (Throwable e) {
                e.printStackTrace();
            }
            App.post(() -> {
                if (items.isEmpty() || !SelfTest.start(items, output, true, new SelfTest.Listener() {
                    @Override
                    public void onProgress(int depot, int depots, String depotName, int site, int sites, String siteName) {
                        SelfTestActivity.this.onProgress(depot, depots, depotName, site, sites, siteName);
                    }

                    @Override
                    public void onFinish(int tested, int hidden, boolean stopped) {
                        markDone(done);
                        SelfTestActivity.this.onFinish(tested, hidden, stopped);
                    }
                })) markDone(done);
            });
        }, "SelfTestCi").start();
    }

    private static void markDone(File done) {
        try {
            done.createNewFile();
        } catch (Throwable ignored) {
        }
    }

    @Override
    public void onProgress(int depot, int depots, String depotName, int site, int sites, String siteName) {
        // b102（複審）：已停止／已結束（DONE）後晚到的進度不能把畫面改回「執行中」
        if (state == State.STOPPING || state == State.DONE || isFinishing()) return;
        state = State.RUNNING;
        String message = sites == 0 ? getString(R.string.self_test_loading, depot, depots, depotName) : getString(R.string.self_test_running, depot, depots, depotName, site, sites, siteName);
        if (SelfTest.skipped() > 0) message += "\n\n" + getString(R.string.self_test_skipped, SelfTest.skipped());
        text.setText(message);
    }

    @Override
    public void onFinish(int tested, int hidden, boolean stopped) {
        state = State.DONE;
        long minutes = Math.max(1, Math.round(SelfTest.elapsed() / 60000.0));
        String time = minutes >= 60 ? getString(R.string.self_test_time_h, minutes / 60, minutes % 60) : getString(R.string.self_test_time_m, minutes);
        String message = getString(stopped ? R.string.self_test_stopped_title : R.string.self_test_done_title)
                + "\n\n" + getString(R.string.self_test_stat_depot, SelfTest.depotsOk() + SelfTest.depotsFail(), SelfTest.depotsTotal(), SelfTest.depotsFail())
                + "\n" + getString(R.string.self_test_stat_site, tested, tested - hidden, hidden, SelfTest.skipped())
                + "\n" + getString(R.string.self_test_stat_time, time);
        if (stopped) message += "\n\n" + getString(R.string.self_test_reason, TextUtils.isEmpty(reason) ? getString(R.string.self_test_reason_unknown) : reason);
        message += "\n\n" + getString(R.string.self_test_any_key);
        text.setText(message);
        reason = "";
    }

    private boolean onAnyKey(int keyCode) {
        switch (state) {
            case INTRO:
                if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER || keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER || keyCode == 0) begin();
                else finish();
                return true;
            case RUNNING:
                if (ci) return true;
                stopTest(keyCode == 0 ? getString(R.string.self_test_reason_touch) : getString(R.string.self_test_reason_key, KeyEvent.keyCodeToString(keyCode).replace("KEYCODE_", "")));
                return true;
            case STOPPING:
                return true;
            default:
                finish();
                return true;
        }
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (event.getRepeatCount() > 0) return true;
        if (keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN || keyCode == KeyEvent.KEYCODE_VOLUME_MUTE) return super.onKeyDown(keyCode, event);
        // 測試中只認遙控器上真的會按到的鍵；電視或系統自己送來的鍵（喚醒、HDMI 控制等）不算，免得沒人按也停掉
        if (state == State.RUNNING && !isRemoteKey(keyCode)) return true;
        // 站點程式或 App 自己（關彈窗時）送出的「返回」是程式做出來的假按鍵，不是遙控器：測試中不理它
        if (state == State.RUNNING && !isRealKey(event)) return true;
        return onAnyKey(keyCode);
    }

    /** 真的從遙控器／鍵盤來的按鍵：有實體輸入裝置。程式自己 new 出來的按鍵沒有裝置（虛擬鍵盤 -1）。 */
    private static boolean isRealKey(KeyEvent event) {
        if (event.getDeviceId() == android.view.KeyCharacterMap.VIRTUAL_KEYBOARD) return false;
        android.view.InputDevice device = event.getDevice();
        return device == null || !device.isVirtual();
    }

    private static boolean isRemoteKey(int keyCode) {
        if (keyCode >= KeyEvent.KEYCODE_0 && keyCode <= KeyEvent.KEYCODE_9) return true;
        switch (keyCode) {
            case KeyEvent.KEYCODE_BACK:
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_DPAD_UP:
            case KeyEvent.KEYCODE_DPAD_DOWN:
            case KeyEvent.KEYCODE_DPAD_LEFT:
            case KeyEvent.KEYCODE_DPAD_RIGHT:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
            case KeyEvent.KEYCODE_MENU:
            case KeyEvent.KEYCODE_ESCAPE:
            case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE:
            case KeyEvent.KEYCODE_MEDIA_PLAY:
            case KeyEvent.KEYCODE_MEDIA_PAUSE:
            case KeyEvent.KEYCODE_MEDIA_STOP:
            case KeyEvent.KEYCODE_SPACE:
                return true;
            default:
                return false;
        }
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (event.getAction() == MotionEvent.ACTION_UP) return onAnyKey(0);
        return true;
    }

    @Override
    public void onBackPressed() {
        // 遙控器的返回鍵已經在 onKeyDown 處理；會跑到這裡的是程式直接呼叫（例如站點程式），測試中不理它
        if (state == State.RUNNING) return;
        onAnyKey(KeyEvent.KEYCODE_BACK);
    }

    /**
     * 按主畫面鍵離開也算「按遙控器打斷」。
     *
     * <p>⚠ 有些站點程式載入時會自己開一個畫面（例如「正在读取扩展配置」進度條），系統一樣會呼叫這裡，
     * 以前就被當成使用者離開、一個站點都沒測就停了。所以等 1.5 秒再看：App 還在前景（只是被站點的畫面蓋住）就繼續測。</p>
     */
    @Override
    protected void onUserLeaveHint() {
        super.onUserLeaveHint();
        if (ci || state != State.RUNNING) return;
        // 站點有時會開一下別的 App 或系統畫面又自己關掉：1.5 秒、5 秒各看一次，兩次都不在前景才算使用者真的離開
        text.postDelayed(() -> {
            if (state != State.RUNNING || isFinishing() || appInForeground()) return;
            text.postDelayed(() -> {
                if (state == State.RUNNING && !isFinishing() && !appInForeground()) stopTest(getString(R.string.self_test_reason_leave));
            }, 3500);
        }, 1500);
    }

    private boolean appInForeground() {
        try {
            android.app.ActivityManager.RunningAppProcessInfo info = new android.app.ActivityManager.RunningAppProcessInfo();
            android.app.ActivityManager.getMyMemoryState(info);
            return info.importance <= android.app.ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND;
        } catch (Throwable e) {
            return true;
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        // 畫面被關掉（例如按了主畫面鍵後被系統回收）也要停，避免背景一直跑、一直換倉口。
        if (!ci && SelfTest.isRunning() && isFinishing()) {
            // 不是使用者按鍵停止、畫面卻被關掉 → 是站點程式關的：把測試畫面重新打開，測試繼續
            if (state == State.RUNNING && relaunches++ < 20) {
                SelfTest.setListener(null);
                start(getApplicationContext());
                return;
            }
            if (TextUtils.isEmpty(reason)) reason = getString(R.string.self_test_reason_closed);
            SelfTest.setStopReason(reason);
            SelfTest.stop();
        }
    }
}
