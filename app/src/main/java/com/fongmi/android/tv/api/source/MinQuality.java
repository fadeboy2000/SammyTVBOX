package com.fongmi.android.tv.api.source;

import android.text.TextUtils;

import com.fongmi.android.tv.R;
import com.fongmi.android.tv.bean.Vod;
import com.fongmi.android.tv.utils.ResUtil;
import com.github.catvod.utils.Prefers;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 最低解析度設定（不限／720p／1080p／2K／4K，預設 720p）。
 *
 * <p>兩道關卡：</p>
 * <ol>
 *   <li><b>搜尋結果與換站點候選</b>：站點在備註裡標了解析度（如「480P」「TC」「1080P」「4K」）就據此過濾；
 *       沒標的一律保留 —— 大多數站點根本不標，全擋掉就什麼都找不到了。</li>
 *   <li><b>實際播放</b>：開播幾秒後讀真正的畫面尺寸，低於設定就當成這條線路失敗，自動換下一條線路／站點。</li>
 * </ol>
 */
public class MinQuality {

    private static final String KEY = "min_quality";
    /** 0 不限、1 720p、2 1080p、3 2K、4 4K */
    public static final int[] HEIGHT = {0, 720, 1080, 1440, 2160};
    private static final int[] WIDTH = {0, 1280, 1920, 2560, 3840};
    private static final int[] NAME = {R.string.min_quality_any, R.string.min_quality_720, R.string.min_quality_1080, R.string.min_quality_2k, R.string.min_quality_4k};
    private static final int DEFAULT = 1;

    private static final Pattern P_NUM = Pattern.compile("(2160|1440|1080|720|576|540|480|360|240)\\s*[pP]");

    private static final Pattern P_HD = Pattern.compile("\\bHD\\b");

    public static int get() {
        int value = Prefers.getInt(KEY, DEFAULT);
        return value < 0 || value >= HEIGHT.length ? DEFAULT : value;
    }

    public static int next() {
        int value = (get() + 1) % HEIGHT.length;
        Prefers.put(KEY, value);
        return value;
    }

    public static String getName() {
        return ResUtil.getString(NAME[get()]);
    }

    public static int minHeight() {
        return HEIGHT[get()];
    }

    /** 實際畫面是否達標（寬或高任一達到即可：電影常見 1920x800 這種寬銀幕比例）。 */
    public static boolean meets(int width, int height) {
        int level = get();
        if (level == 0 || width <= 0 || height <= 0) return true;
        int w = Math.max(width, height), h = Math.min(width, height);
        return h >= HEIGHT[level] * 0.9 || w >= WIDTH[level] * 0.9;
    }

    /** 從備註文字判斷解析度高度；看不出來回傳 -1。 */
    public static int parse(String text) {
        if (TextUtils.isEmpty(text)) return -1;
        String t = text.toUpperCase(Locale.ROOT);
        if (t.contains("4K") || t.contains("UHD") || t.contains("2160")) return 2160;
        if (t.contains("2K") || t.contains("1440")) return 1440;
        Matcher m = P_NUM.matcher(t);
        if (m.find()) return Integer.parseInt(m.group(1));
        if (t.contains("蓝光") || t.contains("藍光") || t.contains("BD") || t.contains("FHD") || t.contains("超清")) return 1080;
        if (t.contains("TC") || t.contains("TS") || t.contains("枪版") || t.contains("槍版") || t.contains("抢先") || t.contains("搶先") || t.contains("标清") || t.contains("標清")) return 480;
        if (P_HD.matcher(t).find() || t.contains("高清")) return 720;
        return -1;
    }

    /** 搜尋結果／候選是否保留：備註標明低於設定才擋，看不出來就保留。 */
    public static boolean allow(Vod item) {
        int need = minHeight();
        if (need == 0 || item == null) return true;
        int level = parse(item.getRemarks());
        return level < 0 || level >= need * 0.9;
    }
}
