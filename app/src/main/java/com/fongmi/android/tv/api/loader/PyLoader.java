package com.fongmi.android.tv.api.loader;

import com.fongmi.android.tv.App;
import com.fongmi.chaquo.Loader;
import com.github.catvod.crawler.Spider;
import com.github.catvod.crawler.SpiderNull;

import java.util.Map;

public class PyLoader {

    private final SpiderMap spiders;
    private final Loader loader;
    private volatile String recent;

    public PyLoader() {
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
        recent = null;
        return old;
    }

    public void setRecent(String recent) {
        this.recent = recent;
    }

    public Spider getSpider(String key, String api, String ext) {
        return spiders.getOrCreate(key, () -> {
            try {
                Spider spider = loader.spider(api);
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
