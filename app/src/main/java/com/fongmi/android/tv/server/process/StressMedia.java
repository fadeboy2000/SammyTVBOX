package com.fongmi.android.tv.server.process;

import android.os.SystemClock;

import androidx.annotation.NonNull;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.server.Nano;
import com.fongmi.android.tv.server.Server;
import com.fongmi.android.tv.server.impl.Process;
import com.github.catvod.utils.Path;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import fi.iki.elonen.NanoHTTPD.IHTTPSession;
import fi.iki.elonen.NanoHTTPD.Response;
import fi.iki.elonen.NanoHTTPD.Response.Status;

/**
 * 實機壓力測試用的試片伺服器（2026-12-30，issue 13：高頻率的播放、斷線、503 測試只對自己的試片做，不打第三方站點）。
 *
 * <p>試片包在程式裡（assets/stress）：{@code hd} 是 1080p H.264，{@code uhd} 是 4K HEVC 10 位元 HDR10，都有 AAC 聲音（音量極小）。
 * 每段只有 24／8 秒，播放清單把它重複成任意長度，送出時改寫 TS 的時間與計數，播放器看到的是一條連續的長片。</p>
 *
 * <p>網址：{@code /stress/<片子>/<流水號>/<分鐘>/index.m3u8}。流水號讓每次開啟都是不同的影片。
 * 只有測試進行中才會回應，其他時候一律 404。</p>
 */
public class StressMedia implements Process {

    public enum Fault {NONE, BUSY, DROP, SLOW}

    private static final String ROOT = "/stress/";
    private static final int PACKET = 188;
    /** 時間基準：每秒 90000。 */
    private static final long CLOCK = 90_000L;
    /** 網路很慢時每秒給多少位元組（試片約每秒 160 KB，給不到就會卡住）。 */
    private static final int SLOW_BYTES = 40 * 1024;

    private static final Map<String, Clip> clips = new HashMap<>();
    private static final AtomicInteger failed = new AtomicInteger();
    private static final AtomicInteger served = new AtomicInteger();
    private static volatile boolean open;
    private static volatile Fault fault = Fault.NONE;

    private record Clip(String name, int parts, int seconds, File[] files, Map<Integer, Integer> counts) {
    }

    // ---- 給 DeviceStress 用 ---------------------------------------------------------------------

    /** 準備試片並開始接受請求（背景執行緒）。 */
    public static void open() throws IOException {
        synchronized (clips) {
            if (clips.isEmpty()) {
                clips.put("hd", load("hd", 3, 8));
                clips.put("uhd", load("uhd", 2, 4));
            }
        }
        fault = Fault.NONE;
        open = true;
    }

    public static void close() {
        open = false;
        fault = Fault.NONE;
        synchronized (clips) {
            for (Clip clip : clips.values()) for (File file : clip.files) file.delete();
            clips.clear();
        }
    }

    public static void setFault(Fault value) {
        failed.set(0);
        served.set(0);
        fault = value;
    }

    /** 換成這個狀況之後，擋掉（503、斷線）或變慢的請求數：0 代表故障根本沒碰到，不能算測過。 */
    public static int failed() {
        return failed.get();
    }

    /** 換成這個狀況之後，正常送出的片段數。 */
    public static int served() {
        return served.get();
    }

    public static String url(String clip, int serial, int minutes) {
        return Server.get().getAddress(true) + ROOT + clip + "/" + serial + "/" + minutes + "/index.m3u8";
    }

    public static boolean isMine(String text) {
        return text != null && text.contains("127.0.0.1") && text.contains(ROOT);
    }

    private static Clip load(String name, int parts, int seconds) throws IOException {
        File[] files = new File[parts];
        Map<Integer, Integer> counts = new HashMap<>();
        for (int i = 0; i < parts; i++) {
            files[i] = Path.cache("stress_" + name + i + ".ts");
            try (InputStream in = App.get().getAssets().open("stress/" + name + i + ".ts"); FileOutputStream out = new FileOutputStream(files[i])) {
                byte[] buffer = new byte[PACKET * 256];
                int filled = 0;
                for (int n; (n = in.read(buffer, filled, buffer.length - filled)) > 0; ) {
                    filled += n;
                    int usable = filled / PACKET * PACKET;
                    for (int p = 0; p < usable; p += PACKET) if ((buffer[p + 3] & 0x10) != 0) counts.merge(pid(buffer, p), 1, Integer::sum);
                    out.write(buffer, 0, usable);
                    System.arraycopy(buffer, usable, buffer, 0, filled - usable);
                    filled -= usable;
                }
            }
        }
        return new Clip(name, parts, seconds, files, counts);
    }

    private static int pid(byte[] b, int p) {
        return (b[p + 1] & 0x1F) << 8 | b[p + 2] & 0xFF;
    }

    // ---- 回應 -----------------------------------------------------------------------------------

    @Override
    public boolean isRequest(IHTTPSession session, String url) {
        return url.startsWith(ROOT);
    }

    @Override
    public Response doResponse(IHTTPSession session, String url, Map<String, String> files) {
        try {
            String[] parts = url.substring(ROOT.length()).split("/");
            Clip clip;
            synchronized (clips) {
                clip = open && parts.length == 4 ? clips.get(parts[0]) : null;
            }
            if (clip == null) return Nano.error(Status.NOT_FOUND, "");
            Fault now = fault;
            if (now == Fault.BUSY) {
                failed.incrementAndGet();
                Response response = Nano.error(Status.SERVICE_UNAVAILABLE, "busy");
                response.addHeader("Retry-After", "3");
                return response;
            }
            if (parts[3].endsWith(".m3u8")) {
                // 播放清單很小，斷線要連它一起擋，不然開頭那次永遠會成功
                if (now == Fault.DROP) return broken("application/vnd.apple.mpegurl", new byte[0], 4096);
                return Nano.newFixedLengthResponse(Status.OK, "application/vnd.apple.mpegurl", playlist(clip, Integer.parseInt(parts[2])));
            }
            return segment(clip, Integer.parseInt(parts[3].substring(0, parts[3].indexOf('.'))), now);
        } catch (Exception e) {
            return Nano.error(Status.NOT_FOUND, "");
        }
    }

    private static String playlist(Clip clip, int minutes) {
        int count = Math.max(1, minutes * 60 / clip.seconds);
        StringBuilder text = new StringBuilder("#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:" + clip.seconds + "\n#EXT-X-MEDIA-SEQUENCE:0\n#EXT-X-PLAYLIST-TYPE:VOD\n");
        for (int i = 0; i < count; i++) text.append(String.format(Locale.US, "#EXTINF:%d.0,\n%d.ts\n", clip.seconds, i));
        return text.append("#EXT-X-ENDLIST\n").toString();
    }

    private static Response segment(Clip clip, int index, Fault now) throws IOException {
        File file = clip.files[index % clip.parts];
        int loop = index / clip.parts;
        InputStream in = new Looped(new BufferedInputStream(new FileInputStream(file), PACKET * 128), clip, loop);
        if (now == Fault.DROP) {
            failed.incrementAndGet();
            in = new Limited(in, file.length() / 3, 0);
        } else if (now == Fault.SLOW) {
            failed.incrementAndGet();
            in = new Limited(in, Long.MAX_VALUE, SLOW_BYTES);
        } else {
            served.incrementAndGet();
        }
        return Nano.newFixedLengthResponse(Status.OK, "video/mp2t", in, file.length());
    }

    private static Response broken(String type, byte[] body, long length) {
        failed.incrementAndGet();
        return Nano.newFixedLengthResponse(Status.OK, type, new Limited(new java.io.ByteArrayInputStream(body), body.length, 0), length);
    }

    /** 把第 loop 圈的時間往後推、計數接上前一圈。 */
    private static final class Looped extends InputStream {

        private final InputStream in;
        private final Clip clip;
        private final int loop;
        private final long shift;
        private final byte[] packet = new byte[PACKET];
        private int position = PACKET;

        Looped(InputStream in, Clip clip, int loop) {
            this.in = in;
            this.clip = clip;
            this.loop = loop;
            this.shift = (long) loop * clip.parts * clip.seconds * CLOCK;
        }

        @Override
        public int read() throws IOException {
            if (position >= PACKET && !next()) return -1;
            return packet[position++] & 0xFF;
        }

        @Override
        public int read(@NonNull byte[] target, int offset, int length) throws IOException {
            int total = 0;
            while (total < length) {
                if (position >= PACKET && !next()) break;
                int n = Math.min(length - total, PACKET - position);
                System.arraycopy(packet, position, target, offset + total, n);
                position += n;
                total += n;
            }
            return total == 0 && length > 0 ? -1 : total;
        }

        private boolean next() throws IOException {
            int filled = 0;
            for (int n; filled < PACKET && (n = in.read(packet, filled, PACKET - filled)) > 0; ) filled += n;
            if (filled < PACKET) return false;
            position = 0;
            if (loop > 0) rewrite();
            return true;
        }

        private void rewrite() {
            byte[] b = packet;
            boolean payload = (b[3] & 0x10) != 0;
            int start = 4;
            if ((b[3] & 0x20) != 0) {
                int length = b[4] & 0xFF;
                if (length >= 7 && (b[5] & 0x10) != 0) shiftClock(b);
                start = 5 + length;
            }
            if (!payload) return;
            Integer count = clip.counts.get(pid(b, 0));
            if (count != null) b[3] = (byte) (b[3] & 0xF0 | (b[3] + (long) loop * count) & 0x0F);
            boolean first = (b[1] & 0x40) != 0;
            if (!first || start + 19 > PACKET || b[start] != 0 || b[start + 1] != 0 || b[start + 2] != 1) return;
            int flags = b[start + 7] & 0xC0;
            if ((flags & 0x80) != 0) shiftTime(b, start + 9);
            if (flags == 0xC0) shiftTime(b, start + 14);
        }

        private void shiftClock(byte[] b) {
            long base = (b[6] & 0xFFL) << 25 | (b[7] & 0xFFL) << 17 | (b[8] & 0xFFL) << 9 | (b[9] & 0xFFL) << 1 | (b[10] & 0x80) >> 7;
            base = base + shift & 0x1FFFFFFFFL;
            b[6] = (byte) (base >> 25);
            b[7] = (byte) (base >> 17);
            b[8] = (byte) (base >> 9);
            b[9] = (byte) (base >> 1);
            b[10] = (byte) (b[10] & 0x7F | (base & 1) << 7);
        }

        private void shiftTime(byte[] b, int p) {
            long time = (b[p] >> 1 & 7L) << 30 | (b[p + 1] & 0xFFL) << 22 | (b[p + 2] >> 1 & 0x7FL) << 15 | (b[p + 3] & 0xFFL) << 7 | b[p + 4] >> 1 & 0x7FL;
            time = time + shift & 0x1FFFFFFFFL;
            b[p] = (byte) (b[p] & 0xF1 | time >> 30 << 1);
            b[p + 1] = (byte) (time >> 22);
            b[p + 2] = (byte) (time >> 15 << 1 | 1);
            b[p + 3] = (byte) (time >> 7);
            b[p + 4] = (byte) (time << 1 | 1);
        }

        @Override
        public void close() throws IOException {
            in.close();
        }
    }

    /** 送到一半斷線（limit），或每秒只給這麼多（rate）。 */
    private static final class Limited extends InputStream {

        private final InputStream in;
        private final long limit;
        private final int rate;
        private long sent;

        Limited(InputStream in, long limit, int rate) {
            this.in = in;
            this.limit = limit;
            this.rate = rate;
        }

        @Override
        public int read() throws IOException {
            byte[] one = new byte[1];
            return read(one, 0, 1) < 0 ? -1 : one[0] & 0xFF;
        }

        @Override
        public int read(@NonNull byte[] target, int offset, int length) throws IOException {
            if (sent >= limit) throw new IOException("stress: dropped");
            int size = (int) Math.min(length, limit - sent);
            if (rate > 0 && fault == Fault.SLOW) {
                size = Math.min(size, rate / 4);
                SystemClock.sleep(250);
            }
            int n = in.read(target, offset, size);
            if (n > 0) sent += n;
            return n;
        }

        @Override
        public void close() throws IOException {
            in.close();
        }
    }
}
