package com.fongmi.android.tv.api.loader;

import com.github.catvod.crawler.Spider;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 站點（Spider）快取，按「倉口世代」分組（b104，issue 13 第 2 項）。
 *
 * <p>b102 改成換倉時直接把整個 Map 換掉、舊 Map 交給背景 destroy()，但還有兩個漏洞：</p>
 * <ul>
 *   <li>每站的鎖表是新舊倉共用的：舊倉的 K 還在初始化（卡住）時，新倉的 K 會一直等同一把鎖。</li>
 *   <li>背景清理只走過「當下」舊 Map 裡有的站點；舊任務之後才建好的站點放進舊 Map 就沒人 destroy()。</li>
 * </ul>
 *
 * <p>現在每一代有自己的站點表、鎖表和「建立中」計數。換倉時整代退役：沒有建立中的工作就立刻交出全部站點；
 * 還有的話，等最後一個建立工作結束時才交出。每一代只交出一次，所以每個舊站點恰好 destroy() 一次，
 * 新倉的同名站點也不會等舊倉的鎖、不會拿到舊物件。</p>
 */
final class SpiderMap {

    interface Factory {
        Spider create();
    }

    private static final class Gen {
        final ConcurrentHashMap<String, Spider> map = new ConcurrentHashMap<>();
        final ConcurrentHashMap<String, Object> locks = new ConcurrentHashMap<>();
        private int users;
        private boolean retired;
        private boolean released;

        synchronized boolean enter() {
            if (retired) return false;
            users++;
            return true;
        }

        /** @return 退役且這是最後一位使用者時，回傳要釋放的站點（只會回傳一次）；否則 null */
        synchronized List<Spider> exit() {
            users--;
            return retired && users == 0 ? takeAll() : null;
        }

        /** @return 沒有建立中的工作時立刻回傳要釋放的站點；否則空集合（交給最後一位使用者） */
        synchronized List<Spider> retire() {
            retired = true;
            if (users > 0) return Collections.emptyList();
            List<Spider> all = takeAll();
            return all == null ? Collections.emptyList() : all;
        }

        private List<Spider> takeAll() {
            if (released) return null;
            released = true;
            List<Spider> all = new ArrayList<>(map.values());
            map.clear();
            locks.clear();
            return all;
        }
    }

    private volatile Gen gen = new Gen();

    Spider get(String key) {
        return key == null ? null : gen.map.get(key);
    }

    Spider getOrCreate(String key, Factory factory) {
        while (true) {
            Gen current = gen;
            Spider spider = current.map.get(key);
            if (spider != null) return spider;
            // 這一代剛好被退役：改用新的一代重來
            if (!current.enter()) continue;
            try {
                Object lock = current.locks.computeIfAbsent(key, k -> new Object());
                synchronized (lock) {
                    spider = current.map.get(key);
                    if (spider != null) return spider;
                    spider = factory.create();
                    // 只放回自己這一代：換倉後才建好的舊站點不會寫進新倉
                    current.map.put(key, spider);
                    return spider;
                }
            } finally {
                List<Spider> late = current.exit();
                if (late != null && !late.isEmpty()) release(late);
            }
        }
    }

    /**
     * 退役目前這一代（不阻塞）。回傳「現在就能釋放」的站點；還在建立中的站點，
     * 等最後一個建立工作結束時在背景釋放。
     */
    Collection<Spider> detach() {
        Gen old = gen;
        gen = new Gen();
        return old.retire();
    }

    /** 退役世代晚建好的站點：在背景逐一 destroy()，逐站隔離例外。 */
    private static void release(List<Spider> spiders) {
        com.fongmi.android.tv.utils.Task.execute(() -> {
            for (Spider spider : spiders) {
                try {
                    spider.destroy();
                } catch (Throwable e) {
                    e.printStackTrace();
                }
            }
        });
    }
}
