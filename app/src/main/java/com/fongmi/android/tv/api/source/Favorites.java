package com.fongmi.android.tv.api.source;

import android.text.TextUtils;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.R;
import com.fongmi.android.tv.api.config.VodConfig;
import com.fongmi.android.tv.bean.Flag;
import com.fongmi.android.tv.bean.Site;
import com.fongmi.android.tv.utils.NetAwait;
import com.fongmi.android.tv.utils.Notify;
import com.fongmi.android.tv.utils.ResUtil;
import com.github.catvod.utils.Prefers;
import com.google.gson.annotations.SerializedName;
import com.google.gson.reflect.TypeToken;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.TimeUnit;

/**
 * 最愛站點與線路（Mina 2026-12-22）：播放時按一個按鈕，記住「當下的站點 + 當下的線路」。
 *
 * <ul>
 *   <li>搜尋、換站點清單、失敗換站點：最愛站點排前面；同一站點內最愛線路排前面。</li>
 *   <li>換了倉口也認得出同一個站點，見 {@link Item#matches}。</li>
 *   <li>自動移除很保守：最後一次成功之後，連續 {@link #DEAD_SPAN} 都失敗，而且失敗分布在至少
 *       {@link #DEAD_DAYS} 個不同日子。只要成功一次就重新計算；自己家斷網時的失敗不算
 *       （前後 {@link #NET_WINDOW} 內要有別的站點成功過）。</li>
 * </ul>
 */
public final class Favorites {

    private static final String KEY = "favorite_sites_v1";
    static final long DEAD_SPAN = TimeUnit.DAYS.toMillis(14);
    static final int DEAD_DAYS = 5;
    private static final long NET_WINDOW = TimeUnit.MINUTES.toMillis(2);

    private static List<Item> items;
    /** 等待「網路確實是通的」佐證的失敗。 */
    private static final List<Pending> pending = new ArrayList<>();
    private static long lastOk;

    private Favorites() {
    }

    /** 連續失敗紀錄；成功一次就歸零。 */
    static class Streak {
        @SerializedName("since")
        long since;
        @SerializedName("day")
        long day;
        @SerializedName("days")
        int days;

        void clear() {
            since = day = 0;
            days = 0;
        }

        boolean isEmpty() {
            return days == 0;
        }

        /** 記一次失敗；同一天只算一次。回傳紀錄有沒有變。 */
        boolean fail(long now) {
            long today = TimeUnit.MILLISECONDS.toDays(now);
            if (days > 0 && today == day) return false;
            if (days == 0) since = now;
            day = today;
            days++;
            return true;
        }

        boolean isDead(long now) {
            return days >= DEAD_DAYS && now - since >= DEAD_SPAN;
        }
    }

    static class Line {
        @SerializedName("name")
        String name;
        @SerializedName("streak")
        Streak streak = new Streak();
    }

    static class Item {
        @SerializedName("depot")
        String depot;
        @SerializedName("key")
        String key;
        @SerializedName("name")
        String name;
        @SerializedName("api")
        String api;
        @SerializedName("ext")
        String ext;
        @SerializedName("lines")
        List<Line> lines = new ArrayList<>();
        @SerializedName("streak")
        Streak streak = new Streak();

        /** 同倉口看 key；換了倉口則 api 相同，且 key 或 ext 其中一個也相同。 */
        boolean matches(String url, Site site) {
            boolean sameKey = Objects.equals(key, site.getKey());
            if (sameKey && Objects.equals(depot, url)) return true;
            return !TextUtils.isEmpty(api) && api.equals(site.getApi()) && (sameKey || Objects.equals(ext, site.getExt()));
        }

        Line line(String flag) {
            for (Line line : lines) if (Objects.equals(line.name, flag)) return line;
            return null;
        }
    }

    private record Pending(Item item, Line line, long time) {
        Streak streak() {
            return line == null ? item.streak : line.streak;
        }
    }

    private static List<Item> items() {
        if (items != null) return items;
        List<Item> list = null;
        try {
            list = App.gson().fromJson(Prefers.getString(KEY, "[]"), new TypeToken<List<Item>>() {}.getType());
        } catch (Throwable e) {
            e.printStackTrace();
        }
        items = list == null ? new ArrayList<>() : new ArrayList<>(list);
        items.removeIf(item -> item == null || item.lines == null || item.streak == null);
        for (Item item : items) item.lines.removeIf(line -> line == null || line.streak == null);
        return items;
    }

    private static void save() {
        Prefers.put(KEY, App.gson().toJson(items()));
    }

    private static Item find(Site site) {
        if (site == null || site.isEmpty() || items().isEmpty()) return null;
        String url = VodConfig.getUrl();
        for (Item item : items()) if (item.matches(url, site)) return item;
        return null;
    }

    public static synchronized boolean isFavorite(Site site) {
        return find(site) != null;
    }

    public static boolean isFavorite(String siteKey) {
        return !TextUtils.isEmpty(siteKey) && isFavorite(VodConfig.get().getSite(siteKey));
    }

    public static synchronized boolean isFavorite(Site site, Flag flag) {
        Item item = find(site);
        return item != null && flag != null && item.line(flag.getFlag()) != null;
    }

    /** 播放時的按鈕：把當下的站點＋線路加入最愛，已經是最愛就移除。回傳按完之後是不是最愛。 */
    public static synchronized boolean toggle(Site site, Flag flag) {
        Item item = find(site);
        Line line = item == null ? null : item.line(flag.getFlag());
        if (line != null) {
            item.lines.remove(line);
            if (item.lines.isEmpty()) items().remove(item);
            save();
            return false;
        }
        if (item == null) {
            item = new Item();
            item.depot = VodConfig.getUrl();
            item.key = site.getKey();
            item.name = site.getName();
            item.api = site.getApi();
            item.ext = site.getExt();
            items().add(item);
        }
        line = new Line();
        line.name = flag.getFlag();
        item.lines.add(line);
        save();
        return true;
    }

    /** 最愛站點排前面，其餘維持原順序。 */
    public static List<Site> sortSites(List<Site> sites) {
        List<Site> first = new ArrayList<>();
        List<Site> rest = new ArrayList<>();
        for (Site site : sites) (isFavorite(site) ? first : rest).add(site);
        first.addAll(rest);
        return first;
    }

    /** 最愛線路排前面，其餘維持站點原本的順序。 */
    public static List<Flag> sortFlags(Site site, List<Flag> flags) {
        List<Flag> first = new ArrayList<>();
        List<Flag> rest = new ArrayList<>();
        for (Flag flag : flags) (isFavorite(site, flag) ? first : rest).add(flag);
        first.addAll(rest);
        return first;
    }

    /* ---------- 自動移除：成功／失敗紀錄 ---------- */

    /** 站點連得上、有內容。每個站點都要報（不只最愛）：這也是「網路是通的」的佐證。 */
    public static void siteOk(Site site) {
        ok(site, null);
    }

    /** 線路真的播出畫面。 */
    public static void lineOk(Site site, Flag flag) {
        ok(site, flag);
    }

    private static synchronized void ok(Site site, Flag flag) {
        long now = System.currentTimeMillis();
        Item item = find(site);
        if (item != null) {
            Line line = flag == null ? null : item.line(flag.getFlag());
            pending.removeIf(p -> p.item == item && (p.line == null || p.line == line));
            boolean changed = !item.streak.isEmpty() || line != null && !line.streak.isEmpty();
            item.streak.clear();
            if (line != null) line.streak.clear();
            if (changed) save();
        }
        lastOk = now;
        List<Pending> ready = new ArrayList<>(pending);
        pending.clear();
        for (Pending p : ready) if (now - p.time <= NET_WINDOW) commit(p, now);
    }

    public static void siteFail(Site site) {
        fail(site, null);
    }

    public static void lineFail(Site site, Flag flag) {
        if (flag != null) fail(site, flag);
    }

    private static synchronized void fail(Site site, Flag flag) {
        Item item = find(site);
        if (item == null || !NetAwait.isOnline()) return;
        Line line = flag == null ? null : item.line(flag.getFlag());
        if (flag != null && line == null) return;
        long now = System.currentTimeMillis();
        Pending p = new Pending(item, line, now);
        if (now - lastOk <= NET_WINDOW) commit(p, now);
        else pending.add(p);
    }

    /** 倉口設定成功載入：從這個倉口加入的最愛站點，如果設定裡已經沒有了，算一次失敗。 */
    public static synchronized void onConfigLoaded(String url, List<Site> sites) {
        if (TextUtils.isEmpty(url) || sites.isEmpty()) return;
        long now = System.currentTimeMillis();
        for (Item item : new ArrayList<>(items())) {
            if (!url.equals(item.depot) || sites.stream().anyMatch(site -> item.matches(url, site))) continue;
            commit(new Pending(item, null, now), now);
        }
    }

    private static void commit(Pending p, long now) {
        if (!items().contains(p.item) || p.line != null && !p.item.lines.contains(p.line)) return;
        if (!p.streak().fail(now)) return;
        if (p.streak().isDead(now)) remove(p);
        save();
    }

    private static void remove(Pending p) {
        if (p.line != null) p.item.lines.remove(p.line);
        if (p.line == null || p.item.lines.isEmpty()) items().remove(p.item);
        String name = p.line == null ? p.item.name : p.item.name + "・" + p.line.name;
        App.post(() -> Notify.show(ResUtil.getString(R.string.favorite_expired, name)));
    }
}
