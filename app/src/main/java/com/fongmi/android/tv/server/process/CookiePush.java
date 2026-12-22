package com.fongmi.android.tv.server.process;

import android.text.TextUtils;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.api.source.CloudAccount;
import com.fongmi.android.tv.server.Nano;
import com.fongmi.android.tv.server.impl.Process;
import com.github.catvod.utils.Asset;

import java.security.SecureRandom;
import java.util.Locale;
import java.util.Map;
import java.util.function.IntConsumer;

import fi.iki.elonen.NanoHTTPD;
import fi.iki.elonen.NanoHTTPD.IHTTPSession;
import fi.iki.elonen.NanoHTTPD.Response;

/**
 * 設定 → 雲盤帳號 → 「用手機傳送 Cookie」：手機掃 QR 碼打開這個網頁，貼上 Cookie 後整串送到電視。
 *
 * <p>夸克的 Cookie 動輒幾千字，遙控器 App／投放鍵盤會截斷；這裡用 POST 本文傳送，沒有網址長度限制，
 * 並且比對字數，少一個字就不存。</p>
 *
 * <p>只有電視上那個畫面開著時才收，而且網址要帶當次隨機產生的代碼；網頁不會顯示已存的 Cookie。</p>
 */
public class CookiePush implements Process {

    private record Session(String code, CloudAccount account, IntConsumer onSaved) {
    }

    private static volatile Session current;

    /** 開始接收，回傳給手機打開的路徑。onSaved 在主執行緒執行，參數是存好的字數。 */
    public static String open(CloudAccount account, IntConsumer onSaved) {
        String code = String.format(Locale.US, "%06d", new SecureRandom().nextInt(1000000));
        current = new Session(code, account, onSaved);
        return "/cookie?c=" + code;
    }

    public static void close() {
        current = null;
    }

    /** 去掉換行和「Cookie:」開頭（從瀏覽器開發工具複製時常會帶到）。 */
    public static String clean(String text) {
        String s = text.replaceAll("[\\r\\n]+", "").trim();
        return s.regionMatches(true, 0, "cookie:", 0, 7) ? s.substring(7).trim() : s;
    }

    @Override
    public boolean isRequest(IHTTPSession session, String url) {
        return url.startsWith("/cookie");
    }

    @Override
    public Response doResponse(IHTTPSession session, String url, Map<String, String> files) {
        Session target = current;
        Map<String, String> params = session.getParms();
        boolean valid = target != null && target.code().equals(params.get("c"));
        if (session.getMethod() == NanoHTTPD.Method.POST) return valid ? save(target, params) : Nano.error(Response.Status.FORBIDDEN, "這個頁面已經失效，請在電視上重新打開「用手機傳送 Cookie」，再掃一次 QR 碼。");
        return page(valid ? target.account().getName() : "", valid);
    }

    private Response page(String name, boolean valid) {
        String html = Asset.read("cookie.html").replace("{{name}}", name).replace("{{state}}", valid ? "ready" : "expired");
        Response response = NanoHTTPD.newFixedLengthResponse(Response.Status.OK, "text/html; charset=utf-8", html);
        response.addHeader("Cache-Control", "no-store");
        return response;
    }

    private Response save(Session target, Map<String, String> params) {
        String text = params.get("text");
        // 網路太慢時本文可能沒收完：字數不符就請手機重送，不存殘缺的 Cookie
        if (text == null || !String.valueOf(text.length()).equals(params.get("len"))) return Nano.error(Response.Status.BAD_REQUEST, "沒有收完整，請再按一次「傳送」。");
        String cookie = clean(text);
        if (TextUtils.isEmpty(cookie)) return Nano.error(Response.Status.BAD_REQUEST, "內容是空的，請先貼上 Cookie。");
        if (!target.account().saveCookie(cookie)) return Nano.error("電視儲存失敗，請再試一次。");
        App.post(() -> target.onSaved().accept(cookie.length()));
        return Nano.ok(String.valueOf(cookie.length()));
    }
}
