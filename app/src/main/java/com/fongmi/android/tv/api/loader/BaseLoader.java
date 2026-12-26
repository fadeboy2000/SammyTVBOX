package com.fongmi.android.tv.api.loader;

import android.text.TextUtils;

import com.fongmi.android.tv.api.config.LiveConfig;
import com.fongmi.android.tv.api.config.VodConfig;
import com.fongmi.android.tv.api.remote.SpiderProcess;
import com.fongmi.android.tv.api.remote.SpiderRemote;
import com.fongmi.android.tv.bean.Live;
import com.fongmi.android.tv.bean.Site;
import com.fongmi.android.tv.utils.Task;
import com.github.catvod.crawler.Spider;
import com.github.catvod.crawler.SpiderNull;
import com.github.catvod.utils.Crypto;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;

import dalvik.system.DexClassLoader;

/**
 * 站點程式的載入器。只在站點程序（:site、:spider）裡真的載入；在主程式裡，換倉口、載入 jar、影片代理
 * 都轉給站點程序，主程式不執行任何站點程式（2026-12-25，見 {@link SpiderRemote}）。
 */
public class BaseLoader {

    private final JarLoader jarLoader;
    private final PyLoader pyLoader;
    private final JsLoader jsLoader;

    private BaseLoader() {
        jarLoader = new JarLoader();
        pyLoader = new PyLoader();
        jsLoader = new JsLoader();
    }

    public static BaseLoader get() {
        return Loader.INSTANCE;
    }

    private static boolean isJs(String api) {
        return api.contains(".js");
    }

    private static boolean isPy(String api) {
        return api.contains(".py");
    }

    private static boolean isCsp(String api) {
        return api.startsWith("csp_");
    }

    /**
     * 換倉時清掉舊站點。
     *
     * <p>以前整段丟到背景執行，和新倉的載入（也在背景）沒有先後保證：舊的清理晚跑時，
     * 會把新倉剛載入的 JAR / 站點一起清掉。現在在呼叫端當下就把舊集合摘下來（只是清 Map，很快），
     * 只有可能很慢的 Spider.destroy() 放到背景，並逐站隔離例外。</p>
     */
    public void clear() {
        if (!SpiderProcess.isSpider()) {
            SpiderRemote.clearSites();
            return;
        }
        // b102：detach() 只是把整組 Map 換成新的（不等任何鎖）；舊站點的檢視交給背景，
        //       背景跑的時候連「舊任務剛建立完」的站點也會一起 destroy()。
        List<java.util.Collection<Spider>> old = new ArrayList<>();
        old.add(jarLoader.detach());
        old.add(pyLoader.detach());
        old.add(jsLoader.detach());
        Task.execute(() -> {
            jarLoader.trimKept();
            for (java.util.Collection<Spider> group : old) {
                for (Spider spider : group) {
                    try {
                        // 載入器還留著（換回來會沿用）：站點物件直接丟掉，不收共用資料
                        if (JarLoader.isKept(spider)) continue;
                        spider.destroy();
                    } catch (Throwable e) {
                        e.printStackTrace();
                    }
                }
            }
        });
    }

    public Spider getSpider(String key, String api, String ext, String jar) {
        // 主程式絕不載入站點程式：漏改的呼叫寧可沒有內容，也不能讓整個 App 冒險
        if (!SpiderProcess.isSpider()) return new SpiderNull();
        Spider spider;
        if (isPy(api)) spider = pyLoader.getSpider(key, api, ext);
        else if (isJs(api)) spider = jsLoader.getSpider(key, api, ext, jar);
        else if (isCsp(api)) spider = jarLoader.getSpider(key, api, ext, jar);
        else return new SpiderNull();
        checkCap();
        return spider;
    }

    private volatile long lastCapTrim;

    /** 全站搜尋會一口氣建起上百個站點：超過上限就（每 10 秒最多一次）把已經閒置 30 秒的先放掉。 */
    private void checkCap() {
        boolean low = com.fongmi.android.tv.utils.MemoryWatch.isLowRamDevice();
        int cap = scriptCap(low);
        if (jsLoader.size() <= cap && pyLoader.size() <= cap) return;
        long now = android.os.SystemClock.elapsedRealtime();
        if (now - lastCapTrim < 10_000) return;
        lastCapTrim = now;
        trim(false);
    }

    /** 帳號換了：站點下次使用時重新建立，不必重開 App。 */
    public void renew() {
        SpiderRemote.renewSites();
    }

    public void setRecent(String key, String api, String jar) {
        if (QUIET.get() != null) return;
        markRecent(key);
        if (isJs(api)) jsLoader.setRecent(key);
        else if (isPy(api)) pyLoader.setRecent(key);
        else if (isCsp(api)) jarLoader.setRecent(Crypto.md5(jar));
    }

    /** 主程式收到的影片代理請求：帶站點名稱就指定站點，沒帶由站點程序找最近在用的。 */
    public SpiderRemote.Stream remoteProxy(Map<String, String> params) throws Exception {
        Site site = new Site();
        if (params.containsKey("siteKey")) {
            site = VodConfig.get().getSite(params.get("siteKey"));
            Live live = site.isEmpty() ? LiveConfig.get().getLive(params.get("siteKey")) : null;
            if (live != null && !live.isEmpty()) site = SpiderRemote.of(live);
            if (site.isEmpty()) return null;
        }
        return SpiderRemote.site().proxy(site, params);
    }

    public Object[] proxy(Map<String, String> params) throws Exception {
        if ("js".equals(params.get("do"))) return jsLoader.proxy(params);
        if ("py".equals(params.get("do"))) return pyLoader.proxy(params);
        return jarLoader.proxy(params);
    }

    public void parseJar(String jar, boolean recent) {
        if (TextUtils.isEmpty(jar)) return;
        if (!SpiderProcess.isSpider()) {
            SpiderRemote.preload(jar, recent);
            return;
        }
        String key = Crypto.md5(jar);
        jarLoader.parseJar(key, jar);
        if (recent) jarLoader.setRecent(key);
    }

    /** 站點程序裡先載入 jar；倉口的 jar 在還沒打開任何站點時當作「最近在用的」。 */
    public void preload(String jar, boolean depot) {
        String key = Crypto.md5(jar);
        jarLoader.parseJar(key, jar);
        if (depot) jarLoader.setRecentIfNone(key);
    }

    public DexClassLoader dex(String jar) {
        return jarLoader.dex(jar);
    }

    public JSONObject jsonExt(String key, LinkedHashMap<String, String> jxs, String url) throws Throwable {
        return jarLoader.jsonExt(key, jxs, url);
    }

    public JSONObject jsonExtMix(String flag, String key, String name, LinkedHashMap<String, HashMap<String, String>> jxs, String url) throws Throwable {
        return jarLoader.jsonExtMix(flag, key, name, jxs, url);
    }

    // ---- 站點閒置回收（2026-12-19） ------------------------------------------------------------

    /** 一般情況：JS / Python 站點閒置 10 分鐘就釋放。 */
    private static final long IDLE_SCRIPT = 10 * 60 * 1000L;
    /** 系統說記憶體不足時，閒置超過 1 分鐘的就釋放。 */
    private static final long IDLE_PRESSURE = 60 * 1000L;
    /** 建好的站點超過上限時，從最久沒用的開始放，至少閒置 30 秒（全站搜尋中已經搜完的站點）。 */
    private static final long IDLE_OVER_CAP = 30 * 1000L;
    /** 摘下後等 2 分鐘才真的 destroy()：剛好拿到舊物件的搜尋／播放有時間做完。 */
    private static final long RELEASE_GRACE = 2 * 60 * 1000L;
    private static final int RECENT_KEEP = 4;

    private final java.util.LinkedList<String> recentKeys = new java.util.LinkedList<>();
    private static final java.util.concurrent.ScheduledExecutorService releaser = java.util.concurrent.Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "spider-trim");
        t.setPriority(Thread.MIN_PRIORITY);
        return t;
    });

    /** JS、Python 站點各自最多留幾個（小記憶體機器 8 個，其他 20 個）。 */
    private static int scriptCap(boolean low) {
        return low ? 8 : 20;
    }

    private void markRecent(String key) {
        if (key == null) return;
        synchronized (recentKeys) {
            recentKeys.remove(key);
            recentKeys.addFirst(key);
            while (recentKeys.size() > RECENT_KEEP) recentKeys.removeLast();
        }
    }

    private java.util.Set<String> keepKeys() {
        java.util.Set<String> keep = new java.util.HashSet<>();
        synchronized (recentKeys) {
            keep.addAll(recentKeys);
        }
        try {
            keep.add(VodConfig.get().getHome().getKey());
        } catch (Throwable ignored) {
        }
        try {
            keep.add(LiveConfig.get().getHome().getName());
        } catch (Throwable ignored) {
        }
        return keep;
    }

    private static boolean isHomeKey(String key) {
        try {
            if (key.equals(VodConfig.get().getHome().getKey())) return true;
        } catch (Throwable ignored) {
        }
        try {
            return key.equals(LiveConfig.get().getHome().getName());
        } catch (Throwable e) {
            return false;
        }
    }

    /** 背景測站點的執行緒：Site.recent() 不改「目前在用的站點」（不然播放中的代理會找錯站點）。 */
    private static final ThreadLocal<Boolean> QUIET = new ThreadLocal<>();

    public static void setQuiet(boolean quiet) {
        if (quiet) QUIET.set(Boolean.TRUE);
        else QUIET.remove();
    }

    /** 目前已建好的站點數（JAR / JS / Python），診斷用。 */
    public int[] counts() {
        return new int[]{jarLoader.size(), jsLoader.size(), pyLoader.size()};
    }

    /** 這個站點的程式現在是不是已經建好（背景檢查用來判斷要不要測完就放掉）。 */
    public boolean isLoaded(Site site) {
        String api = site.getApi();
        if (TextUtils.isEmpty(api)) return false;
        if (isPy(api)) return pyLoader.has(site.getKey());
        if (isJs(api)) return jsLoader.has(site.getKey());
        if (isCsp(api)) return jarLoader.has(site.getKey(), site.getJar());
        return false;
    }

    /**
     * 背景檢查測完一個原本沒建的 JS / Python 站點：馬上摘下（首頁站點除外），2 分鐘後釋放。
     * 以前背景檢查把整個倉口上百個站點都建起來留著，這就是操作一陣子後被系統關掉的主因。
     */
    public void release(Site site) {
        release(site, null);
    }

    /** 背景檢測開始時記下目前的站點世代（JS、Python 各一），結束時交給 {@link #release(Site, Object[])}。 */
    public Object[] tokens() {
        return new Object[]{jsLoader.token(), pyLoader.token()};
    }

    /**
     * 同 {@link #release(Site)}，但只清 tokens 那一代的站點（issue 13）：檢測途中換了倉，
     * 新倉同鍵的站點不會被舊檢測摘掉；舊倉的站點已隨整代退役釋放。tokens 為 null 時照舊按鍵值清。
     */
    public void release(Site site, Object[] tokens) {
        release(site, tokens, null);
    }

    /** tokens 那一代裡這個站點目前的實例（不建立）。檢測結束時先記下，再交給 {@link #release(Site, Object[], Spider)} 核對。 */
    public Spider peek(Site site, Object[] tokens) {
        String api = site.getApi();
        if (tokens == null || TextUtils.isEmpty(api)) return null;
        if (isPy(api)) return pyLoader.peek(site.getKey(), tokens[1]);
        if (isJs(api)) return jsLoader.peek(site.getKey(), tokens[0]);
        return null;
    }

    /** 同上，但只摘下 expected 這個實例（同一代裡已被換成別的實例就不動）。expected 為 null 時不核對實例。 */
    public void release(Site site, Object[] tokens, Spider expected) {
        String api = site.getApi();
        if (TextUtils.isEmpty(api) || isHomeKey(site.getKey())) return;
        Spider spider = null;
        if (isPy(api)) spider = tokens == null ? pyLoader.remove(site.getKey()) : pyLoader.remove(site.getKey(), tokens[1], expected);
        else if (isJs(api)) spider = tokens == null ? jsLoader.remove(site.getKey()) : jsLoader.remove(site.getKey(), tokens[0], expected);
        // JAR 站點不個別釋放（見 trim）
        if (spider != null) destroyLater(java.util.Collections.singletonList(spider));
    }

    /**
     * 釋放閒置站點。pressure = true（系統說記憶體不足）時閒置 1 分鐘就放。
     * 另外不管有沒有吃緊，建好的站點超過上限就從最久沒用的開始放（小記憶體機器上限較低）。
     */
    public void trim(boolean pressure) {
        releaser.execute(() -> {
            try {
                java.util.Set<String> keep = keepKeys();
                java.util.function.Predicate<Spider> keeper = spider -> spider != null && spider.siteKey != null && keep.contains(spider.siteKey);
                boolean low = com.fongmi.android.tv.utils.MemoryWatch.isLowRamDevice();
                // JAR 站點不個別回收：同一個 jar 的站點常共用靜態資源，單獨 destroy() 一個可能弄壞同 jar 的其他站點；
                // 它們本身也很小（大的是共用的類別載入器）。吃記憶體的是 JS（每站一套 QuickJS + 一條執行緒）和 Python 站點。
                int cap = scriptCap(low);
                List<Spider> gone = new ArrayList<>();
                gone.addAll(jsLoader.evict(pressure ? IDLE_PRESSURE : IDLE_SCRIPT, cap, IDLE_OVER_CAP, keeper));
                gone.addAll(pyLoader.evict(pressure ? IDLE_PRESSURE : IDLE_SCRIPT, cap, IDLE_OVER_CAP, keeper));
                if (!gone.isEmpty()) {
                    android.util.Log.i("SpiderTrim", "release " + gone.size() + " idle spiders, pressure=" + pressure);
                    destroyLater(gone);
                }
            } catch (Throwable e) {
                e.printStackTrace();
            }
        });
    }

    /**
     * 清理（destroy）用的固定 2 條執行緒（issue 13 P1，b116 pthread_create 閃退）。
     * 以前每個站點各開一條清理執行緒：站點的 destroy 卡住時，背景檢測 120 站就留下 120 條執行緒。
     * 現在最多 2 條；卡住的話後面的排隊等，不會再多開。
     */
    private static final java.util.concurrent.ThreadPoolExecutor destroyer = new java.util.concurrent.ThreadPoolExecutor(2, 2, 30, java.util.concurrent.TimeUnit.SECONDS, new java.util.concurrent.LinkedBlockingQueue<>(), r -> {
        Thread t = new Thread(r, "spider-destroy");
        t.setPriority(Thread.MIN_PRIORITY);
        t.setDaemon(true);
        return t;
    });

    static {
        destroyer.allowCoreThreadTimeOut(true);
    }

    /** 已摘下、還沒 destroy 完的站點數（等待寬限、排隊、清理中都算）。 */
    private static final java.util.concurrent.atomic.AtomicInteger pending = new java.util.concurrent.atomic.AtomicInteger();

    /** 背景檢測用：待回收的站點超過這個數就先不派新的檢測（issue 13：待回收的也占資源）。 */
    public static final int PENDING_BUDGET = 8;

    public static int pendingRelease() {
        return pending.get();
    }

    private static void destroyLater(List<Spider> spiders) {
        pending.addAndGet(spiders.size());
        releaser.schedule(() -> {
            for (Spider spider : spiders) {
                try {
                    destroyer.execute(() -> {
                        try {
                            spider.destroy();
                        } catch (Throwable e) {
                            e.printStackTrace();
                        } finally {
                            pending.decrementAndGet();
                        }
                    });
                } catch (Throwable e) {
                    pending.decrementAndGet();
                }
            }
        }, RELEASE_GRACE, java.util.concurrent.TimeUnit.MILLISECONDS);
    }

    private static class Loader {
        static volatile BaseLoader INSTANCE = new BaseLoader();
    }
}
