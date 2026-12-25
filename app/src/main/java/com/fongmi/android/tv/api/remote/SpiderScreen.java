package com.fongmi.android.tv.api.remote;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.Application;
import android.app.Dialog;
import android.content.Context;
import android.content.Intent;
import android.os.Binder;
import android.os.Bundle;
import android.os.IBinder;
import android.util.Log;
import android.view.Window;
import android.view.WindowManager;

import com.fongmi.android.tv.App;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 「:site」程序裡給站點程式用的畫面（2026-12-25）。
 *
 * <p>站點要跳出登入、設定視窗時，會先找「目前的 Activity」。站點程序裡沒有任何畫面，所以準備一個替身：
 * 它自己沒有內容，只把視窗掛到主程式目前畫面的識別碼上，看起來、按起來都和站點以前直接開在主程式裡一樣。</p>
 */
public final class SpiderScreen {

    private static final String TAG = "SpiderScreen";
    /** 站點用這個方式得知目前畫面：替身建好時補通知。 */
    private static final List<Application.ActivityLifecycleCallbacks> callbacks = new ArrayList<>();
    private static Stub stub;

    private SpiderScreen() {
    }

    /** 主程式換了畫面。 */
    static void attach(IBinder token) {
        if (token == null) return;
        App.post(() -> {
            try {
                boolean first = stub == null;
                if (first) stub = new Stub();
                stub.attach(token);
                if (!first) return;
                register(stub);
                App.setActivity(stub);
                for (Application.ActivityLifecycleCallbacks callback : new ArrayList<>(callbacks)) notify(callback);
                com.fongmi.android.tv.utils.CloudLoginWatcher.start();
            } catch (Throwable e) {
                Log.w(TAG, "attach", e);
            }
        });
    }

    /** 站點程式向 App 登記「畫面切換時通知我」。 */
    public static void watch(Application.ActivityLifecycleCallbacks callback) {
        App.post(() -> {
            callbacks.add(callback);
            if (stub != null) notify(callback);
        });
    }

    private static void notify(Application.ActivityLifecycleCallbacks callback) {
        try {
            callback.onActivityCreated(stub, null);
            callback.onActivityStarted(stub);
            callback.onActivityResumed(stub);
        } catch (Throwable e) {
            Log.w(TAG, "notify", e);
        }
    }

    /** 大多數站點是直接翻系統的畫面清單（ActivityThread.mActivities）找沒有暫停的那個：把替身登記進去。 */
    @SuppressLint({"PrivateApi", "DiscouragedPrivateApi"})
    @SuppressWarnings("unchecked")
    private static void register(Activity activity) throws Exception {
        Class<?> type = Class.forName("android.app.ActivityThread");
        Object thread = type.getMethod("currentActivityThread").invoke(null);
        Field field = type.getDeclaredField("mActivities");
        field.setAccessible(true);
        Object record = newRecord(Class.forName("android.app.ActivityThread$ActivityClientRecord"));
        set(record, "activity", activity);
        set(record, "paused", false);
        ((Map<Object, Object>) field.get(thread)).put(new Binder(), record);
    }

    @SuppressLint("DiscouragedPrivateApi")
    private static Object newRecord(Class<?> type) throws Exception {
        try {
            Constructor<?> constructor = type.getDeclaredConstructor();
            constructor.setAccessible(true);
            return constructor.newInstance();
        } catch (NoSuchMethodException e) {
            // 新版系統不讓反射看到這個建構子：直接配置物件
            Class<?> unsafe = Class.forName("sun.misc.Unsafe");
            Field field = unsafe.getDeclaredField("theUnsafe");
            field.setAccessible(true);
            return unsafe.getMethod("allocateInstance", Class.class).invoke(field.get(null), type);
        }
    }

    /** 照站點常見的寫法找目前畫面再開視窗（只有模擬器測試會呼叫）。 */
    @SuppressLint({"PrivateApi", "DiscouragedPrivateApi"})
    static String testDialog() throws Exception {
        java.util.concurrent.FutureTask<String> task = new java.util.concurrent.FutureTask<>(() -> {
            Class<?> type = Class.forName("android.app.ActivityThread");
            Field field = type.getDeclaredField("mActivities");
            field.setAccessible(true);
            for (Object record : ((Map<?, ?>) field.get(type.getMethod("currentActivityThread").invoke(null))).values()) {
                Field paused = record.getClass().getDeclaredField("paused");
                paused.setAccessible(true);
                if (paused.getBoolean(record)) continue;
                Field activity = record.getClass().getDeclaredField("activity");
                activity.setAccessible(true);
                Activity found = (Activity) activity.get(record);
                android.widget.EditText input = new android.widget.EditText(found);
                new android.app.AlertDialog.Builder(found).setTitle("站點視窗測試").setView(input).setPositiveButton("好", null).show();
                return found.getClass().getSimpleName();
            }
            return "none";
        });
        App.post(task);
        return task.get(10, java.util.concurrent.TimeUnit.SECONDS);
    }

    private static void set(Object target, String name, Object value) throws Exception {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }

    @SuppressLint("Registered")
    private static final class Stub extends Activity {

        private final Window window;

        Stub() {
            // 主題放在外層：Activity.setTheme() 會去動系統才有的視窗，替身沒有
            attachBaseContext(new android.view.ContextThemeWrapper(App.get(), App.get().getApplicationInfo().theme));
            window = new Dialog(App.get()).getWindow();
            try {
                Field field = Activity.class.getDeclaredField("mApplication");
                field.setAccessible(true);
                field.set(this, App.get());
            } catch (Throwable e) {
                Log.w(TAG, "application", e);
            }
        }

        void attach(IBinder token) {
            window.setWindowManager((WindowManager) App.get().getSystemService(Context.WINDOW_SERVICE), token, "site", true);
        }

        @Override
        protected void onApplyThemeResource(android.content.res.Resources.Theme theme, int resid, boolean first) {
            theme.applyStyle(resid, true);
        }

        @Override
        public Window getWindow() {
            return window;
        }

        @Override
        public WindowManager getWindowManager() {
            return window.getWindowManager();
        }

        @Override
        public Object getSystemService(String name) {
            // 建構途中（window 還沒好）也會被呼叫
            if (Context.WINDOW_SERVICE.equals(name) && window != null) return window.getWindowManager();
            return Context.WINDOW_SERVICE.equals(name) ? App.get().getSystemService(name) : super.getSystemService(name);
        }

        @Override
        public void startActivity(Intent intent) {
            startActivity(intent, null);
        }

        @Override
        public void startActivity(Intent intent, Bundle options) {
            App.get().startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), options);
        }

        @Override
        public void startActivityForResult(Intent intent, int requestCode, Bundle options) {
            startActivity(intent, options);
        }

        @Override
        public void finish() {
        }
    }
}
