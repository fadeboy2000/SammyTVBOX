package com.fongmi.android.tv.server;

import android.text.TextUtils;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.api.source.CloudAccount;
import com.fongmi.android.tv.utils.Task;
import com.github.catvod.utils.Asset;
import com.github.catvod.utils.Util;

import java.net.HttpURLConnection;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.Proxy;
import java.net.URL;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import fi.iki.elonen.NanoHTTPD;

/**
 * 設定 → 雲盤帳號 → 「用手機傳送 Cookie」：手機掃 QR 碼打開這個網頁，貼上 Cookie 後整串送到電視。
 *
 * <p>夸克的 Cookie 動輒幾千字，遙控器 App／投放鍵盤會截斷；這裡用 POST 本文傳送，沒有網址長度限制，
 * 並且比對字數，少一個字就不存。</p>
 *
 * <p>用自己的埠，不跟播放代理共用的 {@link Nano} 混在一起：那邊讀取逾時只有 0.5 秒，手機 Wi-Fi 稍慢就會被斷線，
 * 而且站點大量連線時會排隊。這裡只在電視上那個畫面開著時才開，關掉就停。</p>
 *
 * <p>網址要帶當次隨機產生的代碼；網頁不會顯示已存的 Cookie。</p>
 */
public class CookiePush extends NanoHTTPD {

    private static final int PORT = 8866;
    private static final int READ_TIMEOUT = 15000;

    /** 都在主執行緒呼叫。 */
    public interface Listener {
        /** 手機已經打開網頁。 */
        void onConnected();

        /** 存好了，length 是字數。 */
        void onSaved(int length);

        /** 機器連不到自己的區網網址：手機一定也連不上。 */
        void onUnreachable();
    }

    private final CloudAccount account;
    private final Listener listener;
    private final String code;

    private CookiePush(int port, CloudAccount account, Listener listener) {
        super(port);
        this.account = account;
        this.listener = listener;
        this.code = String.format(Locale.US, "%06d", new SecureRandom().nextInt(1000000));
    }

    /** 開始接收；埠都被占用時回傳 null。 */
    public static CookiePush open(CloudAccount account, Listener listener) {
        for (int port = PORT; port < PORT + 20; port++) {
            CookiePush server = new CookiePush(port, account, listener);
            try {
                server.start(READ_TIMEOUT);
                Task.execute(server::check);
                return server;
            } catch (Throwable e) {
                server.stop();
            }
        }
        return null;
    }

    public void close() {
        Task.execute(this::stop);
    }

    /** 手機可以用的網址，第一個最可能通；同時接網路線和 Wi-Fi 的機器會有兩個。 */
    public List<String> getUrls() {
        List<String> ips = new ArrayList<>();
        ips.add(Util.getIp());
        try {
            for (NetworkInterface nif : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!nif.isUp() || !nif.getName().matches("(wlan|eth).*")) continue;
                for (InetAddress address : Collections.list(nif.getInetAddresses())) {
                    if (address instanceof Inet4Address && !ips.contains(address.getHostAddress())) ips.add(address.getHostAddress());
                }
            }
        } catch (Exception ignored) {
        }
        List<String> urls = new ArrayList<>();
        for (String ip : ips) if (!TextUtils.isEmpty(ip)) urls.add("http://" + ip + ":" + getListeningPort() + "/cookie?c=" + code);
        return urls;
    }

    private void check() {
        for (String url : getUrls()) {
            try {
                HttpURLConnection connection = (HttpURLConnection) new URL(url.replaceAll("/cookie.*", "/ping")).openConnection(Proxy.NO_PROXY);
                connection.setConnectTimeout(3000);
                connection.setReadTimeout(3000);
                if (connection.getResponseCode() == 200) return;
            } catch (Exception ignored) {
            }
        }
        if (isAlive()) App.post(listener::onUnreachable);
    }

    /** 去掉換行和「Cookie:」開頭（從瀏覽器開發工具複製時常會帶到）。 */
    public static String clean(String text) {
        String s = text.replaceAll("[\\r\\n]+", "").trim();
        return s.regionMatches(true, 0, "cookie:", 0, 7) ? s.substring(7).trim() : s;
    }

    @Override
    public Response serve(IHTTPSession session) {
        if (session.getUri().equals("/ping")) return Nano.ok();
        if (!session.getUri().equals("/cookie")) return Nano.error(Response.Status.NOT_FOUND, "");
        if (session.getMethod() == Method.POST) parse(session);
        Map<String, String> params = session.getParms();
        boolean valid = code.equals(params.get("c"));
        if (session.getMethod() == Method.POST) return valid ? save(params) : Nano.error(Response.Status.FORBIDDEN, "這個頁面已經失效，請在電視上重新打開「用手機傳送 Cookie」，再掃一次 QR 碼。");
        if (valid) App.post(listener::onConnected);
        return page(valid ? account.getName() : "", valid);
    }

    private void parse(IHTTPSession session) {
        try {
            session.parseBody(new HashMap<>());
        } catch (Exception ignored) {
            // 沒收完：save() 比對字數時會請手機重送
        }
    }

    private Response page(String name, boolean valid) {
        String html = Asset.read("cookie.html").replace("{{name}}", name).replace("{{state}}", valid ? "ready" : "expired");
        Response response = newFixedLengthResponse(Response.Status.OK, "text/html; charset=utf-8", html);
        response.addHeader("Cache-Control", "no-store");
        return response;
    }

    private Response save(Map<String, String> params) {
        String text = params.get("text");
        // 網路太慢時本文可能沒收完：字數不符就請手機重送，不存殘缺的 Cookie
        if (text == null || !String.valueOf(text.length()).equals(params.get("len"))) return Nano.error(Response.Status.BAD_REQUEST, "沒有收完整，請再按一次「傳送」。");
        String cookie = clean(text);
        if (TextUtils.isEmpty(cookie)) return Nano.error(Response.Status.BAD_REQUEST, "內容是空的，請先貼上 Cookie。");
        if (!account.saveCookie(cookie)) return Nano.error("電視儲存失敗，請再試一次。");
        App.post(() -> listener.onSaved(cookie.length()));
        return Nano.ok(String.valueOf(cookie.length()));
    }
}
