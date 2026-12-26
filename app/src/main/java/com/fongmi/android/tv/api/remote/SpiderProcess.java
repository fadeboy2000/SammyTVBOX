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
 * <p>2026-12-25：正在看的站點（首頁、詳情、取得播放網址、影片代理、直播）也搬到另一個程序「:site」，
 * 主程式不再執行任何站點程式。</p>
 *
 * <p>這兩個程序只跑站點程式，不跑 App.onCreate 裡的其他工作（檢查倉口、上傳記錄、
 * 心跳……），也不寫主程式的設定檔（見 {@link #prefs}）。</p>
 */
public final class SpiderProcess {

    public static final String SUFFIX = ":spider";
    public static final String SITE_SUFFIX = ":site";
    public static final String RETRY_SUFFIX = ":retry";
    public static final String WEB_SUFFIX = ":web";
    /** 超過這個長度的字串改用檔案傳（Binder 一次傳輸上限約 1MB，單向呼叫更小）。 */
    private static final int INLINE = 64 * 1024;
    private static final String TAG = "SpiderProcess";
    private static volatile Boolean spider;

    private SpiderProcess() {
    }

    /** 主程式正在做自主測試（站點跳出的視窗一律關掉）。 */
    private static volatile boolean testing;
    private static volatile String doh;

    static void setTesting(boolean value) {
        testing = value;
    }

    public static boolean isTesting() {
        return testing;
    }

    static void setDoh(String value) {
        if (value.equals(doh)) return;
        doh = value;
        OkHttp.dns().setDoh(() -> Doh.objectFrom(value));
    }

    /** 「site」「spider」「retry」「web」：每個程序各用各的 WebView 資料夾和設定檔副本。 */
    private static String label() {
        String name = processName();
        return name == null || !name.contains(":") ? "spider" : name.substring(name.indexOf(':') + 1);
    }

    /** 目前是不是在站點程序裡。 */
    public static boolean isSpider() {
        Boolean value = spider;
        if (value != null) return value;
        String name = processName();
        value = name != null && (name.endsWith(SUFFIX) || name.endsWith(SITE_SUFFIX) || name.endsWith(RETRY_SUFFIX) || name.endsWith(WEB_SUFFIX));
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
                android.webkit.WebView.setDataDirectorySuffix(label());
            } catch (Throwable e) {
                Log.w(TAG, "webview suffix", e);
            }
        }
        try {
            OkHttp.dns().setDoh(() -> Doh.objectFrom(com.fongmi.android.tv.setting.Setting.getDoh()));
        } catch (Throwable e) {
            Log.w(TAG, "doh", e);
        }
        // 站點自己開的背景執行緒丟出錯誤：只結束那條執行緒
        Thread.setDefaultUncaughtExceptionHandler((thread, error) -> Log.w(TAG, "spider thread died: " + thread.getName(), error));
        guardMain();
        clean(dir(context), 0);
    }

    /**
     * 站點丟到主執行緒的工作出錯（常見：找不到畫面就開視窗）：只丟掉那一件，程序繼續跑，
     * 不然正在播放的影片代理會跟著斷掉。10 秒內出錯 50 次才當成壞掉、讓程序結束重開。
     */
    private static void guardMain() {
        new android.os.Handler(Looper.getMainLooper()).post(() -> {
            long start = 0;
            int count = 0;
            while (true) {
                try {
                    Looper.loop();
                } catch (Throwable error) {
                    Log.w(TAG, "spider main error", error);
                    long now = android.os.SystemClock.elapsedRealtime();
                    if (now - start > 10_000) {
                        start = now;
                        count = 0;
                    }
                    if (++count > 50) android.os.Process.killProcess(android.os.Process.myPid());
                }
            }
        });
    }

    /**
     * 站點程序不能寫主程式的預設設定檔：SharedPreferences 存檔時是整份覆蓋，
     * 站點程序手上是啟動時讀到的舊內容，一寫就會蓋掉主程式之後改的設定、紀錄。
     * 所以在站點程序裡改用一份「啟動時複製出來」的設定檔，讀得到主程式的設定，寫入只留在副本。
     *
     * <p>站點自己存的東西（{@link #SITE_DATA} 開頭，JS 站點的登入資料）例外：「:site」的副本重開後照舊保留，
     * 「:spider」啟動時也拿那一份，兩邊的登入狀態才一致。</p>
     */
    public static SharedPreferences prefs(Context base, String name, SharedPreferences real) {
        if (!(base.getPackageName() + "_preferences").equals(name)) return real;
        synchronized (SpiderProcess.class) {
            SharedPreferences shadow = base.getSharedPreferences(name + "_" + label(), Context.MODE_PRIVATE);
            if (!shadowReady) {
                Map<String, ?> site = base.getSharedPreferences(name + "_site", Context.MODE_PRIVATE).getAll();
                SharedPreferences.Editor editor = shadow.edit().clear();
                for (Map.Entry<String, ?> entry : real.getAll().entrySet()) put(editor, entry.getKey(), entry.getValue());
                for (Map.Entry<String, ?> entry : site.entrySet()) if (entry.getKey().startsWith(SITE_DATA)) put(editor, entry.getKey(), entry.getValue());
                editor.commit();
                shadowReady = true;
            }
            return shadow;
        }
    }

    private static boolean shadowReady;
    /** 和 quickjs 的 Local 用的前綴一致。 */
    private static final String SITE_DATA = "cache_";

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
