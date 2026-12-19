package com.fongmi.android.tv.api.parser;

import android.util.Log;
import android.util.Xml;

import com.fongmi.android.tv.bean.Channel;
import com.fongmi.android.tv.bean.Epg;
import com.fongmi.android.tv.bean.EpgData;
import com.fongmi.android.tv.bean.Live;
import com.fongmi.android.tv.bean.Tv;
import com.fongmi.android.tv.utils.Download;
import com.fongmi.android.tv.utils.FileUtil;
import com.fongmi.android.tv.utils.Formatters;
import com.fongmi.android.tv.utils.UrlUtil;
import com.github.catvod.utils.Path;

import org.simpleframework.xml.core.Persister;
import org.xmlpull.v1.XmlPullParser;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;

public class EpgParser {

    private static final String TAG = EpgParser.class.getSimpleName();

    /** 節目表下載上限（壓縮或未壓縮檔）。 */
    private static final long MAX_DOWNLOAD_BYTES = 40L * 1024 * 1024;
    /** gzip 解壓後的 XML 上限（寫到磁碟、串流讀取，不會整份進記憶體）。 */
    private static final long MAX_XML_BYTES = 200L * 1024 * 1024;
    /** 一份節目表最多收幾筆「對得上頻道」的節目，避免超大節目表把 32 位元盒子的記憶體撐爆。 */
    private static final int MAX_PROGRAMMES = 150_000;

    private static OffsetDateTime parseFull(String source, ZoneId zoneId) {
        String s = source.trim();
        try {
            String time = s.length() > 14 ? s.substring(0, 14) : s;
            String offset = s.length() > 14 ? s.substring(14).trim() : "";
            if (!offset.isEmpty()) return parseOffset(time + " " + offset);
            return LocalDateTime.parse(time, Formatters.EPG_FULL_NO_TZ).atZone(zoneId).toOffsetDateTime();
        } catch (Exception e) {
            Log.w(TAG, "parseFull failed: " + s + " -> " + e.getMessage());
            return OffsetDateTime.ofInstant(Instant.EPOCH, ZoneOffset.UTC);
        }
    }

    private static OffsetDateTime parseOffset(String source) {
        try {
            return OffsetDateTime.parse(source, Formatters.EPG_FULL);
        } catch (Exception ignored) {
            return OffsetDateTime.parse(source, Formatters.EPG_FULL_COLON);
        }
    }

    public static void start(Live live, String url) throws Exception {
        long t0 = System.currentTimeMillis();
        File file = Path.epg(UrlUtil.path(url));
        String reason = refreshReason(file);
        boolean refresh = reason != null;
        Log.i(TAG, "start url=" + url + " file=" + file.getName() + " refresh=" + refresh + (refresh ? " reason=" + reason : ""));
        if (refresh) {
            // b102（複審）：先下載到候選檔，確認是節目表（gzip 或含 <tv 的 XML，而不是錯誤頁）才換掉舊快取。
            //       以前下載成功就直接覆蓋，錯誤頁也會把完整的舊節目表蓋掉，而且檔案時間是新的、6 小時內不再重抓。
            File candidate = new File(file.getPath() + ".new");
            File candidateXml = new File(file.getPath() + ".new.xml");
            try {
                Download.create(url, candidate).maxBytes(MAX_DOWNLOAD_BYTES).get();
                if (!looksLikeEpg(candidate)) throw new java.io.IOException("not an EPG file");
                // b104（issue 13 P2）：整份讀完驗證才取代舊檔。以前只看開頭 8KB：空白 <tv></tv>、
                //       中途截斷、解壓失敗的檔案都會蓋掉上一份可用的節目表。
                boolean gz = isGzip(candidate);
                File xml = candidate;
                if (gz) {
                    if (!FileUtil.gzipDecompress(candidate, candidateXml, MAX_XML_BYTES)) throw new java.io.IOException("gzip decompress failed");
                    xml = candidateXml;
                }
                String bad = checkXml(xml);
                if (bad != null) throw new java.io.IOException(bad);
                if (gz) Path.move(candidateXml, Path.epg(file.getName() + ".xml"));
                Path.move(candidate, file);
                // gzip 已經解壓並放好，下面不用再解一次
                if (gz) refresh = false;
            } catch (Throwable e) {
                Path.clear(candidate);
                // 下載失敗（斷網、截斷、超過上限、內容不完整）：上一版快取還在就照用，播放不受影響。
                if (!Path.exists(file)) throw e;
                Log.w(TAG, "download failed, using previous cache: " + e.getMessage());
                refresh = false;
            } finally {
                Path.clear(candidateXml);
            }
        }
        boolean gzip = isGzip(file);
        if (gzip) readGzip(live, file, refresh);
        else readXml(live, file);
        Log.i(TAG, "start done elapsed=" + (System.currentTimeMillis() - t0) + "ms");
    }

    public static Epg getEpg(String xml, String key, ZoneId zoneId) {
        try {
            Tv tv = new Persister().read(Tv.class, xml, false);
            String rawDate = tv.getDate();
            String date = rawDate.isEmpty() ? LocalDate.now(zoneId).format(Formatters.DATE) : parseFull(rawDate, zoneId).atZoneSameInstant(zoneId).format(Formatters.DATE);
            Epg epg = Epg.create(key, date);
            tv.getProgramme().forEach(programme -> epg.getList().add(getEpgData(programme, zoneId)));
            return epg;
        } catch (Exception e) {
            Log.w(TAG, "getEpg parse failed key=" + key + ": " + e.getMessage());
            return new Epg();
        }
    }

    private static String refreshReason(File file) {
        if (!Path.exists(file)) return "file-missing";
        if (!isToday(file.lastModified())) return "not-today";
        if (System.currentTimeMillis() - file.lastModified() > TimeUnit.HOURS.toMillis(6)) return "older-than-6h";
        return null;
    }

    /**
     * 完整讀一遍候選節目表（串流，不建物件）：要能讀到文件結尾、至少有一筆節目，
     * 而且最晚的節目結束日不早於昨天（涵蓋不足的舊檔不算）。
     *
     * @return null = 可用；否則是不能用的原因
     */
    private static String checkXml(File file) {
        if (!Path.exists(file) || file.length() == 0) return "empty EPG";
        int programmes = 0;
        String latest = "";
        try (InputStream input = new BufferedInputStream(new FileInputStream(file), 64 * 1024)) {
            XmlPullParser parser = Xml.newPullParser();
            parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false);
            parser.setInput(input, null);
            int event = parser.getEventType();
            while (event != XmlPullParser.END_DOCUMENT) {
                if (Thread.currentThread().isInterrupted()) return "interrupted";
                if (event == XmlPullParser.START_TAG && parser.getDepth() == 2 && "programme".equals(parser.getName())) {
                    programmes++;
                    String stop = parser.getAttributeValue(null, "stop");
                    if (stop != null && stop.trim().length() >= 8) {
                        String day = stop.trim().substring(0, 8);
                        if (day.compareTo(latest) > 0) latest = day;
                    }
                }
                event = parser.next();
            }
        } catch (Throwable e) {
            return "incomplete EPG: " + e.getMessage();
        }
        if (programmes == 0) return "EPG has no programmes";
        String yesterday = LocalDate.now().minusDays(1).format(java.time.format.DateTimeFormatter.BASIC_ISO_DATE);
        if (!latest.isEmpty() && latest.compareTo(yesterday) < 0) return "EPG out of date: " + latest;
        return null;
    }

    /** 粗略確認是節目表：gzip 解開前 8KB、或 XML 前 8KB 裡有 &lt;tv，且不是 HTML 錯誤頁。 */
    private static boolean looksLikeEpg(File file) {
        if (!Path.exists(file) || file.length() == 0) return false;
        try (java.io.InputStream raw = new java.io.BufferedInputStream(new FileInputStream(file))) {
            java.io.InputStream in = isGzip(file) ? new java.util.zip.GZIPInputStream(raw) : raw;
            byte[] buffer = new byte[8192];
            int total = 0;
            int n;
            while (total < buffer.length && (n = in.read(buffer, total, buffer.length - total)) > 0) total += n;
            String head = new String(buffer, 0, total, java.nio.charset.StandardCharsets.UTF_8).toLowerCase(java.util.Locale.ROOT);
            if (head.contains("<html")) return false;
            return head.contains("<tv");
        } catch (Throwable e) {
            return false;
        }
    }

    private static boolean isGzip(File file) {
        try (FileInputStream fis = new FileInputStream(file)) {
            return (fis.read() | (fis.read() << 8)) == 0x8B1F;
        } catch (IOException e) {
            return false;
        }
    }

    private static boolean isToday(long millis) {
        return LocalDate.ofInstant(Instant.ofEpochMilli(millis), ZoneId.systemDefault()).equals(LocalDate.now());
    }

    private static void readGzip(Live live, File file, boolean refresh) throws Exception {
        File xml = Path.epg(file.getName() + ".xml");
        boolean needsDecompression = refresh || !Path.exists(xml);
        if (needsDecompression && !FileUtil.gzipDecompress(file, xml, MAX_XML_BYTES)) Log.w(TAG, "gzip decompress failed file=" + file);
        readXml(live, xml);
    }

    private static void readXml(Live live, File file) throws Exception {
        ZoneId zoneId = live.getZoneId();
        Map<String, Channel> liveChannelMap = prepareLiveChannels(live);
        ProgrammeResult result = parseStreaming(file, liveChannelMap, zoneId);
        bindResultsToLive(live, result);
    }

    private static Map<String, Channel> prepareLiveChannels(Live live) {
        Map<String, Channel> map = new HashMap<>();
        live.getGroups().stream()
                .flatMap(group -> group.getChannel().stream())
                .forEach(channel -> {
                    if (!channel.getTvgId().isEmpty()) map.putIfAbsent(channel.getTvgId(), channel);
                    if (!channel.getTvgName().isEmpty()) map.putIfAbsent(channel.getTvgName(), channel);
                    if (!channel.getName().isEmpty()) map.putIfAbsent(channel.getName(), channel);
                });
        return map;
    }

    /**
     * 串流讀取 XMLTV：邊讀邊比對頻道，對不上目前直播源的節目直接跳過，不建立任何物件。
     *
     * <p>以前用 Simple XML 先把整份節目表（所有頻道、所有節目）建成物件樹再過濾，300 個頻道、
     * 7 天的節目表光這一步就要約 35 MB 堆積，在 32 位元盒子上會和播放器、圖片搶記憶體。
     * 檔案中途截斷或格式錯誤時，保留已讀到的部分，不讓整份節目表失效。</p>
     */
    private static ProgrammeResult parseStreaming(File file, Map<String, Channel> liveChannelMap, ZoneId zoneId) throws Exception {
        Map<String, Map<String, Epg>> epgMap = new HashMap<>();
        Map<String, String> srcMap = new HashMap<>();
        Map<String, List<XmlChannel>> xmlChannels = new HashMap<>();
        Map<String, Channel> channelCache = new HashMap<>();
        Set<String> channelMiss = new HashSet<>();
        int skipped = 0;
        int count = 0;
        try (InputStream input = new BufferedInputStream(new FileInputStream(file), 64 * 1024)) {
            XmlPullParser parser = Xml.newPullParser();
            parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false);
            parser.setInput(input, null);
            int event = parser.getEventType();
            while (event != XmlPullParser.END_DOCUMENT) {
                if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
                if (event == XmlPullParser.START_TAG && parser.getDepth() == 2) {
                    String name = parser.getName();
                    if ("channel".equals(name)) {
                        XmlChannel channel = readChannel(parser);
                        xmlChannels.computeIfAbsent(channel.id, k -> new ArrayList<>(1)).add(channel);
                    } else if ("programme".equals(name)) {
                        String xmlChannelId = attr(parser, "channel");
                        Channel target;
                        if (channelCache.containsKey(xmlChannelId)) {
                            target = channelCache.get(xmlChannelId);
                        } else if (channelMiss.contains(xmlChannelId)) {
                            target = null;
                        } else {
                            target = findTargetChannel(xmlChannelId, liveChannelMap, xmlChannels);
                            if (target != null) channelCache.put(xmlChannelId, target);
                            // <channel> 通常寫在所有節目之前；還沒讀到該頻道定義時先不記成「對不上」，之後再試。
                            else if (xmlChannels.containsKey(xmlChannelId)) channelMiss.add(xmlChannelId);
                        }
                        if (target == null || count >= MAX_PROGRAMMES) {
                            skipped++;
                            skip(parser);
                        } else {
                            String start = attr(parser, "start");
                            String stop = attr(parser, "stop");
                            String title = readTitle(parser);
                            OffsetDateTime startDate = parseFull(start, zoneId);
                            OffsetDateTime endDate = parseFull(stop, zoneId);
                            String liveTvgId = target.getTvgId();
                            String programmeDate = startDate.atZoneSameInstant(zoneId).format(Formatters.DATE);
                            epgMap.computeIfAbsent(liveTvgId, k -> new HashMap<>())
                                    .computeIfAbsent(programmeDate, d -> Epg.create(liveTvgId, d))
                                    .getList().add(getEpgData(startDate, endDate, zoneId, title));
                            count++;
                            if (!srcMap.containsKey(liveTvgId)) {
                                List<XmlChannel> items = xmlChannels.get(xmlChannelId);
                                if (items != null) for (XmlChannel ch : items) {
                                    if (!ch.src.isEmpty()) {
                                        srcMap.put(liveTvgId, ch.src);
                                        break;
                                    }
                                }
                            }
                        }
                    }
                }
                event = parser.next();
            }
        } catch (InterruptedException e) {
            throw e;
        } catch (Exception e) {
            // 截斷 / 格式錯誤：已讀到的節目照用；一筆都沒有才當失敗。
            Log.w(TAG, "parseStreaming stopped early: " + e.getMessage() + " matched=" + count);
            if (count == 0) throw e;
        }
        Log.i(TAG, "parseStreaming skipped(no match)=" + skipped + " programmes=" + count + " matched channels=" + epgMap.size());
        return new ProgrammeResult(epgMap, srcMap);
    }

    private static String attr(XmlPullParser parser, String name) {
        String value = parser.getAttributeValue(null, name);
        return value == null ? "" : value;
    }

    private static XmlChannel readChannel(XmlPullParser parser) throws Exception {
        XmlChannel channel = new XmlChannel(attr(parser, "id"));
        int depth = parser.getDepth();
        int event;
        while ((event = parser.next()) != XmlPullParser.END_DOCUMENT) {
            if (event == XmlPullParser.END_TAG && parser.getDepth() == depth) break;
            if (event != XmlPullParser.START_TAG || parser.getDepth() != depth + 1) continue;
            String name = parser.getName();
            if ("display-name".equals(name)) {
                String text = readText(parser);
                if (!text.isEmpty()) channel.names.add(text);
            } else if ("icon".equals(name)) {
                if (channel.src.isEmpty()) channel.src = attr(parser, "src");
                skip(parser);
            } else {
                skip(parser);
            }
        }
        return channel;
    }

    private static String readTitle(XmlPullParser parser) throws Exception {
        String title = "";
        int depth = parser.getDepth();
        int event;
        while ((event = parser.next()) != XmlPullParser.END_DOCUMENT) {
            if (event == XmlPullParser.END_TAG && parser.getDepth() == depth) break;
            if (event != XmlPullParser.START_TAG || parser.getDepth() != depth + 1) continue;
            if (title.isEmpty() && "title".equals(parser.getName())) title = readText(parser);
            else skip(parser);
        }
        return title;
    }

    /** 讀目前標籤內的文字（游標停在它的 END_TAG）。 */
    private static String readText(XmlPullParser parser) throws Exception {
        StringBuilder sb = new StringBuilder();
        int depth = parser.getDepth();
        int event;
        while ((event = parser.next()) != XmlPullParser.END_DOCUMENT) {
            if (event == XmlPullParser.END_TAG && parser.getDepth() == depth) break;
            if (event == XmlPullParser.TEXT && parser.getDepth() == depth) sb.append(parser.getText());
        }
        return sb.toString().trim();
    }

    /** 跳過目前標籤整段（游標停在它的 END_TAG）。 */
    private static void skip(XmlPullParser parser) throws Exception {
        int depth = parser.getDepth();
        int event;
        while ((event = parser.next()) != XmlPullParser.END_DOCUMENT) {
            if (event == XmlPullParser.END_TAG && parser.getDepth() == depth) return;
        }
    }

    private static Channel findTargetChannel(String xmlChannelId, Map<String, Channel> liveChannelMap, Map<String, List<XmlChannel>> xmlChannelIdMap) {
        Channel targetChannel = liveChannelMap.get(xmlChannelId);
        if (targetChannel != null) return targetChannel;
        List<XmlChannel> channels = xmlChannelIdMap.get(xmlChannelId);
        if (channels == null) return null;
        for (XmlChannel channel : channels) for (String name : channel.names) if (liveChannelMap.containsKey(name)) return liveChannelMap.get(name);
        return null;
    }

    private static void bindResultsToLive(Live live, ProgrammeResult result) {
        int[] counts = {0, 0};
        live.getGroups().stream()
                .flatMap(group -> group.getChannel().stream())
                .forEach(channel -> {
                    String tvgId = channel.getTvgId();
                    Map<String, Epg> dateMap = result.epgMap.get(tvgId);
                    if (dateMap != null) {
                        channel.setDataList(new ArrayList<>(dateMap.values()), live.getZoneId());
                        counts[0]++;
                    } else {
                        counts[1]++;
                    }
                    if (channel.getLogo().isEmpty()) {
                        String src = result.srcMap.get(tvgId);
                        if (src != null) channel.setLogo(src);
                    }
                });
        Log.i(TAG, "bindResultsToLive with-epg=" + counts[0] + " without-epg=" + counts[1]);
    }

    private static EpgData getEpgData(Tv.Programme programme, ZoneId zoneId) {
        OffsetDateTime startDate = parseFull(programme.getStart(), zoneId);
        OffsetDateTime endDate = parseFull(programme.getStop(), zoneId);
        return getEpgData(startDate, endDate, zoneId, programme);
    }

    private static EpgData getEpgData(OffsetDateTime startDate, OffsetDateTime endDate, ZoneId zoneId, Tv.Programme programme) {
        return getEpgData(startDate, endDate, zoneId, programme.getTitle());
    }

    private static EpgData getEpgData(OffsetDateTime startDate, OffsetDateTime endDate, ZoneId zoneId, String title) {
        try {
            EpgData epgData = new EpgData();
            epgData.setTitle(title);
            epgData.setStart(startDate.atZoneSameInstant(zoneId).format(Formatters.TIME));
            epgData.setEnd(endDate.atZoneSameInstant(zoneId).format(Formatters.TIME));
            epgData.setStartTime(startDate.toInstant().toEpochMilli());
            epgData.setEndTime(endDate.toInstant().toEpochMilli());
            epgData.trans();
            return epgData;
        } catch (Exception e) {
            return new EpgData();
        }
    }

    private static class XmlChannel {

        final String id;
        final List<String> names = new ArrayList<>(2);
        String src = "";

        XmlChannel(String id) {
            this.id = id;
        }
    }

    private static class ProgrammeResult {

        Map<String, Map<String, Epg>> epgMap;
        Map<String, String> srcMap;

        public ProgrammeResult(Map<String, Map<String, Epg>> epgMap, Map<String, String> srcMap) {
            this.epgMap = epgMap;
            this.srcMap = srcMap;
        }
    }
}
