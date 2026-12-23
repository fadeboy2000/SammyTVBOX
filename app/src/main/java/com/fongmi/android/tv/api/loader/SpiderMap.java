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
        /** 每個站點最後一次被拿去用的時間（elapsedRealtime），閒置回收用。 */
        final ConcurrentHashMap<String, Long> lastUse = new ConcurrentHashMap<>();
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
            lastUse.clear();
            return all;
        }
    }

    private volatile Gen gen = new Gen();

    Spider get(String key) {
        if (key == null) return null;
        Gen current = gen;
        Spider spider = current.map.get(key);
        if (spider != null) current.lastUse.put(key, now());
        return spider;
    }

    /** 目前這一代已經建好的站點數。 */
    int size() {
        return gen.map.size();
    }

    boolean has(String key) {
        return key != null && gen.map.containsKey(key);
    }

    private static long now() {
        return android.os.SystemClock.elapsedRealtime();
    }

    /**
     * 閒置回收（2026-12-19，Mina：操作一陣子就跳回首頁／搜尋頁 = 程式被系統關掉）。
     *
     * <p>以前站點建好後一直留到換倉：一次全站搜尋或背景檢查把上百個站點都建起來，
     * 每個 JS 站點是一套 QuickJS 引擎加一條執行緒、Python 站點也各佔一份，
     * 小米盒子這種 2GB 機器幾分鐘內就被系統以記憶體不足整個關掉。</p>
     *
     * <p>先拿掉閒置超過 idleMs 的站點；剩下的若還超過 cap，再從最久沒用的開始拿（至少閒置 minIdleMs）。
     * keep 為 true 的（首頁站點、正在用的）不動。只從 Map 摘下，不 destroy，由呼叫端延後釋放，
     * 讓剛好拿到舊物件的呼叫有時間做完。下次要用時會重新建立。</p>
     */
    List<Spider> evict(long idleMs, int cap, long minIdleMs, java.util.function.Predicate<Spider> keep) {
        Gen current = gen;
        long now = now();
        // 先把最後使用時間抄一份再排序（排序中數值被別的執行緒改掉會讓排序丟例外）
        List<Object[]> idle = new ArrayList<>();
        for (java.util.Map.Entry<String, Spider> e : current.map.entrySet()) {
            if (keep.test(e.getValue())) continue;
            idle.add(new Object[]{e.getKey(), e.getValue(), lastUse(current, e.getKey())});
        }
        idle.sort((a, b) -> Long.compare((Long) a[2], (Long) b[2]));
        List<Spider> removed = new ArrayList<>();
        int size = current.map.size();
        for (Object[] e : idle) {
            String key = (String) e[0];
            Spider spider = (Spider) e[1];
            long used = (Long) e[2];
            long age = now - used;
            boolean over = size > cap && age >= minIdleMs;
            if (age < idleMs && !over) continue;
            Object lock = current.locks.computeIfAbsent(key, k -> new Object());
            synchronized (lock) {
                // 等鎖期間被人拿去用了就不動
                if (lastUse(current, key) != used) continue;
                if (!current.map.remove(key, spider)) continue;
                current.lastUse.remove(key);
            }
            removed.add(spider);
            size--;
        }
        return removed;
    }

    private static long lastUse(Gen gen, String key) {
        Long time = gen.lastUse.get(key);
        return time == null ? 0 : time;
    }

    /** 目前這一代的憑證：背景檢測開始時記下，結束時只清自己那一代的站點（issue 13：舊檢測不能清掉新倉同鍵站點）。 */
    Object token() {
        return gen;
    }

    /** token 那一代裡這個鍵目前的站點（不建立、不更新使用時間）；那一代已退役或 token 無效時回傳 null。 */
    Spider peek(String key, Object token) {
        if (key == null || !(token instanceof Gen)) return null;
        return ((Gen) token).map.get(key);
    }

    /**
     * 只從 token 那一代摘下「預期的那個實例」（issue 13 b127 複審 P1）。
     *
     * <p>以前先檢查 gen == token 再呼叫 remove(key)：檢查通過後若暫停、換倉、新倉建了同鍵站點，
     * 恢復後摘掉的是新倉的物件。現在整段在 token 那一代的鎖內進行：退役（retire 也鎖同一個物件）
     * 之後一律不動（整代會自己釋放，避免重複 destroy）；同一代裡被換成別的實例也不動。</p>
     *
     * @param expected 要摘下的實例；null 表示不核對實例（只限定世代）
     */
    Spider remove(String key, Object token, Spider expected) {
        if (key == null || !(token instanceof Gen)) return null;
        Gen target = (Gen) token;
        synchronized (target) {
            if (target.retired || target.released) return null;
            Object lock = target.locks.computeIfAbsent(key, k -> new Object());
            synchronized (lock) {
                Spider current = target.map.get(key);
                if (current == null || (expected != null && current != expected)) return null;
                if (!target.map.remove(key, current)) return null;
                target.lastUse.remove(key);
                return current;
            }
        }
    }

    Spider remove(String key, Object token) {
        return remove(key, token, null);
    }

    /** 立刻從目前這一代摘下指定站點（不 destroy）。 */
    Spider remove(String key) {
        if (key == null) return null;
        Gen current = gen;
        Object lock = current.locks.computeIfAbsent(key, k -> new Object());
        synchronized (lock) {
            current.lastUse.remove(key);
            return current.map.remove(key);
        }
    }

    Spider getOrCreate(String key, Factory factory) {
        while (true) {
            Gen current = gen;
            Spider spider = current.map.get(key);
            if (spider != null) {
                current.lastUse.put(key, now());
                return spider;
            }
            // 這一代剛好被退役：改用新的一代重來
            if (!current.enter()) continue;
            try {
                Object lock = current.locks.computeIfAbsent(key, k -> new Object());
                synchronized (lock) {
                    spider = current.map.get(key);
                    if (spider == null) {
                        spider = factory.create();
                        // 只放回自己這一代：換倉後才建好的舊站點不會寫進新倉
                        current.map.put(key, spider);
                    }
                    current.lastUse.put(key, now());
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
                    if (JarLoader.isKept(spider)) continue;
                    spider.destroy();
                } catch (Throwable e) {
                    e.printStackTrace();
                }
            }
        });
    }
}
