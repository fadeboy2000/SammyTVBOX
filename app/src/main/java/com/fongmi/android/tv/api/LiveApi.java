package com.fongmi.android.tv.api;

import androidx.annotation.NonNull;

import com.fongmi.android.tv.R;
import com.fongmi.android.tv.api.config.LiveConfig;
import com.fongmi.android.tv.api.parser.EpgParser;
import com.fongmi.android.tv.api.parser.LiveParser;
import com.fongmi.android.tv.bean.Channel;
import com.fongmi.android.tv.bean.Epg;
import com.fongmi.android.tv.bean.EpgData;
import com.fongmi.android.tv.bean.Group;
import com.fongmi.android.tv.bean.Live;
import com.fongmi.android.tv.bean.Result;
import com.fongmi.android.tv.player.extractor.Source;
import com.fongmi.android.tv.utils.Formatters;
import com.fongmi.android.tv.utils.Task;
import com.github.catvod.net.OkHttp;

import java.time.LocalDate;
import java.time.ZoneId;

public class LiveApi {

    /** 單台單日節目表讀取上限（正常只有幾十 KB）。 */
    private static final long EPG_DAY_MAX_BYTES = 2L * 1024 * 1024;
    /** 單台單日節目表整體逾時。 */
    private static final long EPG_DAY_TIMEOUT = 8_000;

    public static void parse(@NonNull Live item) throws Exception {
        LiveParser.start(item.recent());
        item.getGroups().removeIf(Group::isEmpty);
        if (item.getGroups().isEmpty() || item.getGroups().get(0).isKeep()) return;
        item.getGroups().add(0, Group.create(R.string.keep));
        LiveConfig.get().applyKeepsToGroups(item.getGroups());
    }

    public static boolean parseXml(@NonNull Live item) {
        return item.getEpgXml().stream().map(url -> startXml(item, url)).reduce(false, Boolean::logicalOr);
    }

    /** 處理中的鄰日節目表補抓（倉口｜頻道｜節目表網址｜時區｜日期）。 */
    private static final java.util.Set<String> EPG_INFLIGHT = java.util.concurrent.ConcurrentHashMap.newKeySet();

    @NonNull
    public static Epg getEpg(@NonNull Channel item, @NonNull ZoneId zoneId) {
        String today = LocalDate.now(zoneId).format(Formatters.DATE);
        // b102（複審）：先抓今天（畫面要顯示的那天），再補昨天、明天。以前昨天排第一，昨天慢就把外層 5 秒用完，
        //       今天明明有快取也可能拿到空結果。
        // b104（issue 13 P2）：只有今天在這裡等；昨天、明天改到背景各自補抓。以前三天排在同一個 5 秒裡，
        //       昨天慢（例如 6 秒）時外層逾時，今天明明抓到了畫面還是空的。
        if (!Thread.currentThread().isInterrupted()) fetchEpgDay(item, zoneId, 0);
        for (int offset : new int[]{-1, 1}) {
            if (!needEpgDay(item, zoneId, offset)) continue;
            // issue 13 P2：同一頻道同一天只留一個處理中的補抓。以前每次讀節目表都再派一次，
            // 鄰日慢的時候 5 條共用執行緒全被占滿、其他背景工作排隊。完成（成功或失敗）就移除，之後可以重試。
            String key = LiveConfig.getUrl() + "|" + item.getName() + "|" + item.getEpg() + "|" + zoneId + "|" + LocalDate.now(zoneId).plusDays(offset);
            if (!EPG_INFLIGHT.add(key)) continue;
            Task.execute(() -> {
                try {
                    fetchEpgDay(item, zoneId, offset);
                } catch (Throwable e) {
                    e.printStackTrace();
                } finally {
                    EPG_INFLIGHT.remove(key);
                }
            });
        }
        return item.getDataList().stream().filter(epg -> epg.equal(today)).findFirst().orElseGet(Epg::new).selected();
    }

    @NonNull
    public static Result getUrl(@NonNull Channel item) throws Exception {
        Source.get().stop();
        Result result = item.result();
        result.setUrl(Source.get().fetch(result));
        return result;
    }

    @NonNull
    public static Result getUrl(@NonNull Channel item, @NonNull EpgData data) throws Exception {
        Result result = getUrl(item);
        result.setUrl(item.getCatchup().format(result.getRealUrl(), data));
        if (item.isRtsp()) result.getHeader().put("rtsp_range", data.getRange());
        return result;
    }

    private static boolean startXml(Live item, String url) {
        try {
            EpgParser.start(item, url);
            return true;
        } catch (Exception e) {
            e.printStackTrace();
            return false;
        }
    }

    private static boolean needEpgDay(@NonNull Channel item, @NonNull ZoneId zoneId, int offset) {
        String date = LocalDate.now(zoneId).plusDays(offset).format(Formatters.DATE);
        String url = item.getEpg().replace("{date}", date);
        return url.startsWith("http") && item.getDataList().stream().noneMatch(epg -> epg.equal(date));
    }

    private static void fetchEpgDay(@NonNull Channel item, @NonNull ZoneId zoneId, int offset) {
        String date = LocalDate.now(zoneId).plusDays(offset).format(Formatters.DATE);
        String url = item.getEpg().replace("{date}", date);
        boolean need = needEpgDay(item, zoneId, offset);
        // 單日節目表有讀取上限與整體逾時（以前整份讀成字串，沒有上限）；讀失敗回空字串、保留原資料
        if (!need) return;
        String body = OkHttp.string(url, null, EPG_DAY_MAX_BYTES, EPG_DAY_TIMEOUT);
        if (body.isEmpty()) return;
        Epg epg = Epg.objectFrom(body, item.getTvgId(), zoneId);
        // 解析失敗（空殼、日期空白）不要塞進去，免得佔掉八天視窗的一格
        if (epg == null || android.text.TextUtils.isEmpty(epg.getDate())) return;
        item.setData(epg, zoneId);
    }
}
