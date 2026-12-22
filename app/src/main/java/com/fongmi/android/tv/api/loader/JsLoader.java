package com.fongmi.android.tv.api.loader;

import com.fongmi.android.tv.App;
import com.fongmi.quickjs.crawler.Loader;
import com.fongmi.quickjs.utils.Module;
import com.github.catvod.crawler.Spider;
import com.github.catvod.crawler.SpiderNull;

import java.util.List;
import java.util.Map;

public class JsLoader {

    private final SpiderMap spiders;
    private final Loader loader;
    private volatile String recent;

    public JsLoader() {
        spiders = new SpiderMap();
        loader = new Loader();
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
        Module.get().clear();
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

    public Spider getSpider(String key, String api, String ext, String jar) {
        return spiders.getOrCreate(key, () -> {
            try {
                Spider spider = loader.spider(api, BaseLoader.get().dex(jar));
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
