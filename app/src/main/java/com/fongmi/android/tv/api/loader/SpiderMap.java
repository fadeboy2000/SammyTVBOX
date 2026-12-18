package com.fongmi.android.tv.api.loader;

import com.github.catvod.crawler.Spider;

import java.util.Collection;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 站點（Spider）快取（b102，複審 P0「切倉時清理資源擋住主執行緒」）。
 *
 * <p>以前用 {@code ConcurrentHashMap.computeIfAbsent()} 建立 Spider：下載 JAR、init() 都在 Map 的桶鎖裡跑，
 * 換倉口時主執行緒呼叫 {@code clear()} 會卡在同一把鎖上，遙控器一時沒反應。</p>
 *
 * <p>現在：建立過程只鎖「每個站點自己的鎖物件」，不鎖 Map；換倉口時直接把整個 Map 換成新的（瞬間完成），
 * 舊 Map 交給背景逐一 destroy()。舊任務晚完成的站點會落在舊 Map 裡，背景清理時一併處理。</p>
 */
final class SpiderMap {

    interface Factory {
        Spider create();
    }

    private final ConcurrentHashMap<String, Object> locks = new ConcurrentHashMap<>();
    private volatile ConcurrentHashMap<String, Spider> map = new ConcurrentHashMap<>();

    Spider get(String key) {
        return key == null ? null : map.get(key);
    }

    Spider getOrCreate(String key, Factory factory) {
        ConcurrentHashMap<String, Spider> current = map;
        Spider spider = current.get(key);
        if (spider != null) return spider;
        Object lock = locks.computeIfAbsent(key, k -> new Object());
        synchronized (lock) {
            spider = current.get(key);
            if (spider != null) return spider;
            spider = factory.create();
            current.put(key, spider);
            return spider;
        }
    }

    /** 摘下目前的整組站點（不阻塞），回傳舊 Map 的檢視，讓呼叫端在背景 destroy()。 */
    Collection<Spider> detach() {
        ConcurrentHashMap<String, Spider> old = map;
        map = new ConcurrentHashMap<>();
        return old.values();
    }
}
