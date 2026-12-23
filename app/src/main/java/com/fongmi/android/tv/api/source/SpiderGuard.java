package com.fongmi.android.tv.api.source;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.bean.Site;
import com.github.catvod.utils.Prefers;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 站點「讓程式整個關掉」的防護（Mina 2026-12-14：總倉口搜尋時常跳回首頁、出現「未配置資料來源」）。
 *
 * <p>有些爬蟲站點在搜尋時會呼叫 System.exit 或在原生層崩潰，整個程式被關掉，畫面就跳回首頁、
 * 配置也跟著沒了。Java 層攔不到，所以改成「事後抓兇手」：搜尋 / 背景檢查每個站點開始前把它記進
 * filesDir/spider_inflight.json（同步寫入），結束再拿掉。下次程式啟動時檔案裡還有站點 ⇒
 * 上次是它們進行中時程式死掉的，各記一次；同一個站點記到 2 次（或當時只有它一個在跑）就
 * 在搜尋裡略過 7 天。</p>
 */
public final class SpiderGuard {

    private static final String FILE = "spider_inflight.json";
    private static final String KEY = "spider_guard_strikes";
    private static final long FRESH = 3 * 60 * 1000L;
    private static final long BLOCK = 7 * 24 * 3600 * 1000L;
    /** 進行中的站點 → 同時有幾個呼叫在跑（同一站可能同時在搜尋與背景檢查）。 */
    private static final Map<String, int[]> INFLIGHT = new LinkedHashMap<>();
    private static JsonObject strikes;

    private SpiderGuard() {
    }

    private static File file() {
        return new File(App.get().getFilesDir(), FILE);
    }

    /**
     * 站點身分：key + api/jar 的短雜湊。不同倉口常有同 key 的不同站點（例如都叫 csp_xxx），
     * 只用 key 會讓一個站出事、另一個也被略過；同一個站點出現在不同倉口則算同一個。
     */
    static String id(Site site) {
        if (site == null || site.getKey() == null || site.getKey().isEmpty()) return "";
        // ext 不算進去：爬蟲初始化時可能把 ext 網址換成下載到的內容，前後對不上
        String body = site.getApi() + "\u0001" + site.getJar();
        return site.getKey() + "#" + Integer.toHexString(body.hashCode());
    }

    /** 給站點程序（:spider）用的站點身分，和這裡記點用的一樣。 */
    public static String idOf(Site site) {
        return id(site);
    }

    /**
     * 站點程序被弄掛（2026-12-22 起搜尋在 :spider 程序裡跑）：當時在跑的站點各記一次；
     * 只有一個在跑就直接記兩次（暫停 7 天）。主程式沒事，所以不必等下次啟動。
     */
    public static void strikeSuspects(java.util.Set<String> ids) {
        if (ids == null || ids.isEmpty()) return;
        strike(new java.util.LinkedHashSet<>(ids));
    }

    /** 程式啟動時呼叫一次：把上次死掉時還在跑的站點記下來。 */
    public static void onProcessStart() {
        try {
            File file = file();
            if (!file.exists()) return;
            boolean fresh = System.currentTimeMillis() - file.lastModified() < FRESH;
            String text = new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
            file.delete();
            if (!fresh || text.isEmpty()) return;
            // 程式是因為記憶體不足被系統關掉的：當時在跑的站點是被連累，不記點（以前會把無辜的站點停用 7 天）
            if (com.fongmi.android.tv.utils.MemoryWatch.lastDeathWasMemory()) return;
            JsonObject object = JsonParser.parseString(text).getAsJsonObject();
            java.util.Set<String> keys = new java.util.LinkedHashSet<>(object.keySet());
            // 首頁／jar 的紀錄：系統明確說是別的原因（強制停止、訊號 9、沒有回應）就不算
            if (!com.fongmi.android.tv.utils.MemoryWatch.lastExitMaybeSpider()) keys.removeIf(key -> key.startsWith(HOME) || key.startsWith(JAR));
            if (keys.isEmpty()) return;
            strike(keys);
        } catch (Throwable e) {
            e.printStackTrace();
        }
    }

    /**
     * 站點在自己的背景執行緒丟出錯誤（被 {@link SpiderCrashGuard} 攔下、App 沒關掉）。
     *
     * <p>b102（複審）：錯誤本身不帶「是哪個站」，以前把當時所有進行中的站點各記一次，
     * 同時搜尋兩站時，一站重複出錯會把另一個正常的站也停用。現在只有「當時只有一個站在跑」
     * 才記到它頭上（記 1 次，因為 App 沒關掉）；多站同時在跑就只留診斷紀錄、不記點。</p>
     */
    public static void onSpiderError() {
        java.util.Set<String> keys;
        synchronized (INFLIGHT) {
            keys = new java.util.LinkedHashSet<>(INFLIGHT.keySet());
        }
        if (keys.size() == 1) strike(keys, 1);
    }

    private static void strike(java.util.Set<String> keys) {
        strike(keys, keys.size() == 1 ? 2 : 1);
    }

    private static synchronized void strike(java.util.Set<String> keys, int add) {
        com.fongmi.android.tv.utils.problem.ProblemLog.report(com.fongmi.android.tv.utils.problem.ErrorCode.SPIDER_STRIKE, null, "site", keys.toString(), "add", String.valueOf(add));
        JsonObject all = load();
        long now = System.currentTimeMillis();
        for (String key : keys) {
            JsonObject item = all.has(key) ? all.getAsJsonObject(key) : new JsonObject();
            boolean old = !item.has("t") || now - item.get("t").getAsLong() > BLOCK;
            int n = (old ? 0 : item.has("n") ? item.get("n").getAsInt() : 0) + add;
            item.addProperty("n", n);
            item.addProperty("t", now);
            all.add(key, item);
        }
        save(all);
    }

    private static synchronized JsonObject load() {
        if (strikes != null) return strikes;
        try {
            strikes = JsonParser.parseString(Prefers.getString(KEY, "{}")).getAsJsonObject();
        } catch (Throwable e) {
            strikes = new JsonObject();
        }
        return strikes;
    }

    private static synchronized void save(JsonObject all) {
        strikes = all;
        Prefers.put(KEY, all.toString());
    }

    // ---- 主程式裡跑的首頁／分類／詳情與 jar 啟動（2026-12-24 壓力測試） ------------------------------
    // 「目前站點」的首頁在主程式裡跑，站點在原生層崩潰就整個程式關掉；重新打開又載入同一個站點，等於一直閃退。
    // 現在一樣先登記：上次是它讓程式關掉的，之後它的首頁／分類／詳情改到站點程序（:spider）裡跑，
    // 再崩潰也只是這一頁載入失敗；倉口的 jar 也一樣，啟動時就讓程式關掉的不再一開程式就載入。

    private static final String HOME = "home:";
    private static final String JAR = "jar:";

    public static String homeId(Site site) {
        String id = id(site);
        return id.isEmpty() ? "" : HOME + id;
    }

    /** @param key {@code JarLoader} 用的鍵（jar 網址的 md5） */
    public static String jarId(String key) {
        return JAR + key;
    }

    /** 這個站點（或它的 jar）曾在主程式裡讓程式關掉：改到站點程序裡跑。 */
    public static boolean isIsolated(Site site) {
        if (site == null || com.fongmi.android.tv.api.remote.SpiderProcess.isSpider()) return false;
        return isBlockedId(homeId(site)) || isBlockedId(jarId(com.github.catvod.utils.Crypto.md5(site.getJar())));
    }

    public static boolean isJarBlocked(String jar) {
        return isBlockedId(jarId(com.github.catvod.utils.Crypto.md5(jar)));
    }

    /** 結束登記，但多留 15 秒：有些站點是回傳之後才在自己的執行緒裡讓程式關掉（壓力測試看到 5～7 秒後）。 */
    public static void endLater(String key) {
        App.post(() -> com.fongmi.android.tv.utils.Task.execute(() -> end(key)), 15_000);
    }

    /** 這個站點最近讓程式關掉過兩次（或單獨一次），搜尋時先略過。 */
    public static boolean isBlocked(Site site) {
        return isBlockedId(id(site));
    }

    private static synchronized boolean isBlockedId(String key) {
        if (key.isEmpty()) return false;
        JsonObject all = load();
        if (!all.has(key)) return false;
        JsonObject item = all.getAsJsonObject(key);
        if (!item.has("t") || System.currentTimeMillis() - item.get("t").getAsLong() > BLOCK) return false;
        return item.has("n") && item.get("n").getAsInt() >= 2;
    }

    public static void begin(Site site) {
        begin(id(site));
    }

    public static void end(Site site) {
        end(id(site));
    }

    public static void begin(String key) {
        if (key.isEmpty()) return;
        synchronized (INFLIGHT) {
            int[] count = INFLIGHT.get(key);
            if (count != null) {
                count[0]++;
                return;
            }
            INFLIGHT.put(key, new int[]{1});
            write();
        }
    }

    public static void end(String key) {
        if (key.isEmpty()) return;
        synchronized (INFLIGHT) {
            int[] count = INFLIGHT.get(key);
            if (count == null) return;
            // 同一站還有別的呼叫在跑：保留紀錄，否則它之後讓程式關掉就查不到是誰
            if (--count[0] > 0) return;
            INFLIGHT.remove(key);
            write();
        }
    }

    private static void write() {
        try {
            JsonObject object = new JsonObject();
            long now = System.currentTimeMillis();
            for (String key : INFLIGHT.keySet()) object.addProperty(key, now);
            File file = file();
            if (INFLIGHT.isEmpty()) {
                file.delete();
                return;
            }
            try (FileOutputStream out = new FileOutputStream(file)) {
                out.write(object.toString().getBytes(StandardCharsets.UTF_8));
                out.getFD().sync();
            }
        } catch (Throwable ignored) {
        }
    }
}
