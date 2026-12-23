package com.fongmi.android.tv.ui.activity;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.Bundle;
import android.text.InputType;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.R;
import com.fongmi.android.tv.api.source.CloudAccount;
import com.fongmi.android.tv.server.CookiePush;
import com.fongmi.android.tv.utils.CloudLoginWatcher;
import com.fongmi.android.tv.utils.Notify;
import com.fongmi.android.tv.utils.Task;
import com.github.catvod.utils.Prefers;
import com.google.zxing.BarcodeFormat;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.QRCodeWriter;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * 設定 → 雲盤帳號。
 *
 * <p>最上面一列是「自動關掉站點跳出的視窗」開關；下面每個雲盤一列，按 OK 選：填帳號密碼／用手機傳送 Cookie／填 Cookie／沒有帳號，略過／清除。
 * 輸入的內容原樣保存（不做簡體轉換），密碼和 Cookie 加密存在這台機器上。</p>
 */
public class CloudAccountActivity extends Activity {

    private LinearLayout list;
    private TextView toggle;
    private AlertDialog phoneDialog;
    private final List<TextView> rows = new ArrayList<>();

    public static void start(Context context) {
        Intent intent = new Intent(context, CloudAccountActivity.class);
        if (!(context instanceof Activity)) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        context.startActivity(intent);
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(0xFF15171C);
        scroll.setFillViewport(true);
        list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(dp(48), dp(28), dp(48), dp(28));
        scroll.addView(list);
        setContentView(scroll);

        TextView title = text(getString(R.string.cloud_account), 30, Color.WHITE);
        list.addView(title);
        TextView hint = text(getString(R.string.cloud_account_hint), 17, 0xFFB8BCC6);
        hint.setPadding(0, dp(6), 0, dp(14));
        list.addView(hint);

        toggle = row();
        toggle.setOnClickListener(v -> {
            Prefers.put(CloudLoginWatcher.KEY_AUTO_CLOSE, !CloudLoginWatcher.isAutoClose());
            refresh();
        });
        list.addView(toggle);

        for (CloudAccount account : CloudAccount.ALL) {
            TextView row = row();
            row.setTag(account);
            row.setOnClickListener(v -> choose(account));
            rows.add(row);
            list.addView(row);
        }
        refresh();
        toggle.requestFocus();
        checkCookie(this::refresh);
    }

    private TextView text(String value, int sp, int color) {
        TextView view = new TextView(this);
        view.setText(value);
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        view.setTextColor(color);
        view.setLineSpacing(0, 1.2f);
        return view;
    }

    private TextView row() {
        TextView view = text("", 22, Color.WHITE);
        view.setFocusable(true);
        view.setClickable(true);
        view.setGravity(Gravity.CENTER_VERTICAL);
        view.setPadding(dp(20), dp(12), dp(20), dp(12));
        StateListDrawable bg = new StateListDrawable();
        bg.addState(new int[]{android.R.attr.state_focused}, round(0xFF3D6FE0));
        bg.addState(new int[]{android.R.attr.state_pressed}, round(0xFF3D6FE0));
        bg.addState(new int[]{}, round(0x22FFFFFF));
        view.setBackground(bg);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        params.topMargin = dp(8);
        view.setLayoutParams(params);
        return view;
    }

    private GradientDrawable round(int color) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(10));
        return d;
    }

    private void refresh() {
        toggle.setText(getString(R.string.cloud_auto_close, getString(CloudLoginWatcher.isAutoClose() ? R.string.cloud_on : R.string.cloud_off)));
        for (TextView row : rows) {
            CloudAccount a = (CloudAccount) row.getTag();
            row.setText(a.getName() + "　　" + status(a));
        }
    }

    private String status(CloudAccount a) {
        if (a.isSkipped()) return getString(R.string.cloud_status_skip);
        List<String> parts = new ArrayList<>();
        if (a.hasAccount()) parts.add(getString(R.string.cloud_status_account, a.getUser()));
        if (a.hasCookie()) parts.add(getString(R.string.cloud_status_cookie) + a.getCookieStatus());
        return parts.isEmpty() ? getString(R.string.cloud_status_none) : TextUtils.join("、", parts);
    }

    /** 在背景確認已存的 Cookie 還能不能登入，好了再更新畫面。 */
    private void checkCookie(Runnable done) {
        Task.execute(() -> {
            for (CloudAccount account : CloudAccount.ALL) if (account.hasCookie()) account.checkCookie();
            App.post(() -> {
                if (!isFinishing() && !isDestroyed()) done.run();
            });
        });
    }

    private void choose(CloudAccount account) {
        String[] items = {getString(R.string.cloud_fill_account), getString(R.string.cloud_phone_cookie), getString(R.string.cloud_fill_cookie), getString(R.string.cloud_skip), getString(R.string.cloud_clear)};
        int first = account.isCookieOnly() ? 1 : 0;
        new AlertDialog.Builder(this).setTitle(account.getName()).setItems(Arrays.copyOfRange(items, first, items.length), (dialog, index) -> {
            int which = index + first;
            if (which == 0) inputAccount(account);
            else if (which == 1) phoneCookie(account);
            else if (which == 2) inputCookie(account);
            else if (which == 3) account.skip();
            else account.clear();
            refresh();
        }).setNegativeButton(R.string.cloud_back, null).show();
    }

    private EditText edit(String hint, int type, String value) {
        EditText edit = new EditText(this);
        edit.setHint(hint);
        edit.setInputType(type);
        edit.setText(value);
        return edit;
    }

    private void inputAccount(CloudAccount account) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(8), dp(20), 0);
        EditText user = edit(getString(R.string.cloud_user), InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS, account.getUser());
        EditText pass = edit(getString(R.string.cloud_password), InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD, account.getPassword());
        box.addView(user);
        box.addView(pass);
        new AlertDialog.Builder(this).setTitle(account.getName()).setView(box).setPositiveButton(R.string.cloud_save, (d, w) -> {
            String u = user.getText().toString().trim();
            String p = pass.getText().toString();
            if (!u.isEmpty() && !p.isEmpty()) account.save(u, p);
            refresh();
        }).setNegativeButton(R.string.cloud_back, null).show();
    }

    /** 顯示 QR 碼，等手機把 Cookie 傳過來；關掉視窗就停止接收。 */
    private void phoneCookie(CloudAccount account) {
        TextView info = text("", 18, Color.WHITE);
        CookiePush server = CookiePush.open(account, new CookiePush.Listener() {
            @Override
            public void onConnected() {
                info.setText(R.string.cloud_phone_connected);
                info.setTextColor(0xFF8FB4FF);
            }

            @Override
            public void onSaved(int length) {
                info.setText(getString(R.string.cloud_phone_done, account.getName(), length));
                info.setTextColor(0xFF7BD88F);
                refresh();
                checkCookie(() -> {
                    refresh();
                    if (!account.getCookieStatus().isEmpty()) info.setText(getString(R.string.cloud_phone_done, account.getName(), length) + "\n\n" + account.getCookieStatus().substring(1));
                });
            }

            @Override
            public void onUnreachable() {
                info.setText(R.string.cloud_phone_unreachable);
                info.setTextColor(0xFFFF8A80);
            }
        });
        List<String> urls = server == null ? new ArrayList<>() : server.getUrls();
        if (urls.isEmpty()) {
            if (server != null) server.close();
            Notify.show(R.string.cloud_phone_unreachable);
            return;
        }
        String url = urls.get(0);
        info.setText(getString(R.string.cloud_phone_hint, TextUtils.join("\n", urls)));
        boolean wide = getResources().getConfiguration().screenWidthDp >= 600;
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(wide ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER);
        box.setPadding(dp(24), dp(12), dp(24), 0);
        ImageView code = new ImageView(this);
        code.setImageBitmap(qrCode(url, dp(200)));
        code.setContentDescription(url);
        box.addView(code, new LinearLayout.LayoutParams(dp(200), dp(200)));
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(wide ? 0 : LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT, wide ? 1 : 0);
        if (wide) params.setMarginStart(dp(24));
        else params.topMargin = dp(16);
        box.addView(info, params);
        ScrollView scroll = new ScrollView(this);
        scroll.addView(box);
        AlertDialog dialog = new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert).setTitle(account.getName() + " Cookie").setView(scroll).setNegativeButton(R.string.cloud_back, null).create();
        dialog.setOnDismissListener(d -> server.close());
        dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        dialog.show();
        phoneDialog = dialog;
    }

    @Override
    protected void onDestroy() {
        if (phoneDialog != null) phoneDialog.dismiss();
        super.onDestroy();
    }

    private Bitmap qrCode(String text, int size) {
        try {
            BitMatrix matrix = new QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size);
            int[] pixels = new int[size * size];
            for (int y = 0; y < size; y++) for (int x = 0; x < size; x++) pixels[y * size + x] = matrix.get(x, y) ? Color.BLACK : Color.WHITE;
            return Bitmap.createBitmap(pixels, size, size, Bitmap.Config.ARGB_8888);
        } catch (Exception e) {
            return null; // 畫不出來時旁邊還有網址可以手動輸入
        }
    }

    private void inputCookie(CloudAccount account) {
        EditText cookie = edit(getString(R.string.cloud_cookie_hint), InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS, account.getCookie());
        cookie.setMinLines(3);
        LinearLayout box = new LinearLayout(this);
        box.setPadding(dp(20), dp(8), dp(20), 0);
        box.addView(cookie, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        new AlertDialog.Builder(this).setTitle(account.getName() + " Cookie").setView(box).setPositiveButton(R.string.cloud_save, (d, w) -> {
            String c = cookie.getText().toString().trim();
            if (!c.isEmpty()) account.saveCookie(c);
            refresh();
            checkCookie(this::refresh);
        }).setNegativeButton(R.string.cloud_back, null).show();
    }
}
