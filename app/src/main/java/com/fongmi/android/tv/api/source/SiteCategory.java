package com.fongmi.android.tv.api.source;

import android.text.TextUtils;

import com.fongmi.android.tv.api.config.VodConfig;
import com.fongmi.android.tv.bean.Site;
import com.github.catvod.utils.Prefers;
import com.github.catvod.utils.Trans;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/**
 * 站點大分類（Mina 2026-12-25）：首頁頻道、換站點視窗、搜尋範圍都用這一套。
 *
 * <p>只看站點名稱判斷，不連線；順序就是優先順序，前面的規則先中先算，都沒中就是「影片」。
 * 判錯只會放錯格子，站點不會消失。</p>
 */
public enum SiteCategory {

    FILM("影片", "🎬", null),
    SHORT("短劇", "📱", "短剧|漫剧|漫短|短视"),
    ANIME("動漫", "🌸", "动漫|动画|樱花|稀饭"),
    KIDS("兒童學習", "🧸", "兔小贝|幼儿|幼小|益智|小灯塔|儿童|兴趣培养|少儿|亲子|宝宝|启蒙|儿歌|课堂|教育|小学|初中|高中|童趣"),
    SPORT("體育", "⚽", "体育|看球|球通|WWE|赛事|足球|篮球|NBA|摔跤|格斗|多多\\W*回放"),
    // 首頁功能列已經有「直播」（電視直播），這裡叫「直播站」以免混淆
    LIVE("直播站", "📺", "直播|IPTV|CNTV|央视\\W*综合|小咕|斗鱼"),
    OTHER("雜項", "🎁", "急救|科普|养生|记录片|纪录片|舞蹈|糖豆|美食|健身|戏曲|央视\\W*经典|MV|演唱会|酷狗|音悦台|蜻蜓|FM|小品|相声|评书|音乐|音频|听书|有声|KTV|(^|\\W|4K)测试|清单播放|文件播放|Emby|A站|合集");

    /** 判斷順序（和顯示順序不同）：「益智動畫」要先算兒童，「體育直播」要先算體育。 */
    private static final SiteCategory[] RULES = {KIDS, SPORT, SHORT, LIVE, OTHER, ANIME};
    private static final Set<SiteCategory> WATCH = EnumSet.of(FILM, SHORT, ANIME);

    private static final Pattern BRACKET = Pattern.compile("\\[[^\\]]*\\]|[(（](XYQH?|js|jar|py|V\\d)[)）]", Pattern.CASE_INSENSITIVE);
    private static final Pattern SYMBOL = Pattern.compile("\\d\\x{FE0F}?\\x{20E3}|[\\x{1F000}-\\x{1FAFF}\\x{2190}-\\x{21FF}\\x{2300}-\\x{23FF}\\x{2600}-\\x{27BF}\\x{2B00}-\\x{2BFF}\\x{200D}\\x{FE0F}\\x{20E3}]");
    private static final Pattern SPLIT = Pattern.compile("[|｜┃┆│丨]");
    private static final Pattern NOISE = Pattern.compile("(采集|秒播|弹幕|影视|不卡|资源|磁力|网盘|APP\\w*|AppV7|星源|镜像|点播|优质|\\d+P|1920|[34]K(线路)?)+", Pattern.CASE_INSENSITIVE);
    private static final Pattern SUFFIX = Pattern.compile("(.{2,}?)(资源|影视|APP|HTTP|VIP|线路\\d*)$", Pattern.CASE_INSENSITIVE);

    private static final Map<String, String> NAMES = new ConcurrentHashMap<>();
    private static final Map<String, SiteCategory> CACHE = new ConcurrentHashMap<>();

    private final String label;
    private final String icon;
    private final Pattern pattern;

    SiteCategory(String label, String icon, String regex) {
        this.label = label;
        this.icon = icon;
        this.pattern = regex == null ? null : Pattern.compile(regex, Pattern.CASE_INSENSITIVE);
    }

    public String getLabel() {
        return label;
    }

    public String getIcon() {
        return icon;
    }

    /** 看劇看片類（影片、短劇、動漫）：找片名時先搜這些。 */
    public boolean isWatch() {
        return WATCH.contains(this);
    }

    public static SiteCategory of(Site site) {
        return site == null ? FILM : of(site.getName());
    }

    static SiteCategory of(String name) {
        if (TextUtils.isEmpty(name)) return FILM;
        SiteCategory cached = CACHE.get(name);
        if (cached != null) return cached;
        String text = Trans.t2s(name);
        SiteCategory found = FILM;
        for (SiteCategory item : RULES) {
            if (!item.pattern.matcher(text).find()) continue;
            found = item;
            break;
        }
        CACHE.put(name, found);
        return found;
    }

    /** 好認的站點名稱：拿掉表情符號、分隔線、「秒播／採集／4K」這類字，轉成繁體。整理完沒東西就用原名。 */
    public static String cleanName(String name) {
        if (TextUtils.isEmpty(name)) return "";
        String cached = NAMES.get(name);
        if (cached != null) return cached;
        String text = BRACKET.matcher(Trans.t2s(name)).replaceAll("");
        text = SYMBOL.matcher(text).replaceAll("");
        StringBuilder sb = new StringBuilder();
        for (String part : SPLIT.split(text)) {
            part = part.trim();
            if (!part.isEmpty() && !NOISE.matcher(part).matches()) sb.append(part);
        }
        String clean = SUFFIX.matcher(sb.toString().trim()).replaceAll("$1").trim();
        // 每一段都是「優質」「採集」這類字：用第一段
        if (clean.isEmpty()) for (String part : SPLIT.split(text)) if (clean.isEmpty()) clean = part.trim();
        if (clean.isEmpty()) clean = name;
        clean = Trans.s2t(clean);
        NAMES.put(name, clean);
        return clean;
    }

    public static String cleanName(Site site) {
        return site == null ? "" : cleanName(site.getName());
    }

    /** 同一類裡名稱相同的站點視為同一個站的不同來源。 */
    public static boolean isSame(Site a, Site b) {
        return a != null && b != null && of(a) == of(b) && cleanName(a).equalsIgnoreCase(cleanName(b));
    }

    /**
     * 合併同名站點：每組只留一個代表。使用中的站點一定當代表，否則用排最前面的（呼叫端已依最愛、分數排好）。
     * 回傳 代表 → 這組有幾個來源。
     */
    public static Map<Site, Integer> merge(List<Site> sites, String currentKey) {
        Map<String, List<Site>> groups = new LinkedHashMap<>();
        for (Site site : sites) groups.computeIfAbsent(of(site) + "\n" + cleanName(site).toLowerCase(java.util.Locale.ROOT), k -> new ArrayList<>()).add(site);
        Map<Site, Integer> result = new LinkedHashMap<>();
        for (List<Site> group : groups.values()) {
            Site head = group.get(0);
            for (Site site : group) if (site.getKey().equals(currentKey)) head = site;
            result.put(head, group.size());
        }
        return result;
    }

    /** 這個倉口有哪些類別（照顯示順序）。 */
    public static List<SiteCategory> available(List<Site> sites) {
        EnumSet<SiteCategory> found = EnumSet.noneOf(SiteCategory.class);
        for (Site site : sites) found.add(of(site));
        return new ArrayList<>(found);
    }

    public static List<Site> filter(List<Site> sites, SiteCategory category) {
        if (category == null) return sites;
        List<Site> items = new ArrayList<>();
        for (Site site : sites) if (of(site) == category) items.add(site);
        return items;
    }

    /** 這一類列得出來的站點：排除隱藏的，最愛與分數高的在前。 */
    public static List<Site> ranked(SiteCategory category, String currentKey) {
        return SiteStatus.sortByServer(SiteStatus.visible(filter(VodConfig.get().getSites(), category), currentKey));
    }

    /* ---------- 每一類上次看的站點 ---------- */

    private static String lastKey(SiteCategory category) {
        return "site_channel_" + VodConfig.getCid() + "_" + category.name();
    }

    public static void remember(Site site) {
        if (site == null || site.isEmpty()) return;
        Prefers.put(lastKey(of(site)), site.getKey());
    }

    /** 按下頻道要打開的站點：上次看的那個還在就用它，否則用排第一的；這一類沒有站點回傳 null。 */
    public static Site pick(SiteCategory category) {
        List<Site> sites = ranked(category, "");
        String last = Prefers.getString(lastKey(category), "");
        if (!last.isEmpty()) for (Site site : sites) if (site.getKey().equals(last)) return site;
        return sites.isEmpty() ? null : sites.get(0);
    }

    /* ---------- 搜尋範圍 ---------- */

    /**
     * 找片名先搜的站點：看劇看片類＋最愛＋目前那個站點的同類（在兒童頻道裡搜尋就要搜得到兒童站）。
     * 順序不變；一個都沒有就全部都搜。
     */
    public static List<Site> searchFirst(List<Site> sites, Site current) {
        SiteCategory home = of(current);
        List<Site> items = new ArrayList<>();
        for (Site site : sites) {
            SiteCategory category = of(site);
            if (category.isWatch() || category == home || Favorites.isFavorite(site)) items.add(site);
        }
        return items.isEmpty() ? sites : items;
    }

    /** searchFirst 沒搜到的其餘站點。 */
    public static List<Site> searchRest(List<Site> sites, Site current) {
        List<Site> first = searchFirst(sites, current);
        if (first.size() == sites.size()) return Collections.emptyList();
        List<Site> rest = new ArrayList<>(sites);
        rest.removeAll(first);
        return rest;
    }
}
