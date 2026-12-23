package com.fongmi.android.tv.api.source;

import android.text.TextUtils;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.R;
import com.fongmi.android.tv.api.loader.BaseLoader;
import com.fongmi.android.tv.utils.Task;
import com.github.catvod.net.OkHttp;
import com.github.catvod.utils.Crypto;
import com.github.catvod.utils.Path;
import com.github.catvod.utils.Prefers;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

/**
 * 把「雲盤帳號 → B 站」存的 Cookie 送到各種 B 站站點手上（b152，Mina：填好了站點還是要掃碼）。
 *
 * <p>站點程式各讀各的，不會跳視窗問：有的看站點設定的 cookie／cookies 欄位（{@link #applyExt}），
 * 有的看自己掃碼登入後存的檔案（{@link #files}）。那些檔案是站點程式規定的明文格式，
 * 跟使用者直接在站點裡掃碼登入留下的檔案一樣。</p>
 *
 * <p>使用者在站點裡自己掃碼登入的檔案不蓋掉也不刪掉：只有使用者剛按儲存時才覆寫，
 * 其餘時候只動內容還是我們上次寫的那一份。</p>
 */
public class BiliCookie {

    private static final String KEY_WRITTEN = "bili_cookie_written";
    private static final String KEY_STATE = "bili_cookie_state";
    private static final long CHECK_INTERVAL = 24 * 60 * 60 * 1000L;

    /** 解密一次就記著；null 表示還沒讀。 */
    private static volatile String cookie;
    private static boolean synced;

    /** 站點程式會讀的檔案：依序是 lubin776 的 Bili、FongMi CatVodSpider 的 Bili、dongliTV 的 Bili／BiliPGC。 */
    private static List<File> files() {
        return Arrays.asList(new File(Path.cache(), "bilibili_user"), new File(Path.root(), "TV/.bilibili"), new File(Path.root(), "TVData/cookie/.bilibili"));
    }

    private static String get() {
        String value = cookie;
        if (value == null) cookie = value = CloudAccount.bili().getCookie();
        return value;
    }

    /** 只貼了 SESSDATA 的值也收：補上名稱。 */
    static String normalize(String text) {
        String s = text.replaceAll("[\\r\\n]+", "").trim();
        return s.length() >= 30 && !s.contains("=") && !s.contains(";") && !s.contains(" ") ? "SESSDATA=" + s : s;
    }

    /** csp_Bili* 站點建立前呼叫：確定檔案寫好，並把 Cookie 放進站點設定。 */
    static String applyExt(String ext) {
        start();
        String value = get();
        if (TextUtils.isEmpty(value) || isExpired() || !ext.startsWith("{")) return ext;
        JsonObject o = JsonParser.parseString(ext).getAsJsonObject();
        o.addProperty("cookie", value);
        o.addProperty("cookies", value);
        return o.toString();
    }

    /** 每次啟動 App 做一次：系統清過快取時補寫檔案，順便（一天一次）看 Cookie 過期了沒。 */
    private static synchronized void start() {
        if (synced) return;
        synced = true;
        if (TextUtils.isEmpty(get())) return;
        if (!isExpired()) write(false);
        if (System.currentTimeMillis() - state("t", 0L) > CHECK_INTERVAL) Task.execute(BiliCookie::check);
    }

    /** 使用者剛存好或清掉 Cookie：更新檔案、讓已經開著的 B 站站點重新讀取，再向 B 站確認登入狀態。 */
    static void changed() {
        cookie = null;
        Prefers.remove(KEY_STATE);
        Task.execute(() -> {
            if (TextUtils.isEmpty(get())) delete();
            else write(true);
            BaseLoader.get().forget(BiliCookie::isBili);
            check();
        });
    }

    static boolean isBili(String api) {
        return api != null && api.startsWith("csp_Bili");
    }

    private static synchronized void write(boolean force) {
        String value = get();
        if (TextUtils.isEmpty(value)) return;
        String written = Prefers.getString(KEY_WRITTEN);
        for (File file : files()) {
            try {
                String now = Path.read(file);
                if (value.equals(now) || (!force && !now.isEmpty() && !Crypto.md5(now).equals(written))) continue;
                File parent = file.getParentFile();
                if (parent != null) parent.mkdirs();
                try (FileOutputStream out = new FileOutputStream(file)) {
                    out.write(value.getBytes(StandardCharsets.UTF_8));
                }
            } catch (Throwable ignored) {
                // 沒有儲存權限就只有內部那一份，其他站點還有設定欄位可用
            }
        }
        Prefers.put(KEY_WRITTEN, Crypto.md5(value));
    }

    private static synchronized void delete() {
        String written = Prefers.getString(KEY_WRITTEN);
        for (File file : files()) {
            try {
                String now = Path.read(file);
                if (!now.isEmpty() && Crypto.md5(now).equals(written)) file.delete();
            } catch (Throwable ignored) {
            }
        }
        Prefers.remove(KEY_WRITTEN);
    }

    /** 拿 Cookie 問 B 站「登入了沒」。連不上或回應看不懂就不下結論。會連網，要在背景呼叫。 */
    public static void check() {
        String value = get();
        if (TextUtils.isEmpty(value)) return;
        try {
            Map<String, String> headers = Map.of("Cookie", value, "Referer", "https://www.bilibili.com/", "User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/140.0.0.0 Safari/537.36");
            String text = OkHttp.string("https://api.bilibili.com/x/web-interface/nav", headers, 1024 * 1024, 10000);
            JsonObject data = JsonParser.parseString(text).getAsJsonObject().getAsJsonObject("data");
            JsonObject o = new JsonObject();
            o.addProperty("ok", data.get("isLogin").getAsBoolean());
            o.addProperty("name", data.has("uname") ? data.get("uname").getAsString() : "");
            o.addProperty("vip", data.has("vipStatus") && data.get("vipStatus").getAsInt() == 1);
            o.addProperty("t", System.currentTimeMillis());
            // 檢查途中又換了一份 Cookie：這個結果不是它的
            if (value.equals(get())) Prefers.put(KEY_STATE, o.toString());
        } catch (Throwable ignored) {
        }
    }

    private static JsonObject state() {
        try {
            return JsonParser.parseString(Prefers.getString(KEY_STATE)).getAsJsonObject();
        } catch (Throwable e) {
            return new JsonObject();
        }
    }

    private static long state(String key, long value) {
        JsonObject o = state();
        return o.has(key) ? o.get(key).getAsLong() : value;
    }

    private static boolean isExpired() {
        JsonObject o = state();
        return o.has("ok") && !o.get("ok").getAsBoolean();
    }

    /** 給設定頁看的說明；還沒有結論時是空字串。 */
    public static String getStatus() {
        String value = get();
        if (TextUtils.isEmpty(value)) return "";
        if (!value.contains("SESSDATA=")) return App.get().getString(R.string.cloud_bili_incomplete);
        JsonObject o = state();
        if (!o.has("ok")) return "";
        if (isExpired()) return App.get().getString(R.string.cloud_bili_expired);
        return App.get().getString(o.get("vip").getAsBoolean() ? R.string.cloud_bili_vip : R.string.cloud_bili_ok, o.get("name").getAsString());
    }
}
