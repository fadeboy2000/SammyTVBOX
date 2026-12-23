package com.fongmi.android.tv.api.loader;

import android.content.Context;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.utils.Download;
import com.fongmi.android.tv.utils.UrlUtil;
import com.github.catvod.crawler.Spider;
import com.github.catvod.crawler.SpiderNull;
import com.github.catvod.net.OkHttp;
import com.github.catvod.utils.Crypto;
import com.github.catvod.utils.Path;

import org.json.JSONObject;

import java.io.File;
import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

import dalvik.system.DexClassLoader;

public class JarLoader {

    private final ConcurrentHashMap<String, DexClassLoader> loaders;
    private final ConcurrentHashMap<String, Method> methods;
    private final SpiderMap spiders;
    private final ConcurrentHashMap<String, Object> locks;
    private volatile String recent;

    public JarLoader() {
        loaders = new ConcurrentHashMap<>();
        methods = new ConcurrentHashMap<>();
        spiders = new SpiderMap();
        locks = new ConcurrentHashMap<>();
    }

    public void clear() {
        for (Spider spider : detach()) {
            try {
                spider.destroy();
            } catch (Throwable e) {
                e.printStackTrace();
            }
        }
    }

    /** 摘下目前所有站點與載入器（不呼叫 destroy），回傳舊站點讓呼叫端在背景釋放。 */
    public java.util.Collection<Spider> detach() {
        java.util.Collection<Spider> old = spiders.detach();
        loaders.clear();
        methods.clear();
        locks.clear();
        recent = null;
        return old;
    }

    int size() {
        return spiders.size();
    }

    boolean has(String key, String jar) {
        return spiders.has(Crypto.md5(jar) + key);
    }

    /** 摘下一個站點，下次使用時重新建立。同 jar 的站點共用靜態資源，所以不 destroy()。 */
    void forget(String key, String jar) {
        spiders.remove(Crypto.md5(jar) + key);
    }

    public void setRecent(String recent) {
        this.recent = recent;
    }

    private void load(String key, File file) {
        if (Thread.interrupted()) return;
        if (!Path.exists(file) || !file.setReadOnly()) return;
        DexClassLoader loader = keep(key, file);
        invokeProxy(key, loader);
        loaders.put(key, loader);
    }

    // ---- 換倉後保留載入器（2026-12-24 壓力測試） ---------------------------------------------------
    // 以前每次換倉都把舊的載入器整個丟掉、換回來再重建一份。jar 帶有自己的原生程式（.so）時會出事：
    //   • 舊載入器被垃圾回收 → 連帶卸載原生程式時整個程式崩潰（模擬器上連續換倉口 11 次有 6 次，電視盒上沒有證實）；
    //   • 換回同一個倉口時舊的還沒回收 → 新的一份載不進同一個 .so → 那個倉口的站點全部失效。
    // 現在同一個 jar（內容相同）換回來直接沿用原本那份；帶原生程式的一直留到程式結束。

    private static final class Kept {
        final DexClassLoader loader;
        final java.util.concurrent.locks.ReentrantLock lock = new java.util.concurrent.locks.ReentrantLock();
        volatile boolean started;

        Kept(DexClassLoader loader) {
            this.loader = loader;
        }
    }

    /** 沒有原生程式時，除了使用中的，另外最多留幾份剛換掉的。 */
    private static final int KEEP_PLAIN = 3;
    /** jar 鍵 + 內容 md5 → 載入器，最近用過的在最後面。 */
    private static final LinkedHashMap<String, Kept> KEPT = new LinkedHashMap<>(16, 0.75f, true);

    private DexClassLoader keep(String key, File file) {
        String id = key + Crypto.md5(file);
        Kept kept;
        synchronized (KEPT) {
            kept = KEPT.get(id);
            if (kept == null) {
                String cachePath = Path.jar().getAbsolutePath();
                KEPT.put(id, kept = new Kept(new DexClassLoader(file.getAbsolutePath(), cachePath, cachePath, App.get().getClassLoader())));
            }
        }
        boolean locked = false;
        try {
            // 另一條執行緒正在啟動同一個 jar：等它做完（最多 20 秒，站點自己卡住時不能連累新倉口）
            locked = kept.lock.tryLock(20, java.util.concurrent.TimeUnit.SECONDS);
            // 上次啟動到一半被換倉中斷的，這次補做
            if (!kept.started && locked) kept.started = invokeInit(key, kept.loader) && !Thread.currentThread().isInterrupted();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            if (locked) kept.lock.unlock();
        }
        return kept.loader;
    }

    /** 換倉後在背景呼叫：沒有任何 jar 載入過原生程式時，才把太久沒用的載入器放掉。 */
    void trimKept() {
        boolean nativeLoaded = hasForeignNative();
        synchronized (KEPT) {
            if (nativeLoaded) return;
            java.util.Collection<DexClassLoader> using = loaders.values();
            int spare = 0;
            for (Kept kept : KEPT.values()) if (!using.contains(kept.loader)) spare++;
            java.util.Iterator<Kept> it = KEPT.values().iterator();
            while (spare > KEEP_PLAIN && it.hasNext()) {
                Kept kept = it.next();
                if (using.contains(kept.loader) || kept.lock.isLocked()) continue;
                it.remove();
                spare--;
            }
        }
    }

    /** 這個站點的載入器還留著（之後可能沿用）：不能 destroy()，會弄壞同一個 jar 的共用資料。 */
    static boolean isKept(Spider spider) {
        ClassLoader loader = spider == null ? null : spider.getClass().getClassLoader();
        synchronized (KEPT) {
            for (Kept kept : KEPT.values()) if (kept.loader == loader) return true;
        }
        return false;
    }

    /** 程式裡有沒有「不是系統、也不是 App 自己」的原生程式庫（站點的 jar 自己解出來載入的）。讀不到就當作有。 */
    private static boolean hasForeignNative() {
        String own = App.get().getApplicationInfo().nativeLibraryDir;
        try (java.io.BufferedReader reader = new java.io.BufferedReader(new java.io.FileReader("/proc/self/maps"))) {
            String line;
            while ((line = reader.readLine()) != null) {
                int slash = line.indexOf('/');
                if (slash < 0) continue;
                String path = line.substring(slash);
                if (!path.contains(".so") || !path.startsWith("/data/") && !path.startsWith("/storage/") && !path.startsWith("/mnt/")) continue;
                if (path.startsWith("/data/app/") || path.startsWith("/data/dalvik-cache/") || own != null && path.startsWith(own) || path.contains("chaquopy")) continue;
                return true;
            }
            return false;
        } catch (Throwable e) {
            return true;
        }
    }

    /** @return 啟動完成（jar 沒有啟動程式也算）；丟出錯誤回傳 false，下次換回來再試一次 */
    private boolean invokeInit(String key, DexClassLoader loader) {
        // 先登記：jar 一啟動就讓程式關掉的話，下次開程式就不再自動載入它（SpiderGuard）
        boolean guard = !com.fongmi.android.tv.api.remote.SpiderProcess.isSpider();
        String id = com.fongmi.android.tv.api.source.SpiderGuard.jarId(key);
        if (guard) com.fongmi.android.tv.api.source.SpiderGuard.begin(id);
        try {
            Class<?> clz = loader.loadClass("com.github.catvod.spider.Init");
            Method method = clz.getMethod("init", Context.class);
            method.invoke(clz, App.get());
            return true;
        } catch (ClassNotFoundException | NoSuchMethodException e) {
            return true;
        } catch (Throwable e) {
            e.printStackTrace();
            return false;
        } finally {
            if (guard) com.fongmi.android.tv.api.source.SpiderGuard.endLater(id);
        }
    }

    private void invokeProxy(String key, DexClassLoader loader) {
        try {
            Class<?> clz = loader.loadClass("com.github.catvod.spider.Proxy");
            Method method = clz.getMethod("proxy", Map.class);
            methods.put(key, method);
        } catch (Throwable e) {
            e.printStackTrace();
        }
    }

    public void parseJar(String key, String jar) {
        if (loaders.containsKey(key)) return;
        if (jar.startsWith("assets")) jar = UrlUtil.convert(jar);
        Object lock = locks.computeIfAbsent(key, k -> new Object());
        synchronized (lock) {
            if (loaders.containsKey(key)) return;
            String[] texts = jar.split(";md5;");
            String md5 = texts.length > 1 ? texts[1].trim() : "";
            if (md5.startsWith("http")) md5 = OkHttp.string(md5).trim();
            jar = texts[0];
            if (!md5.isEmpty() && Crypto.equals(Path.jar(jar), md5)) {
                load(key, Path.jar(jar));
            } else if (jar.startsWith("http")) {
                load(key, Download.create(jar, Path.jar(jar)).get());
            } else if (jar.startsWith("file")) {
                load(key, Path.local(jar));
            }
        }
    }

    public DexClassLoader dex(String jar) {
        try {
            String jaKey = Crypto.md5(jar);
            parseJar(jaKey, jar);
            return loaders.get(jaKey);
        } catch (Throwable e) {
            e.printStackTrace();
            return null;
        }
    }

    public Spider getSpider(String key, String api, String ext, String jar) {
        String jaKey = Crypto.md5(jar);
        String spKey = jaKey + key;
        return spiders.getOrCreate(spKey, () -> {
            try {
                parseJar(jaKey, jar);
                DexClassLoader loader = loaders.get(jaKey);
                if (loader == null) return new SpiderNull();
                Spider spider = (Spider) loader.loadClass("com.github.catvod.spider." + api.split("csp_")[1]).newInstance();
                spider.siteKey = key;
                spider.init(App.get(), ext);
                return spider;
            } catch (Throwable e) {
                e.printStackTrace();
                return new SpiderNull();
            }
        });
    }

    private DexClassLoader requireRecentLoader() {
        DexClassLoader loader = loaders.get(recent);
        if (loader == null) throw new IllegalStateException("No jar loaded for recent key: " + recent);
        return loader;
    }

    public JSONObject jsonExt(String key, LinkedHashMap<String, String> jxs, String url) throws Throwable {
        Class<?> clz = requireRecentLoader().loadClass("com.github.catvod.parser.Json" + key);
        Method method = clz.getMethod("parse", LinkedHashMap.class, String.class);
        return (JSONObject) method.invoke(null, jxs, url);
    }

    public JSONObject jsonExtMix(String flag, String key, String name, LinkedHashMap<String, HashMap<String, String>> jxs, String url) throws Throwable {
        Class<?> clz = requireRecentLoader().loadClass("com.github.catvod.parser.Mix" + key);
        Method method = clz.getMethod("parse", LinkedHashMap.class, String.class, String.class, String.class);
        return (JSONObject) method.invoke(null, jxs, name, flag, url);
    }

    public Object[] proxy(Map<String, String> params) throws Exception {
        Method method = recent != null ? methods.get(recent) : null;
        Object[] result = proxyInvoke(method, params);
        if (result != null) return result;
        return tryOthers(params);
    }

    private Object[] tryOthers(Map<String, String> p) {
        return methods.entrySet().stream().filter(e -> !e.getKey().equals(recent)).map(e -> proxyInvoke(e.getValue(), p)).filter(Objects::nonNull).findFirst().orElse(null);
    }

    private Object[] proxyInvoke(Method method, Map<String, String> params) {
        try {
            return method == null ? null : (Object[]) method.invoke(null, params);
        } catch (Throwable e) {
            e.printStackTrace();
            return null;
        }
    }
}
