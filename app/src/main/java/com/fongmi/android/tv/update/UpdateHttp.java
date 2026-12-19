package com.fongmi.android.tv.update;

import com.github.catvod.net.OkHttp;

import java.net.ProxySelector;
import java.util.concurrent.TimeUnit;

import okhttp3.Authenticator;
import okhttp3.Call;
import okhttp3.Dns;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;

/**
 * 檢查更新、測節點、下載安裝包專用的連線（b104，Mina 回報：開機出現站點的「Go 多线程启动失败」後，
 * 手動檢查更新失敗、自動更新視窗數字不動）。
 *
 * <p>共用的 {@link OkHttp#client()} 會套用倉口配置裡的 proxy、hosts（自訂 DNS）、headers 與站點的攔截器，
 * 倉口或站點程式把 github 導到失效的代理／位址時，更新就整個連不上。更新只連 GitHub 與固定的加速節點，
 * 這裡改用系統 DNS、不走代理、不加倉口的標頭。仍共用連線池與調度器，{@code OkHttp.cancel(tag)} 照樣有效。</p>
 */
final class UpdateHttp {

    private static final long CONNECT = 15_000;
    private static final long READ = 30_000;
    /** 查版本資訊（幾 KB 的 JSON）的整體上限：一個來源卡住不會拖累後面的來源。 */
    private static final long CHECK_CALL = 20_000;

    private static volatile OkHttpClient client;
    private static volatile OkHttpClient checkClient;

    private UpdateHttp() {
    }

    static OkHttpClient client() {
        if (client == null) {
            synchronized (UpdateHttp.class) {
                if (client == null) client = plain(OkHttp.client().newBuilder()).connectTimeout(CONNECT, TimeUnit.MILLISECONDS).readTimeout(READ, TimeUnit.MILLISECONDS).writeTimeout(READ, TimeUnit.MILLISECONDS).build();
            }
        }
        return client;
    }

    /** 以共用 client 為底、去掉倉口設定：代理、自訂 DNS、各種攔截器；重新導向要跟。 */
    static OkHttpClient.Builder plain(OkHttpClient.Builder builder) {
        builder.interceptors().clear();
        builder.networkInterceptors().clear();
        ProxySelector system = ProxySelector.getDefault();
        if (system != null) builder.proxySelector(system);
        return builder.dns(Dns.SYSTEM).proxyAuthenticator(Authenticator.NONE).authenticator(Authenticator.NONE).followRedirects(true).followSslRedirects(true);
    }

    static Call newCall(String url, String tag) {
        return client().newCall(new Request.Builder().url(url).tag(tag).build());
    }

    /** 讀一份小檔（版本資訊）；失敗回空字串，和 {@code OkHttp.string} 一樣。 */
    static String string(String url) {
        if (url == null || !url.startsWith("http")) return "";
        if (checkClient == null) {
            synchronized (UpdateHttp.class) {
                if (checkClient == null) checkClient = client().newBuilder().callTimeout(CHECK_CALL, TimeUnit.MILLISECONDS).build();
            }
        }
        try (Response res = checkClient.newCall(new Request.Builder().url(url).build()).execute()) {
            if (!res.isSuccessful()) return "";
            return OkHttp.readLimited(res.body(), 2L * 1024 * 1024);
        } catch (Exception e) {
            e.printStackTrace();
            return "";
        }
    }
}
