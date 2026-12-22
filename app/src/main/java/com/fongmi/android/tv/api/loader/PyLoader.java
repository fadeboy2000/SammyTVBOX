package com.fongmi.android.tv.api.loader;

import com.fongmi.android.tv.App;
import com.fongmi.chaquo.Loader;
import com.github.catvod.crawler.Spider;
import com.github.catvod.crawler.SpiderNull;

import java.util.List;
import java.util.Map;

public class PyLoader {

    private final SpiderMap spiders;
    /**
     * Python 執行環境要用到 Python 站點時才啟動（2026-12-19）。以前 App 一開就啟動，
     * 倉口沒有 Python 站點也白佔幾十 MB。
     */
    private volatile Loader loader;
    private volatile String recent;

    public PyLoader() {
        spiders = new SpiderMap();
    }

    private Loader loader() {
        Loader current = loader;
        if (current != null) return current;
        synchronized (this) {
            if (loader == null) loader = new Loader();
            return loader;
        }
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

    /** 摘下目前所有站點（不呼叫 destroy），回傳舊站點讓呼叫端在背景釋放。 */
    public java.util.Collection<Spider> detach() {
        java.util.Collection<Spider> old = spiders.detach();
        recent = null;
        return old;
    }

    int size() {
        return spiders.size();
    }

    boolean has(String key) {
        return spiders.has(key);
    }

    Spider remove(String key) {
        return spiders.remove(key);
    }

    Object token() {
        return spiders.token();
    }

    Spider remove(String key, Object token) {
        return spiders.remove(key, token);
    }

    Spider remove(String key, Object token, Spider expected) {
        return spiders.remove(key, token, expected);
    }

    Spider peek(String key, Object token) {
        return spiders.peek(key, token);
    }

    List<Spider> evict(long idleMs, int cap, long minIdleMs, java.util.function.Predicate<Spider> keep) {
        return spiders.evict(idleMs, cap, minIdleMs, keep);
    }

    public void setRecent(String recent) {
        this.recent = recent;
    }

    public Spider getSpider(String key, String api, String ext) {
        return spiders.getOrCreate(key, () -> {
            try {
                Spider spider = loader().spider(api);
                spider.siteKey = key;
                spider.init(App.get(), ext);
                return spider;
            } catch (Throwable e) {
                e.printStackTrace();
                return new SpiderNull();
            }
        });
    }

    public Object[] proxy(Map<String, String> params) throws Exception {
        if (recent == null) return null;
        Spider spider = spiders.get(recent);
        return spider != null ? spider.proxy(params) : null;
    }
}
