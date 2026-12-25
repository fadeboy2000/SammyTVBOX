package com.fongmi.android.tv.utils;

import android.view.View;
import android.view.ViewGroup;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.TextView;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.api.source.CloudAccount;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * 站點程式跳出「XX雲盤登錄」「登录导入／我的关注」這類視窗時自動處理（這些是站點自己畫的，不是 App 的畫面）：
 * <ul>
 *   <li>雲盤登入框、有存帳號 → 自動填好登入（優先）；</li>
 *   <li>那個雲盤設成「略過」→ 自動按「取消」；</li>
 *   <li>有存帳號 → 填好帳號密碼、勾「記住密碼」、按「賬號登錄」（同一個框只試一次，密碼錯就留給使用者）；</li>
 *   <li>都沒有 → 不動。</li>
 * </ul>
 * App 在前景時每 0.8 秒看一下目前有沒有這種框；任何一步失敗都安靜放棄，不影響其他功能。
 */
public class CloudLoginWatcher {

    private static final long INTERVAL = 800;
    public static final String KEY_AUTO_CLOSE = "spider_popup_auto_close";
    /** 站點程式自己跳出、跟看片無關的視窗（都是簡體字，App 自己的畫面全是繁體，不會誤關）。 */
    private static final String[] POPUP = {"云盘登录", "网盘登录", "登录导入", "我的关注", "关注列表", "扫码登录", "清除配置", "设置Cookie", "设置登录", "输入Cookie", "输入cookie", "手动输入", "选择域名", "切换域名", "选择线路域名",
            // 站點內容會被轉成繁體顯示，所以同一句也要認繁體
            "雲盤登錄", "網盤登錄", "登錄導入", "我的關注", "關注列表", "掃碼登錄", "清除配置", "設置Cookie", "設置登錄", "輸入Cookie", "輸入cookie", "手動輸入", "選擇域名", "切換域名", "選擇線路域名",
            // 要你貼 Clash / Sing-Box 訂閱連結的視窗（自主測試會卡在這裡）
            "订阅链接", "訂閱鏈接", "訂閱連結", "Sing-Box", "远程输入", "遠程輸入", "遠端輸入", "扫码或进入网址", "掃碼或進入網址", "点这里直接输入", "點這裏直接輸入", "點這裡直接輸入", "do=input",
            // 「B站未登录 / 去登录 / 不再提醒」這類叫你登入的提示
            "未登录", "未登錄", "不再提醒", "不再提示", "去登录", "去登錄",
            // 站點自己的「使用須知／我已同意」：不能按返回關掉，每一頁都擋住遙控器（2026-12-24 壓力測試）
            "使用须知", "接口仅为测试", "接口僅為測試", "仅供测试", "我已同意", "我已阅读", "同意并继续"};

    /** 設定 → 雲盤帳號 → 「自動關掉站點跳出的視窗」，預設開。 */
    public static boolean isAutoClose() {
        return com.github.catvod.utils.Prefers.getBoolean(KEY_AUTO_CLOSE, true);
    }
    private static final Map<View, Boolean> handled = Collections.synchronizedMap(new WeakHashMap<>());
    private static final Runnable tick = CloudLoginWatcher::tick;
    private static boolean running;
    private static boolean broken;
    private static int errors;

    public static void start() {
        if (running || broken) return;
        running = true;
        App.post(tick, INTERVAL);
    }

    private static void tick() {
        if (App.activity() == null || broken) {
            running = false;
            return;
        }
        try {
            // 「測試優先」只在測試畫面（或站點自己開的畫面）在最上面時才生效：
            // 使用者停掉測試、回到首頁打開「換倉口」這類 App 自己的視窗，絕對不能被自動關掉
            android.app.Activity top0 = App.activity();
            boolean appScreen = top0.getClass().getName().startsWith("com.fongmi.android.tv.") && !(top0 instanceof com.fongmi.android.tv.ui.activity.SelfTestActivity);
            // 站點程序裡的視窗全是站點開的，主程式在測試就一律關
            boolean remote = com.fongmi.android.tv.api.remote.SpiderProcess.isSpider();
            boolean testing = remote ? com.fongmi.android.tv.api.remote.SpiderProcess.isTesting() : com.fongmi.android.tv.api.source.SelfTest.isActive() && !appScreen;
            View top = App.activity().getWindow().getDecorView();
            for (View root : windowRoots()) {
                if (root == null || !root.isShown() || handled.containsKey(root)) continue;
                if (root == top) {
                    if (testing) testFirst(root);
                    continue;
                }
                handle(root);
                if (testing && !handled.containsKey(root)) testFirst(root);
            }
            if (!testing) seen.clear();
            errors = 0;
        } catch (Throwable e) {
            // 偶爾一次失敗（視窗剛好在這時關掉）不算；連續 5 次才放棄
            if (++errors >= 5) {
                broken = true;
                running = false;
                return;
            }
        }
        App.post(tick, INTERVAL);
    }

    /** 每個視窗第一次看到的時間（自主測試「測試優先」用）。 */
    private static final Map<View, Long> seen = Collections.synchronizedMap(new WeakHashMap<>());
    /** 站點跳出的小視窗：看到 1.6 秒後關掉（留時間給上面的自動登入先處理）。 */
    private static final long TEST_DIALOG_GRACE = 1600;
    /** 站點自己開、要人輸入的整個畫面：20 秒沒動就關掉回到測試畫面（載入中的畫面不算，見 isLoading）。 */
    private static final long TEST_SCREEN_GRACE = 20000;

    /**
     * 自主測試「測試優先」：測試進行中，除了 App 自己的畫面，站點跳出的任何視窗／畫面（不管寫什麼字）都自動關掉，
     * 讓測試一路跑完。使用者自己按遙控器還是一樣會停止測試（那是測試畫面處理的）。
     */
    private static void testFirst(View root) {
        android.app.Activity owner = activityOf(root);
        boolean screen = owner != null && owner.getWindow() != null && owner.getWindow().getDecorView() == root;
        // App 自己的整個畫面（測試畫面、首頁…）不動；站點的畫面類別不在 App 的套件裡
        if (screen && owner.getClass().getName().startsWith("com.fongmi.android.tv.")) return;
        if (owner == null && root.getContext().getClass().getName().startsWith("com.fongmi.android.tv.")) return;
        long now = android.os.SystemClock.uptimeMillis();
        List<TextView> texts = new ArrayList<>();
        collect(root, texts);
        // ⚠ 站點正在載入（「正在读取扩展配置」進度條等）絕對不能關：一關站點就中止、甚至整個 App 被站點結束，測試就停了。
        // 載入中就重新計時，等它變成真正要人操作的視窗才處理。
        if (isLoading(root, texts)) {
            seen.put(root, now);
            return;
        }
        Long first = seen.get(root);
        if (first == null) {
            seen.put(root, now);
            return;
        }
        if (now - first < (screen ? TEST_SCREEN_GRACE : TEST_DIALOG_GRACE)) return;
        handled.put(root, true);
        if (screen) {
            // 整個畫面：只關「要人輸入／設定」的那種（有輸入框或已知的彈窗字），其他的留著不動
            if (!hasInput(root, texts)) return;
            if (!owner.isFinishing()) owner.finish();
            return;
        }
        close(root, texts);
    }

    private static final String[] LOADING = {"正在", "读取", "讀取", "加载", "加載", "載入", "载入", "请稍", "請稍", "稍候", "loading", "Loading", "%"};

    private static boolean isLoading(View root, List<TextView> texts) {
        if (hasVisible(root, android.widget.ProgressBar.class)) return true;
        for (TextView t : texts) {
            if (t instanceof EditText || !t.isShown()) continue;
            String s = String.valueOf(t.getText());
            for (String word : LOADING) if (s.contains(word)) return true;
        }
        return false;
    }

    private static boolean hasInput(View root, List<TextView> texts) {
        for (TextView t : texts) {
            if (!t.isShown()) continue;
            if (t instanceof EditText) return true;
            String s = String.valueOf(t.getText());
            for (String word : POPUP) if (s.contains(word)) return true;
        }
        return false;
    }

    private static boolean hasVisible(View view, Class<?> type) {
        if (!view.isShown()) return false;
        if (type.isInstance(view)) return true;
        if (view instanceof ViewGroup group) for (int i = 0; i < group.getChildCount(); i++) if (hasVisible(group.getChildAt(i), type)) return true;
        return false;
    }

    private static android.app.Activity activityOf(View root) {
        android.content.Context context = root.getContext();
        while (context instanceof android.content.ContextWrapper) {
            if (context instanceof android.app.Activity) return (android.app.Activity) context;
            context = ((android.content.ContextWrapper) context).getBaseContext();
        }
        return null;
    }

    @SuppressWarnings("unchecked")
    private static List<View> windowRoots() throws Exception {
        Class<?> global = Class.forName("android.view.WindowManagerGlobal");
        Object instance = global.getMethod("getInstance").invoke(null);
        Field field = global.getDeclaredField("mViews");
        field.setAccessible(true);
        Object views = field.get(instance);
        return views instanceof List ? new ArrayList<>((List<View>) views) : Collections.emptyList();
    }

    private static void handle(View root) {
        List<TextView> texts = new ArrayList<>();
        collect(root, texts);
        if (App.activity() instanceof com.fongmi.android.tv.ui.activity.CloudAccountActivity) return;
        CloudAccount account = null;
        boolean popup = false;
        boolean cookie = false;
        for (TextView t : texts) {
            if (t instanceof EditText) continue;
            String s = String.valueOf(t.getText());
            String plain = plain(t);
            for (String word : POPUP) if (s.contains(word) || plain.contains(word)) popup = true;
            if (s.toLowerCase(java.util.Locale.ROOT).contains("cookie")) cookie = true;
            if (account == null && (s.contains("登录") || s.contains("登錄")) && (s.contains("盘") || s.contains("盤"))) account = CloudAccount.forTitle(s);
        }
        // Cookie 視窗（例如「123社区 手动输入Cookie」）標題不一定有「登录」：只要任何一行提到雲盤名字就算
        if (cookie && account == null) {
            for (TextView t : texts) {
                if (t instanceof EditText) continue;
                account = CloudAccount.forTitle(String.valueOf(t.getText()));
                if (account != null) break;
            }
        }
        if (account == null && !popup) {
            allowBack(root, texts);
            return;
        }
        handled.put(root, true);
        if (cookie && account != null && !account.isSkipped() && account.hasCookie()) {
            fillCookie(account, texts);
            return;
        }
        if (!cookie && account != null && !account.isSkipped() && account.hasAccount()) {
            fill(account, texts);
            return;
        }
        if ((account != null && account.isSkipped()) || isAutoClose()) close(root, texts);
    }

    /** 字中間常被加空白排版（「我 已 同 意」），比對時拿掉。 */
    private static String plain(TextView view) {
        return String.valueOf(view.getText()).replaceAll("[\\s\u00a0\u3000]+", "");
    }

    /** 站點的視窗第一次看到的時間；已經放行返回鍵的記成 -1。 */
    private static final Map<View, Long> foreign = Collections.synchronizedMap(new WeakHashMap<>());
    /** 顯示「載入中」的站點視窗，超過這個時間才讓使用者按返回關掉。 */
    private static final long LOADING_GRACE = 20_000;

    /**
     * 不認得的站點視窗不自動關，但至少要能按返回鍵離開：站點常把視窗設成不能取消，
     * 裡面又沒有遙控器按得到的按鈕，畫面就整個卡住（2026-12-24 壓力測試）。
     */
    private static void allowBack(View root, List<TextView> texts) {
        Long first = foreign.get(root);
        if (first != null && first < 0) return;
        android.app.Dialog dialog = dialogOf(root);
        if (dialog == null) return;
        String name = dialog.getClass().getName();
        // App 自己的視窗都是 androidx／material 的；站點用的是系統內建的或自己寫的
        if (name.startsWith("androidx.") || name.startsWith("com.google.android.material.") || name.startsWith("com.fongmi.")) {
            foreign.put(root, -1L);
            return;
        }
        long now = android.os.SystemClock.uptimeMillis();
        if (first == null) foreign.put(root, first = now);
        if (isLoading(root, texts) && now - first < LOADING_GRACE) return;
        dialog.setCancelable(true);
        foreign.put(root, -1L);
    }

    private static void close(View root, List<TextView> texts) {
        hideKeyboard(root);
        // 「选择域名」這種沒有取消鍵的：按「当前」= 維持現在的域名
        for (String label : new String[]{"不再提醒", "不再提示", "以后再说", "以後再說", "暂不登录", "暫不登錄", "我知道了", "知道了", "取消", "关闭", "關閉", "关 闭", "Cancel", "Close", "当前", "當前", "我已同意", "同意并继续", "我已阅读", "我已阅读并同意", "已同意", "同意"}) {
            View button = find(texts, label);
            if (button != null) {
                button.performClick();
                // 按了還沒關（例如「当前」只是選項）：0.6 秒後再補一個返回
                App.post(() -> {
                    if (root.isAttachedToWindow() && root.isShown()) back(root);
                }, 600);
                App.post(() -> forceDismiss(root), 1500);
                return;
            }
        }
        back(root);
        // 有些視窗（例如「百度网盘登录」RefreshToken 框）不能按返回關、也沒有取消鍵：1.5 秒後還在就直接把它收掉
        App.post(() -> forceDismiss(root), 1500);
    }

    /** 收起螢幕鍵盤（站點的登入框一跳出來，電視的輸入法就蓋住整個畫面）。 */
    private static void hideKeyboard(View root) {
        try {
            View focus = root.findFocus();
            if (focus != null) focus.clearFocus();
            android.view.inputmethod.InputMethodManager imm = (android.view.inputmethod.InputMethodManager) App.get().getSystemService(android.content.Context.INPUT_METHOD_SERVICE);
            if (imm != null) imm.hideSoftInputFromWindow(root.getWindowToken(), 0);
        } catch (Throwable ignored) {
        }
    }

    /** 視窗還在：找出它背後的對話框直接 dismiss；不是對話框（站點自己加的浮動視窗）就把它從畫面移除。整頁畫面不動。 */
    private static void forceDismiss(View root) {
        if (!root.isAttachedToWindow() || !root.isShown()) return;
        hideKeyboard(root);
        try {
            Object callback = callbackOf(root);
            if (callback instanceof android.app.Activity) return;
            if (callback instanceof android.app.Dialog) {
                ((android.app.Dialog) callback).dismiss();
                return;
            }
            android.view.WindowManager wm = (android.view.WindowManager) root.getContext().getSystemService(android.content.Context.WINDOW_SERVICE);
            if (wm != null) wm.removeViewImmediate(root);
        } catch (Throwable ignored) {
        }
    }

    /** 視窗背後的對話框；不是對話框就回傳 null。 */
    private static android.app.Dialog dialogOf(View root) {
        try {
            Object callback = callbackOf(root);
            return callback instanceof android.app.Dialog ? (android.app.Dialog) callback : null;
        } catch (Throwable e) {
            return null;
        }
    }

    private static Object callbackOf(View root) throws Exception {
        Class<?> type = root.getClass();
        while (type != null) {
            try {
                Field field = type.getDeclaredField("mWindow");
                field.setAccessible(true);
                Object window = field.get(root);
                return window instanceof android.view.Window ? ((android.view.Window) window).getCallback() : null;
            } catch (NoSuchFieldException e) {
                type = type.getSuperclass();
            }
        }
        return null;
    }

    /** 目前所有視窗的類型與文字（壓力測試卡住時記下來）。 */
    public static String describe() {
        StringBuilder out = new StringBuilder();
        try {
            for (View root : windowRoots()) {
                if (root == null) continue;
                android.app.Dialog dialog = dialogOf(root);
                android.app.Activity owner = activityOf(root);
                out.append(root.hasWindowFocus() ? "*" : "-").append(root.isShown() ? "" : "(hidden)")
                        .append(dialog != null ? dialog.getClass().getName() : root.getClass().getSimpleName())
                        .append('@').append(owner == null ? "" : owner.getClass().getSimpleName()).append(' ');
                List<TextView> texts = new ArrayList<>();
                collect(root, texts);
                int count = 0;
                for (TextView t : texts) if (t.isShown() && t.length() > 0 && count++ < 8) out.append(plain(t), 0, Math.min(24, plain(t).length())).append('/');
                out.append('\n');
            }
        } catch (Throwable e) {
            out.append(e);
        }
        return out.toString();
    }

    private static void back(View root) {
        // 都沒有按鈕可按：送一個「返回」給那個視窗，跟使用者按返回鍵一樣把它關掉
        try {
            long now = android.os.SystemClock.uptimeMillis();
            root.dispatchKeyEvent(new android.view.KeyEvent(now, now, android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_BACK, 0));
            root.dispatchKeyEvent(new android.view.KeyEvent(now, now, android.view.KeyEvent.ACTION_UP, android.view.KeyEvent.KEYCODE_BACK, 0));
        } catch (Throwable ignored) {
        }
    }

    private static void fill(CloudAccount account, List<TextView> texts) {
        List<EditText> edits = new ArrayList<>();
        for (TextView t : texts) if (t instanceof EditText && t.isShown()) edits.add((EditText) t);
        if (edits.size() < 2) return;
        edits.get(0).setText(account.getUser());
        edits.get(1).setText(account.getPassword());
        for (TextView t : texts) if (t instanceof CheckBox && String.valueOf(t.getText()).contains("记住") || t instanceof CheckBox && String.valueOf(t.getText()).contains("記住")) ((CheckBox) t).setChecked(true);
        View login = find(texts, "账号登录");
        if (login == null) login = find(texts, "賬號登錄");
        if (login == null) login = find(texts, "帳號登錄");
        if (login == null) login = find(texts, "登录");
        if (login == null) login = find(texts, "确定");
        if (login != null) login.performClick();
    }

    private static void fillCookie(CloudAccount account, List<TextView> texts) {
        EditText edit = null;
        for (TextView t : texts) if (t instanceof EditText && t.isShown()) { edit = (EditText) t; break; }
        if (edit == null) return;
        // 站點的輸入框可能設了字數上限，會把長 Cookie 截斷
        edit.setFilters(new android.text.InputFilter[0]);
        edit.setText(account.getCookie());
        for (String label : new String[]{"确定", "確定", "保存", "确认", "確認", "OK", "提交"}) {
            View button = find(texts, label);
            if (button != null) {
                button.performClick();
                return;
            }
        }
    }

    private static View find(List<TextView> texts, String label) {
        for (TextView t : texts) {
            if (t instanceof EditText || !t.isShown()) continue;
            if (!String.valueOf(t.getText()).trim().equals(label) && !plain(t).equals(label)) continue;
            if (t.isClickable() || t.hasOnClickListeners()) return t;
            // 按鈕的字常包在可以按的外框裡（往上找 3 層）
            android.view.ViewParent p = t.getParent();
            for (int i = 0; i < 3 && p instanceof View parent; i++, p = parent.getParent()) if (parent.isClickable() || parent.hasOnClickListeners()) return parent;
        }
        return null;
    }

    private static void collect(View view, List<TextView> out) {
        if (view instanceof TextView) out.add((TextView) view);
        if (view instanceof ViewGroup group) for (int i = 0; i < group.getChildCount(); i++) collect(group.getChildAt(i), out);
    }
}
