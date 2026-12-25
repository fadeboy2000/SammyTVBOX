package com.fongmi.android.tv.api.source;

import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.text.TextUtils;
import android.util.Base64;

import com.fongmi.android.tv.bean.Site;
import com.github.catvod.utils.Prefers;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/**
 * 雲盤帳號（設定 → 雲盤帳號）。
 *
 * <p>每個雲盤存一筆：帳號、密碼（用 Android Keystore 的 AES 金鑰加密，金鑰不離開這台電視）、「沒有帳號，略過」。
 * 存在 Prefers，App 更新會保留；清除 App 資料才會消失。</p>
 *
 * <p>用途：① 站點程式跳出「XX雲盤登錄」時自動填好（{@link com.fongmi.android.tv.utils.CloudLoginWatcher}）；
 * ② 設成略過的雲盤：登入框自動按取消，名字裡有這個雲盤的站點從「換站點」清單藏起來（只藏清單，搜尋不受影響）。</p>
 */
public class CloudAccount {

    public static final List<CloudAccount> ALL = Arrays.asList(
            new CloudAccount("tianyi", "天翼雲盤", "天翼", "189", "cloud189"),
            new CloudAccount("thunder", "迅雷雲盤", "迅雷", "xunlei", "thunder"),
            new CloudAccount("quark", "夸克網盤", "夸克", "quark"),
            new CloudAccount("uc", "UC網盤", "uc"),
            new CloudAccount("baidu", "百度網盤", "百度", "baidu"),
            new CloudAccount("ali", "阿里雲盤", "阿里", "aliyun", "alipan"),
            new CloudAccount("yidong", "移動雲盤", "移动", "移動", "139", "caiyun"),
            new CloudAccount("pan123", "123雲盤", "123"),
            new CloudAccount("bili", "B 站（嗶哩嗶哩）", "哔哩", "嗶哩", "bili", "b站")
    );

    private static final String KEY_PREFIX = "cloud_account_";
    private static final String ALIAS = "sammytv_cloud_account";

    private final String key;
    private final String name;
    private final String[] words;

    private CloudAccount(String key, String name, String... words) {
        this.key = key;
        this.name = name;
        this.words = words;
    }

    public String getKey() {
        return key;
    }

    public String getName() {
        return name;
    }

    private boolean isBili() {
        return key.equals("bili");
    }

    /** 只能用 Cookie 登入，沒有帳號密碼可填。 */
    public boolean isCookieOnly() {
        return isBili();
    }

    static CloudAccount bili() {
        for (CloudAccount a : ALL) if (a.isBili()) return a;
        throw new IllegalStateException();
    }

    /** 建立站點前呼叫：B 站站點帶上使用者存的 Cookie（{@link BiliCookie}），其他站點的設定原樣傳回。 */
    public static String applyCookie(String api, String ext) {
        try {
            return BiliCookie.isBili(api) ? BiliCookie.applyExt(ext) : ext;
        } catch (Throwable e) {
            return ext;
        }
    }

    /** 已存 Cookie 的檢查結果（目前只有 B 站）；沒有就是空字串。 */
    public String getCookieStatus() {
        return isBili() ? BiliCookie.getStatus() : "";
    }

    /** 重新確認 Cookie 還能不能登入。會連網，要在背景呼叫。 */
    public void checkCookie() {
        if (isBili()) BiliCookie.check();
    }

    /** 給站點程序的一份：那邊的設定檔是啟動時的副本，使用者之後才存的帳號要另外送過去（密碼照樣是加密的）。 */
    public static JsonObject export() {
        JsonObject out = new JsonObject();
        for (CloudAccount account : ALL) out.addProperty(KEY_PREFIX + account.key, Prefers.getString(KEY_PREFIX + account.key));
        return out;
    }

    /** 站點程序收到後寫進自己的副本，跳出登入視窗時才填得到最新的帳號。 */
    public static void restore(JsonObject data) {
        for (CloudAccount account : ALL) if (data.has(KEY_PREFIX + account.key)) Prefers.put(KEY_PREFIX + account.key, data.get(KEY_PREFIX + account.key).getAsString());
    }

    private JsonObject read() {
        try {
            String text = Prefers.getString(KEY_PREFIX + key);
            if (!TextUtils.isEmpty(text)) return JsonParser.parseString(text).getAsJsonObject();
        } catch (Throwable ignored) {
        }
        return new JsonObject();
    }

    public String getUser() {
        JsonObject o = read();
        return o.has("u") ? o.get("u").getAsString() : "";
    }

    public String getPassword() {
        JsonObject o = read();
        return o.has("p") ? decrypt(o.get("p").getAsString()) : "";
    }

    public boolean hasAccount() {
        return !TextUtils.isEmpty(getUser()) && !TextUtils.isEmpty(getPassword());
    }

    /** 123／夸克／UC 這類用 Cookie 登入的雲盤。 */
    public String getCookie() {
        JsonObject o = read();
        return o.has("c") ? decrypt(o.get("c").getAsString()) : "";
    }

    public boolean hasCookie() {
        return !TextUtils.isEmpty(getCookie());
    }

    public boolean isSkipped() {
        JsonObject o = read();
        return o.has("skip") && o.get("skip").getAsBoolean();
    }

    public void save(String user, String password) {
        JsonObject o = read();
        o.addProperty("u", user == null ? "" : user.trim());
        o.addProperty("p", encrypt(password == null ? "" : password));
        o.addProperty("skip", false);
        Prefers.put(KEY_PREFIX + key, o.toString());
    }

    /** 存好後讀回來比對，回傳是不是一字不差（夸克的 Cookie 有幾千字，不能默默少一截）。 */
    public boolean saveCookie(String cookie) {
        String text = cookie == null ? "" : cookie.trim();
        if (isBili()) text = BiliCookie.normalize(text);
        boolean saved = storeCookie(text);
        if (isBili()) BiliCookie.changed();
        return saved;
    }

    private boolean storeCookie(String text) {
        putCookie(encrypt(text));
        if (text.equals(getCookie())) return true;
        // 這台機器的 Keystore 加得了密卻解不開：改用跟加密失敗時一樣的編碼存法
        putCookie(encode(text));
        return text.equals(getCookie());
    }

    private void putCookie(String value) {
        JsonObject o = read();
        o.addProperty("c", value);
        o.addProperty("skip", false);
        Prefers.put(KEY_PREFIX + key, o.toString());
    }

    public void skip() {
        JsonObject o = new JsonObject();
        o.addProperty("skip", true);
        Prefers.put(KEY_PREFIX + key, o.toString());
        if (isBili()) BiliCookie.changed();
    }

    public void clear() {
        Prefers.remove(KEY_PREFIX + key);
        if (isBili()) BiliCookie.changed();
    }

    /** 登入框標題（例如「天翼云盘登录」）是不是這個雲盤的。 */
    public boolean matchesTitle(String title) {
        if (TextUtils.isEmpty(title)) return false;
        String t = title.toLowerCase(Locale.ROOT);
        String head = words[0].toLowerCase(Locale.ROOT);
        if (isBili()) for (String word : words) if (t.contains(word)) return true;
        return t.contains(head) || (key.equals("pan123") && t.contains("123"));
    }

    /** 站點名稱 / key 裡帶這個雲盤的字（例如「PG｜天翼」「夸克｜短劇」）。 */
    public boolean matchesSite(Site site) {
        if (site == null) return false;
        String n = (site.getName() + " " + site.getKey()).toLowerCase(Locale.ROOT);
        for (String w : words) {
            String word = w.toLowerCase(Locale.ROOT);
            if (word.length() <= 3 && word.matches("[a-z0-9]+")) {
                // 短英文／數字（uc、ty、123…）要整個詞才算，免得誤中
                if (n.matches("(?s).*(^|[^a-z0-9])" + java.util.regex.Pattern.quote(word) + "([^a-z0-9]|$).*")) return true;
            } else if (n.contains(word)) {
                return true;
            }
        }
        return false;
    }

    public static CloudAccount forTitle(String title) {
        for (CloudAccount a : ALL) if (a.matchesTitle(title)) return a;
        return null;
    }

    /** 這個站點是不是需要某個「設成略過」的雲盤。 */
    public static boolean isSkippedSite(Site site) {
        try {
            for (CloudAccount a : ALL) if (a.isSkipped() && a.matchesSite(site)) return true;
        } catch (Throwable ignored) {
        }
        return false;
    }

    // ---------------------------------------------------------------- 加密（Android Keystore AES/GCM）

    private static SecretKey secret() throws Exception {
        KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
        ks.load(null);
        if (ks.containsAlias(ALIAS)) return ((KeyStore.SecretKeyEntry) ks.getEntry(ALIAS, null)).getSecretKey();
        KeyGenerator gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        gen.init(new KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT).setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build());
        return gen.generateKey();
    }

    private static String encrypt(String plain) {
        if (TextUtils.isEmpty(plain)) return "";
        try {
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.ENCRYPT_MODE, secret());
            byte[] iv = c.getIV();
            byte[] data = c.doFinal(plain.getBytes(StandardCharsets.UTF_8));
            byte[] out = new byte[iv.length + data.length];
            System.arraycopy(iv, 0, out, 0, iv.length);
            System.arraycopy(data, 0, out, iv.length, data.length);
            return "k1:" + Base64.encodeToString(out, Base64.NO_WRAP);
        } catch (Throwable e) {
            // 少數機型 Keystore 壞掉：退回只做編碼（仍不明文寫在設定檔裡）
            return encode(plain);
        }
    }

    private static String encode(String plain) {
        return "b1:" + Base64.encodeToString(plain.getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP);
    }

    private static String decrypt(String value) {
        try {
            if (TextUtils.isEmpty(value)) return "";
            if (value.startsWith("b1:")) return new String(Base64.decode(value.substring(3), Base64.NO_WRAP), StandardCharsets.UTF_8);
            if (!value.startsWith("k1:")) return "";
            byte[] all = Base64.decode(value.substring(3), Base64.NO_WRAP);
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.DECRYPT_MODE, secret(), new GCMParameterSpec(128, all, 0, 12));
            return new String(c.doFinal(all, 12, all.length - 12), StandardCharsets.UTF_8);
        } catch (Throwable e) {
            return "";
        }
    }
}
