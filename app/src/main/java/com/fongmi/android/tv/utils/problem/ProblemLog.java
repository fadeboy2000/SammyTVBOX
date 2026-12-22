package com.fongmi.android.tv.utils.problem;

import android.app.Activity;
import android.app.ActivityManager;
import android.content.Context;
import android.os.Build;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.BuildConfig;
import com.github.catvod.utils.Prefers;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Date;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Pattern;

/**
 * 問題記錄（2026-12-20，Mina：出問題就把有幫助的記錄上傳集中，之後定期處理；不能影響效能）。
 *
 * <p>效能原則：</p>
 * <ul>
 *   <li>平常不寫流水記錄。只有出問題時呼叫 {@link #report}：呼叫端只把「代碼 + 幾個欄位」丟進單一背景執行緒，
 *       自己立刻返回。</li>
 *   <li>嚴重問題（{@link ErrorCode#SEVERE}）各寫一份記錄檔到 filesDir/problems/outbox；同一代碼＋同一特徵
 *       6 小時內只寫一次，之後只計數。輕微問題只計數，每天彙總成一份。</li>
 *   <li>要進一步追查某個代碼時，在集中倉庫的 control.json 打開那個代碼的「詳細記錄」（{@link #verbose}），
 *       盒子下次連線時讀到，之後那個代碼才附上系統記錄與最近的動作紀錄（{@link #event}）。
 *       沒打開時 {@link #event} 只讀一個變數就返回。</li>
 * </ul>
 *
 * <p>上傳由 {@link ProblemUpload} 處理；沒有設定上傳金鑰的版本只存在盒子裡（最多 30 份）。</p>
 */
public final class ProblemLog {

    static final String DIR = "problems";
    static final String OUTBOX = "outbox";
    static final int MAX_OUTBOX = 30;
    private static final long DEDUPE_MS = 6 * 60 * 60 * 1000L;
    private static final int MAX_SEVERE_PER_DAY = 20;
    private static final int MAX_SAMPLES = 3;
    private static final int EVENT_LINES = 150;
    private static final int LOGCAT_LINES = 400;
    private static final int MAX_FILE_CHARS = 200_000;

    private static final String KEY_DEVICE = "problem_device";
    private static final String KEY_DIGEST = "problem_digest";
    private static final String KEY_SEEN = "problem_seen";
    private static final String KEY_CONTROL = "problem_control";

    private static final ExecutorService worker = Executors.newSingleThreadExecutor(r -> {
        Thread thread = new Thread(r, "problem-log");
        thread.setPriority(Thread.MIN_PRIORITY);
        thread.setDaemon(true);
        return thread;
    });

    private static final ArrayDeque<String> events = new ArrayDeque<>();
    /** 有任何代碼打開詳細記錄時才收集 {@link #event}。 */
    private static volatile boolean eventsOn;
    private static volatile JsonObject control;
    /**
     * 排隊中（還沒寫成檔）的問題數。b127 複審 issue 13 P1：上傳卡住時大量回報會堆在佇列裡。
     * 入列前就限制數量與長度，超過的只計數（{@link #dropped}），寫進下一份記錄。
     */
    private static final java.util.concurrent.atomic.AtomicInteger pending = new java.util.concurrent.atomic.AtomicInteger();
    private static final java.util.concurrent.atomic.AtomicInteger dropped = new java.util.concurrent.atomic.AtomicInteger();
    private static final int MAX_PENDING_SEVERE = 32;
    private static final int MAX_PENDING_MINOR = 16;
    /** 附加內容上限：嚴重問題 32K 字元（夠放原生崩潰的當事執行緒堆疊），輕微 4K。最壞約 32 × 32K。 */
    private static final int MAX_TEXT_SEVERE = 32_000;
    private static final int MAX_TEXT_MINOR = 4_000;
    private static final int MAX_FIELD_CHARS = 500;

    /**
     * 名稱裡含這些字的欄位，值一律遮掉（b127 複審：補上前綴名稱如 userToken、網址編碼 %3D、巢狀 {...}、換行）。
     * 寧可多遮。
     */
    private static final Pattern SECRET = Pattern.compile("(?i)([\\w.-]*(?:password|passwd|pwd|pass|token|cookie|authorization|auth|secret|sign|signature|key|sid|session|ticket|credential)[\\w.-]*[\"']?\\s*(?:[=:]|%3D|%3A)\\s*[\"']?)(\\{[^}]*\\}|\\[[^\\]]*\\]|[^&\\s\"',;}]+)");
    /** 網址裡的帳號密碼：scheme://user:pass@host */
    private static final Pattern USERINFO = Pattern.compile("(?i)([a-z][a-z0-9+.-]*://)[^/\\s:@]+:[^/\\s@]+@");
    private static final Pattern BEARER = Pattern.compile("(?i)(bearer|basic)\\s+[A-Za-z0-9._~+/=-]{8,}");

    private ProblemLog() {
    }

    /** App.onCreate：讀取上次的詳細記錄設定。 */
    public static void init() {
        try {
            control = JsonParser.parseString(Prefers.getString(KEY_CONTROL, "{}")).getAsJsonObject();
        } catch (Throwable e) {
            control = new JsonObject();
        }
        eventsOn = anyVerbose();
    }

    /**
     * 回報一個問題。可在任何執行緒呼叫，立刻返回。
     *
     * @param error  可為 null；嚴重問題才會附上堆疊
     * @param fields 成對的「名稱, 值」，例如 "site", key, "msg", msg
     */
    public static void report(String code, Throwable error, String... fields) {
        if (!admit(code)) return;
        long time = System.currentTimeMillis();
        String page = pageName();
        String[] clean = cleanFields(fields);
        try {
            worker.execute(() -> run(code, time, page, error, null, clean));
        } catch (Throwable e) {
            pending.decrementAndGet();
        }
    }

    /** 同 {@link #report}，但直接附上一段已經寫好的內容（例如上次閃退留下的 fatal.txt）。 */
    public static void reportText(String code, String text, String... fields) {
        if (!admit(code)) return;
        long time = System.currentTimeMillis();
        String clean = text == null ? null : scrub(clip(text, ErrorCode.get(code).isSevere() ? MAX_TEXT_SEVERE : MAX_TEXT_MINOR));
        String[] cleanFields = cleanFields(fields);
        try {
            worker.execute(() -> run(code, time, "", null, clean, cleanFields));
        } catch (Throwable e) {
            pending.decrementAndGet();
        }
    }

    /** 入列前的關卡：嚴重問題最多排 32 筆、輕微 16 筆，超過只計數。 */
    private static boolean admit(String code) {
        int limit = ErrorCode.get(code).isSevere() ? MAX_PENDING_SEVERE : MAX_PENDING_MINOR;
        if (pending.incrementAndGet() > limit) {
            pending.decrementAndGet();
            dropped.incrementAndGet();
            return false;
        }
        return true;
    }

    /** 入列前先截短、遮罩（不讓未遮罩的值停在佇列或寫進設定檔）。 */
    private static String[] cleanFields(String[] fields) {
        if (fields == null) return null;
        String[] out = new String[fields.length];
        for (int i = 0; i < fields.length; i++) out[i] = fields[i] == null ? "null" : scrub(clip(fields[i], MAX_FIELD_CHARS));
        return out;
    }

    private static void run(String code, long time, String page, Throwable error, String text, String[] fields) {
        try {
            handle(code, time, page, error, text, fields);
        } finally {
            pending.decrementAndGet();
        }
    }

    /** 動作紀錄：只有打開詳細記錄時才收集（最近 150 行，只在記憶體裡）。 */
    public static void event(String text) {
        if (!eventsOn) return;
        String line = new SimpleDateFormat("HH:mm:ss.SSS", Locale.US).format(new Date()) + " " + text;
        synchronized (events) {
            events.addLast(line);
            while (events.size() > EVENT_LINES) events.removeFirst();
        }
    }

    /** 這個代碼目前要不要附詳細記錄（集中倉庫 control.json 決定，有到期日）。 */
    public static boolean verbose(String code) {
        JsonObject c = control;
        if (c == null || !c.has("verbose")) return false;
        try {
            JsonObject map = c.getAsJsonObject("verbose");
            return active(map, code) || active(map, "*");
        } catch (Throwable e) {
            return false;
        }
    }

    // ---- 背景執行緒 ------------------------------------------------------------------------------

    private static void handle(String code, long time, String page, Throwable error, String text, String[] fields) {
        try {
            ErrorCode.Entry entry = ErrorCode.get(code);
            String sig = signature(code, error, fields);
            boolean verbose = verbose(code);
            if (entry.isSevere() || verbose) {
                if (seenRecently(sig, time) && !verbose) {
                    count(code, sig, fields, true);
                } else if (!dailyBudget(time)) {
                    count(code, sig, fields, true);
                } else {
                    writeIncident(entry, time, page, error, text, fields, verbose || (entry.isSevere() && !ErrorCode.HELLO.equals(code)));
                    markSeen(sig, time);
                }
            } else {
                count(code, sig, fields, false);
            }
            ProblemUpload.soon();
        } catch (Throwable ignored) {
        }
    }

    private static void writeIncident(ErrorCode.Entry entry, long time, String page, Throwable error, String text, String[] fields, boolean logcat) throws Exception {
        StringBuilder sb = new StringBuilder(4096);
        header(sb, entry.code, entry.name, time);
        sb.append("page: ").append(page == null || page.isEmpty() ? "-" : page).append('\n');
        memory(sb);
        fields(sb, fields);
        if (error != null) sb.append("\n--- stack ---\n").append(stack(error));
        if (text != null && !text.isEmpty()) sb.append("\n--- detail ---\n").append(text).append('\n');
        String ev = eventsText();
        if (!ev.isEmpty()) sb.append("\n--- events ---\n").append(ev);
        if (logcat) sb.append("\n--- logcat (W+) ---\n").append(logcat());
        String name = new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(new Date(time)) + "-" + entry.code + "-" + uid() + "-" + BuildConfig.VERSION_NAME;
        save(name, sb);
    }

    /** 每天一份彙總：輕微問題的次數與最多 3 個例子。 */
    static void flushDigest(boolean force) {
        try {
            JsonObject digest = digest();
            if (!digest.has("counts") || digest.getAsJsonObject("counts").size() == 0) return;
            long start = digest.has("start") ? digest.get("start").getAsLong() : 0;
            if (!force && System.currentTimeMillis() - start < 24 * 60 * 60 * 1000L) return;
            StringBuilder sb = new StringBuilder(2048);
            header(sb, "DIGEST", "每日彙總", System.currentTimeMillis());
            sb.append("since: ").append(stamp(start)).append('\n');
            JsonObject counts = digest.getAsJsonObject("counts");
            JsonObject samples = digest.has("samples") ? digest.getAsJsonObject("samples") : new JsonObject();
            for (Map.Entry<String, JsonElement> item : counts.entrySet()) {
                String code = item.getKey();
                sb.append('\n').append(code).append(" ").append(ErrorCode.get(code.replace("(重複)", "")).name).append(" × ").append(item.getValue().getAsInt()).append('\n');
                if (samples.has(code)) for (JsonElement s : samples.getAsJsonArray(code)) sb.append("  - ").append(s.getAsString()).append('\n');
            }
            save(new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(new Date()) + "-DIGEST-" + uid() + "-" + BuildConfig.VERSION_NAME, sb);
            Prefers.put(KEY_DIGEST, "{}");
        } catch (Throwable ignored) {
        }
    }

    static void post(Runnable task) {
        try {
            worker.execute(task);
        } catch (Throwable ignored) {
        }
    }

    /** 由上傳端讀到新的 control.json 時呼叫。 */
    static void setControl(String json) {
        try {
            JsonObject object = JsonParser.parseString(json).getAsJsonObject();
            control = object;
            Prefers.put(KEY_CONTROL, object.toString());
            eventsOn = anyVerbose();
            if (!eventsOn) synchronized (events) {
                events.clear();
            }
        } catch (Throwable ignored) {
        }
    }

    static File outbox() {
        File dir = new File(new File(App.get().getFilesDir(), DIR), OUTBOX);
        if (!dir.exists()) dir.mkdirs();
        return dir;
    }

    static String deviceId() {
        String id = Prefers.getString(KEY_DEVICE, "");
        if (id.isEmpty()) {
            id = UUID.randomUUID().toString().replace("-", "").substring(0, 6);
            Prefers.put(KEY_DEVICE, id);
        }
        return id;
    }

    static String deviceTag() {
        String model = Build.MODEL == null ? "device" : Build.MODEL.replaceAll("[^A-Za-z0-9]+", "");
        if (model.isEmpty()) model = "device";
        if (model.length() > 16) model = model.substring(0, 16);
        return model + "-" + deviceId();
    }

    // ---- 小工具 ----------------------------------------------------------------------------------

    private static void header(StringBuilder sb, String code, String name, long time) {
        sb.append("code: ").append(code).append('\n');
        sb.append("name: ").append(name).append('\n');
        sb.append("build: ").append(BuildConfig.VERSION_NAME).append(" (").append(BuildConfig.VERSION_CODE).append(") ").append(BuildConfig.FLAVOR).append('\n');
        sb.append("device: ").append(Build.MANUFACTURER).append(' ').append(Build.MODEL).append(" / Android ").append(Build.VERSION.RELEASE).append(" (").append(Build.VERSION.SDK_INT).append(") / ").append(Build.SUPPORTED_ABIS.length > 0 ? Build.SUPPORTED_ABIS[0] : "?").append(" / id ").append(deviceId()).append('\n');
        sb.append("time: ").append(stamp(time)).append('\n');
        int lost = dropped.getAndSet(0);
        if (lost > 0) sb.append("dropped: ").append(lost).append(" (排隊太多，沒記到的問題數)\n");
        try {
            String depot = com.fongmi.android.tv.api.config.VodConfig.getDesc();
            if (depot != null && !depot.isEmpty()) sb.append("depot: ").append(depot).append('\n');
        } catch (Throwable ignored) {
        }
    }

    private static void memory(StringBuilder sb) {
        try {
            ActivityManager am = (ActivityManager) App.get().getSystemService(Context.ACTIVITY_SERVICE);
            ActivityManager.MemoryInfo info = new ActivityManager.MemoryInfo();
            am.getMemoryInfo(info);
            Runtime rt = Runtime.getRuntime();
            sb.append("memory: avail ").append(info.availMem >> 20).append("MB / total ").append(info.totalMem >> 20).append("MB, java ").append((rt.totalMemory() - rt.freeMemory()) >> 20).append('/').append(rt.maxMemory() >> 20).append("MB, threads ").append(com.fongmi.android.tv.utils.ThreadWatch.count()).append('\n');
        } catch (Throwable ignored) {
        }
    }

    private static void fields(StringBuilder sb, String[] fields) {
        if (fields == null) return;
        for (int i = 0; i + 1 < fields.length; i += 2) {
            sb.append(fields[i]).append(": ").append(clip(fields[i + 1], 500)).append('\n');
        }
    }

    private static String fieldsLine(String[] fields) {
        if (fields == null || fields.length == 0) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i + 1 < fields.length; i += 2) {
            if (sb.length() > 0) sb.append(", ");
            sb.append(fields[i]).append('=').append(clip(fields[i + 1], 120));
        }
        return sb.toString();
    }

    /** 同一問題的特徵：代碼 + 錯誤類別與第一個堆疊位置 + site 欄位。 */
    private static String signature(String code, Throwable error, String[] fields) {
        StringBuilder sb = new StringBuilder(code);
        if (error != null) {
            Throwable root = error;
            while (root.getCause() != null && root.getCause() != root) root = root.getCause();
            sb.append('|').append(root.getClass().getName());
            StackTraceElement[] trace = root.getStackTrace();
            if (trace.length > 0) sb.append('|').append(trace[0].getClassName()).append('.').append(trace[0].getMethodName());
        }
        if (fields != null) {
            for (int i = 0; i + 1 < fields.length; i += 2) {
                if ("site".equals(fields[i]) || "kind".equals(fields[i])) sb.append('|').append(fields[i + 1]);
            }
        }
        return sb.toString();
    }

    private static boolean seenRecently(String sig, long time) {
        try {
            JsonObject seen = JsonParser.parseString(Prefers.getString(KEY_SEEN, "{}")).getAsJsonObject();
            return seen.has(sig) && time - seen.get(sig).getAsLong() < DEDUPE_MS;
        } catch (Throwable e) {
            return false;
        }
    }

    private static void markSeen(String sig, long time) {
        try {
            JsonObject seen = JsonParser.parseString(Prefers.getString(KEY_SEEN, "{}")).getAsJsonObject();
            JsonObject keep = new JsonObject();
            for (Map.Entry<String, JsonElement> e : seen.entrySet()) {
                if (time - e.getValue().getAsLong() < DEDUPE_MS) keep.add(e.getKey(), e.getValue());
            }
            keep.addProperty(sig, time);
            JsonObject day = JsonParser.parseString(Prefers.getString(KEY_SEEN + "_day", "{}")).getAsJsonObject();
            String today = new SimpleDateFormat("yyyyMMdd", Locale.US).format(new Date(time));
            int n = day.has(today) ? day.get(today).getAsInt() : 0;
            JsonObject next = new JsonObject();
            next.addProperty(today, n + 1);
            Prefers.put(KEY_SEEN, keep.toString());
            Prefers.put(KEY_SEEN + "_day", next.toString());
        } catch (Throwable ignored) {
        }
    }

    private static boolean dailyBudget(long time) {
        try {
            JsonObject day = JsonParser.parseString(Prefers.getString(KEY_SEEN + "_day", "{}")).getAsJsonObject();
            String today = new SimpleDateFormat("yyyyMMdd", Locale.US).format(new Date(time));
            return !day.has(today) || day.get(today).getAsInt() < MAX_SEVERE_PER_DAY;
        } catch (Throwable e) {
            return true;
        }
    }

    private static JsonObject digest() {
        try {
            return JsonParser.parseString(Prefers.getString(KEY_DIGEST, "{}")).getAsJsonObject();
        } catch (Throwable e) {
            return new JsonObject();
        }
    }

    /** 計數（輕微問題、或重複的嚴重問題）：存在設定裡，每天彙總時上傳。 */
    private static void count(String code, String sig, String[] fields, boolean duplicate) {
        JsonObject digest = digest();
        if (!digest.has("start")) digest.addProperty("start", System.currentTimeMillis());
        JsonObject counts = digest.has("counts") ? digest.getAsJsonObject("counts") : new JsonObject();
        JsonObject samples = digest.has("samples") ? digest.getAsJsonObject("samples") : new JsonObject();
        String key = duplicate ? code + "(重複)" : code;
        counts.addProperty(key, (counts.has(key) ? counts.get(key).getAsInt() : 0) + 1);
        JsonArray list = samples.has(key) ? samples.getAsJsonArray(key) : new JsonArray();
        if (list.size() < MAX_SAMPLES) {
            String brief = scrub(fieldsLine(fields));
            boolean dup = false;
            for (JsonElement e : list) if (e.getAsString().endsWith(" " + brief)) dup = true;
            if (!dup) list.add(stamp(System.currentTimeMillis()).substring(5, 16) + " " + brief);
        }
        samples.add(key, list);
        digest.add("counts", counts);
        digest.add("samples", samples);
        Prefers.put(KEY_DIGEST, digest.toString());
    }

    private static void save(String name, StringBuilder sb) throws Exception {
        String text = scrub(sb.length() > MAX_FILE_CHARS ? sb.substring(0, MAX_FILE_CHARS) + "\n…(截斷)\n" : sb.toString());
        File dir = outbox();
        File tmp = new File(dir, name + ".tmp");
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            out.write(text.getBytes(StandardCharsets.UTF_8));
        }
        tmp.renameTo(new File(dir, name + ".txt"));
        prune(dir);
    }

    private static void prune(File dir) {
        File[] files = dir.listFiles((d, n) -> n.endsWith(".txt"));
        if (files == null || files.length <= MAX_OUTBOX) return;
        Arrays.sort(files, (a, b) -> a.getName().compareTo(b.getName()));
        for (int i = 0; i < files.length - MAX_OUTBOX; i++) files[i].delete();
    }

    private static String stack(Throwable error) {
        StringWriter writer = new StringWriter();
        error.printStackTrace(new PrintWriter(writer));
        return clip(writer.toString(), 12_000);
    }

    private static String eventsText() {
        synchronized (events) {
            if (events.isEmpty()) return "";
            StringBuilder sb = new StringBuilder();
            for (String line : events) sb.append(line).append('\n');
            return sb.toString();
        }
    }

    /**
     * 本程式（同一個使用者身分，含上一次已經結束的程序）最近的警告以上系統記錄。
     * 在背景執行緒、最多等 4 秒；上次閃退／被關掉的原因（例如 Fatal signal、AndroidRuntime）通常在這裡。
     */
    private static String logcat() {
        Process process = null;
        try {
            process = new ProcessBuilder("logcat", "-d", "-v", "threadtime", "-t", String.valueOf(LOGCAT_LINES), "*:W").redirectErrorStream(true).start();
            final Process p = process;
            Thread killer = new Thread(() -> {
                try {
                    Thread.sleep(4000);
                    p.destroy();
                } catch (InterruptedException ignored) {
                }
            }, "problem-logcat-timeout");
            killer.setDaemon(true);
            killer.start();
            StringBuilder sb = new StringBuilder();
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null && sb.length() < 120_000) sb.append(line).append('\n');
            }
            killer.interrupt();
            return sb.length() == 0 ? "(空)\n" : sb.toString();
        } catch (Throwable e) {
            return "(讀不到：" + e + ")\n";
        } finally {
            if (process != null) process.destroy();
        }
    }

    private static boolean anyVerbose() {
        JsonObject c = control;
        if (c == null || !c.has("verbose")) return false;
        try {
            for (Map.Entry<String, JsonElement> e : c.getAsJsonObject("verbose").entrySet()) {
                if (active(c.getAsJsonObject("verbose"), e.getKey())) return true;
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    /** control.json：{"verbose": {"E104": "2027-01-10", "*": "2026-12-25"}}，值是到期日（含當天）。 */
    private static boolean active(JsonObject map, String code) {
        if (map == null || !map.has(code)) return false;
        try {
            String until = map.get(code).getAsString();
            String today = new SimpleDateFormat("yyyy-MM-dd", Locale.US).format(new Date());
            return until.compareTo(today) >= 0;
        } catch (Throwable e) {
            return false;
        }
    }

    private static String pageName() {
        try {
            Activity activity = App.activity();
            return activity == null ? "(background)" : activity.getClass().getSimpleName();
        } catch (Throwable e) {
            return "";
        }
    }

    /** 每份記錄的唯一識別（同一秒、同一代碼的兩個問題不會互蓋；重送時沿用檔名）。 */
    private static String uid() {
        return Integer.toHexString(0x10000 | new java.util.Random().nextInt(0x10000)).substring(1);
    }

    static String stamp(long time) {
        return new SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z", Locale.US).format(new Date(time));
    }

    private static String clip(String text, int max) {
        if (text == null) return "null";
        return text.length() > max ? text.substring(0, max) + "…" : text;
    }

    /** 去掉密碼、權杖、cookie 一類的值（雲盤帳號、站點金鑰不能跟著上傳）。 */
    static String scrub(String text) {
        if (text == null) return "";
        String out = SECRET.matcher(text).replaceAll("$1***");
        out = USERINFO.matcher(out).replaceAll("$1***@");
        return BEARER.matcher(out).replaceAll("$1 ***");
    }
}
