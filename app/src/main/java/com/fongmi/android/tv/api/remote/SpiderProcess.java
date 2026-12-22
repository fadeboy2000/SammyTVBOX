package com.fongmi.android.tv.api.remote;

import android.app.Application;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.Looper;
import android.os.Parcel;
import android.util.Log;

import com.github.catvod.bean.Doh;
import com.github.catvod.net.OkHttp;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;

/**
 * 搜尋站點用的獨立程序「:spider」（2026-12-22，Mina：搜尋時常常當機，顯示程式被系統關閉）。
 *
 * <p>盒子上傳的記錄（E104）全是「訊號 11」，而且系統沒有記成原生崩潰、也沒有 tombstone：
 * 這是站點自己載入的原生程式裝了訊號處理、出事時直接把整個程序結束。Java 層攔不到，
 * 所以把「一口氣跑上百個站點」的搜尋搬到另一個程序：站點弄掛的只會是這個程序，
 * 主畫面、搜尋結果都還在，下一個站點會自動重開程序接著搜。</p>
 *
 * <p>這個程序只做站點的 searchContent，不跑 App.onCreate 裡的其他工作（檢查倉口、上傳記錄、
 * 心跳……），也不寫主程式的設定檔（見 {@link #prefs}）。</p>
 */
public final class SpiderProcess {

    public static final String SUFFIX = ":spider";
    /** 超過這個長度的字串改用檔案傳（Binder 一次傳輸上限約 1MB，單向呼叫更小）。 */
    private static final int INLINE = 64 * 1024;
    private static final String TAG = "SpiderProcess";
    private static volatile Boolean spider;

    private SpiderProcess() {
    }

    /** 目前是不是在站點程序裡。 */
    public static boolean isSpider() {
        Boolean value = spider;
        if (value != null) return value;
        String name = processName();
        value = name != null && name.endsWith(SUFFIX);
        spider = value;
        return value;
    }

    private static String processName() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) return Application.getProcessName();
        try (FileInputStream in = new FileInputStream("/proc/self/cmdline")) {
            byte[] buf = new byte[256];
            int n = in.read(buf);
            int len = 0;
            while (len < n && buf[len] != 0) len++;
            return new String(buf, 0, len, StandardCharsets.UTF_8);
        } catch (Throwable e) {
            return null;
        }
    }

    /** 站點程序啟動：只準備站點會用到的網路設定，其餘都不做。 */
    public static void onCreate(Context context) {
        // 站點會開 WebView：兩個程序共用同一個 WebView 資料夾會直接閃退（b133 E203，crbug 558377）
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            try {
                android.webkit.WebView.setDataDirectorySuffix("spider");
            } catch (Throwable e) {
                Log.w(TAG, "webview suffix", e);
            }
        }
        try {
            OkHttp.dns().setDoh(() -> Doh.objectFrom(com.fongmi.android.tv.setting.Setting.getDoh()));
        } catch (Throwable e) {
            Log.w(TAG, "doh", e);
        }
        // 站點自己開的背景執行緒丟出錯誤：只結束那條執行緒；主執行緒出錯才讓這個程序結束（主程式不受影響）
        Thread main = Looper.getMainLooper().getThread();
        Thread.UncaughtExceptionHandler original = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((thread, error) -> {
            if (thread != main) {
                Log.w(TAG, "spider thread died: " + thread.getName(), error);
                return;
            }
            if (original != null) original.uncaughtException(thread, error);
            else android.os.Process.killProcess(android.os.Process.myPid());
        });
        clean(dir(context), 0);
    }

    /**
     * 站點程序不能寫主程式的預設設定檔：SharedPreferences 存檔時是整份覆蓋，
     * 站點程序手上是啟動時讀到的舊內容，一寫就會蓋掉主程式之後改的設定、紀錄。
     * 所以在站點程序裡改用一份「啟動時複製出來」的設定檔，讀得到主程式的設定，寫入只留在副本。
     */
    public static SharedPreferences prefs(Context base, String name, SharedPreferences real) {
        if (!(base.getPackageName() + "_preferences").equals(name)) return real;
        synchronized (SpiderProcess.class) {
            SharedPreferences shadow = base.getSharedPreferences(name + "_spider", Context.MODE_PRIVATE);
            if (!shadowReady) {
                SharedPreferences.Editor editor = shadow.edit().clear();
                for (Map.Entry<String, ?> entry : real.getAll().entrySet()) put(editor, entry.getKey(), entry.getValue());
                editor.commit();
                shadowReady = true;
            }
            return shadow;
        }
    }

    private static boolean shadowReady;

    @SuppressWarnings("unchecked")
    private static void put(SharedPreferences.Editor editor, String key, Object value) {
        if (value instanceof String v) editor.putString(key, v);
        else if (value instanceof Integer v) editor.putInt(key, v);
        else if (value instanceof Long v) editor.putLong(key, v);
        else if (value instanceof Float v) editor.putFloat(key, v);
        else if (value instanceof Boolean v) editor.putBoolean(key, v);
        else if (value instanceof java.util.Set<?> v) editor.putStringSet(key, (java.util.Set<String>) v);
    }

    // ---- 兩個程序之間傳字串（太長就放檔案） ----------------------------------------------------

    static File dir(Context context) {
        File dir = new File(context.getCacheDir(), "spider_ipc");
        if (!dir.exists()) dir.mkdirs();
        return dir;
    }

    /** 刪掉傳完沒被讀走的暫存檔（olderThan 毫秒以前的；0 = 全部）。 */
    static void clean(File dir, long olderThan) {
        File[] files = dir.listFiles();
        if (files == null) return;
        long now = System.currentTimeMillis();
        for (File file : files) if (olderThan == 0 || now - file.lastModified() > olderThan) file.delete();
    }

    static void writeBig(Parcel parcel, String text, File dir) {
        if (text == null) text = "";
        if (text.length() <= INLINE) {
            parcel.writeInt(0);
            parcel.writeString(text);
            return;
        }
        try {
            File file = File.createTempFile("ipc", ".txt", dir);
            try (FileOutputStream out = new FileOutputStream(file)) {
                out.write(text.getBytes(StandardCharsets.UTF_8));
            }
            parcel.writeInt(1);
            parcel.writeString(file.getAbsolutePath());
        } catch (Throwable e) {
            // 寫不了檔：退回直接傳，太大時由呼叫端收到錯誤
            parcel.writeInt(0);
            parcel.writeString(text);
        }
    }

    static String readBig(Parcel parcel) {
        int mode = parcel.readInt();
        String value = parcel.readString();
        if (mode == 0) return value == null ? "" : value;
        File file = new File(value);
        try {
            return new String(java.nio.file.Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
        } catch (Throwable e) {
            return "";
        } finally {
            file.delete();
        }
    }
}
