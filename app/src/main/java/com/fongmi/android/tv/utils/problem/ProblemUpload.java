package com.fongmi.android.tv.utils.problem;

import android.util.Base64;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.BuildConfig;
import com.github.catvod.net.OkHttp;
import com.github.catvod.utils.Prefers;
import com.google.gson.JsonObject;

import java.io.File;
import java.net.ProxySelector;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import okhttp3.Authenticator;
import okhttp3.Dns;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

/**
 * 把 {@link ProblemLog} 的記錄上傳到集中的私人 GitHub 倉庫（預設 fadeboy2000/sammytvbox-logs 的 inbox/）。
 *
 * <ul>
 *   <li>何時傳：開啟後 1 分鐘、有新問題後 20 秒、之後每 3 小時；只在主程序傳。一次最多 10 份。</li>
 *   <li>傳成功才刪掉盒子裡的檔；沒網路或失敗就留著下次再傳（最多 30 份，舊的先丟）。</li>
 *   <li>同時每 6 小時讀一次倉庫的 control.json（要追查哪些代碼的詳細記錄）。</li>
 *   <li>上傳金鑰由編譯時的 GitHub secret LOG_UPLOAD_TOKEN 帶入（只限那個私人倉庫的寫入權限）；
 *       沒設定的版本不上傳，記錄只留在盒子裡。</li>
 *   <li>連線不走倉口設定的代理／自訂 DNS／攔截器（同 update/UpdateHttp 的理由）。</li>
 * </ul>
 */
public final class ProblemUpload {

    private static final String API = "https://api.github.com/repos/";
    private static final long START_DELAY = 60_000L;
    private static final long SOON_DELAY = 20_000L;
    private static final long PERIOD = 3 * 60 * 60 * 1000L;
    private static final long CONTROL_EVERY = 6 * 60 * 60 * 1000L;
    private static final int MAX_PER_RUN = 10;
    private static final String KEY_CONTROL_AT = "problem_control_at";
    private static final MediaType JSON = MediaType.parse("application/json; charset=utf-8");

    private static final AtomicBoolean scheduled = new AtomicBoolean();
    private static final Runnable periodic = ProblemUpload::periodic;
    private static volatile OkHttpClient client;
    private static Boolean main;

    private ProblemUpload() {
    }

    /** App.onCreate 呼叫。 */
    public static void start() {
        if (!isMainProcess()) return;
        hello();
        App.post(periodic, START_DELAY);
    }

    /** 每個新版本第一次開啟傳一份 E000 報到：Mina 裝好新版後，到記錄倉庫看得到就代表上傳正常。 */
    private static void hello() {
        if (!enabled()) return;
        int code = BuildConfig.VERSION_CODE;
        if (Prefers.getInt("problem_hello", 0) == code) return;
        Prefers.put("problem_hello", code);
        ProblemLog.report(ErrorCode.HELLO, null, "kind", "hello");
    }

    /** 有新問題：20 秒後傳（這段時間內的多個問題一起傳）。 */
    static void soon() {
        if (!enabled() || !isMainProcess()) return;
        if (!scheduled.compareAndSet(false, true)) return;
        App.post(() -> {
            scheduled.set(false);
            post(ProblemUpload::run);
        }, SOON_DELAY);
    }

    private static void periodic() {
        App.removeCallbacks(periodic);
        App.post(periodic, PERIOD);
        post(ProblemUpload::run);
    }

    static boolean enabled() {
        return !token().isEmpty() && !repo().isEmpty() && !isEmulator();
    }

    /** CI 的模擬器每次編譯都會開 App、被強制停止，不上傳，免得記錄倉庫塞滿測試記錄。 */
    private static boolean isEmulator() {
        String fp = android.os.Build.FINGERPRINT == null ? "" : android.os.Build.FINGERPRINT;
        String model = android.os.Build.MODEL == null ? "" : android.os.Build.MODEL;
        return fp.startsWith("generic") || fp.contains("emulator") || model.startsWith("sdk_gphone") || model.contains("Emulator") || model.contains("Android SDK built for");
    }

    /**
     * 上傳用自己的執行緒（b127 複審：以前和寫記錄共用一條，網路卡住時記錄會在佇列堆積）。
     * 檔案寫入是「暫存檔 → 改名」，這裡只讀 .txt，不會讀到寫一半的檔。
     */
    private static final java.util.concurrent.ExecutorService uploader = java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
        Thread thread = new Thread(r, "problem-upload");
        thread.setPriority(Thread.MIN_PRIORITY);
        thread.setDaemon(true);
        return thread;
    });

    private static void post(Runnable task) {
        try {
            uploader.execute(task);
        } catch (Throwable ignored) {
        }
    }

    private static final int DONE = 0;
    private static final int RETRY = 1;
    private static final int REJECTED = 2;
    private static final String FAILED = "failed";

    private static void run() {
        if (!enabled()) return;
        try {
            refreshControl();
            // 彙總會改設定裡的計數，交給寫記錄那條執行緒做
            ProblemLog.post(() -> ProblemLog.flushDigest(false));
            File[] files = ProblemLog.outbox().listFiles((d, n) -> n.endsWith(".txt"));
            if (files == null || files.length == 0) return;
            Arrays.sort(files, (a, b) -> a.getName().compareTo(b.getName()));
            int sent = 0;
            for (File file : files) {
                if (sent >= MAX_PER_RUN) break;
                int result = upload(file);
                if (result == RETRY) break;
                if (result == DONE) file.delete();
                else quarantine(file);
                sent++;
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * @return {@link #DONE} 遠端已有這份（新建成功，或同名檔內容相同）；{@link #RETRY} 網路／伺服器／金鑰問題，
     * 留著下次再傳並停止這一輪；{@link #REJECTED} 這份檔本身被拒（例如驗證錯誤），移到 failed/ 不擋後面的檔。
     */
    private static int upload(File file) {
        try {
            byte[] bytes = Files.readAllBytes(file.toPath());
            String name = file.getName();
            String month = name.length() >= 6 ? name.substring(0, 4) + "-" + name.substring(4, 6) : "misc";
            String base = name.substring(0, name.length() - 4);
            // 新檔名在寫入時就帶版本（-bNNN），補傳時不會因為換了版本變成另一個路徑；舊檔名才補上目前版本
            String build = base.matches(".*-b\\d+$") ? "" : "-" + BuildConfig.VERSION_NAME;
            String path = "inbox/" + month + "/" + base + build + "-" + ProblemLog.deviceTag() + ".txt";
            JsonObject body = new JsonObject();
            body.addProperty("message", base + " " + BuildConfig.VERSION_NAME + " " + ProblemLog.deviceTag());
            body.addProperty("content", Base64.encodeToString(bytes, Base64.NO_WRAP));
            Request request = request(path).put(RequestBody.create(body.toString(), JSON)).build();
            int code;
            try (Response response = client().newCall(request).execute()) {
                code = response.code();
            }
            if (code == 201 || code == 200) return DONE;
            // 422 可能是「同名檔已存在」（上次其實傳成功了），也可能是內容被拒：確認遠端內容相同才算完成
            if (code == 422) return sameRemote(path, bytes) ? DONE : REJECTED;
            if (code == 400 || code == 409 || code == 413) return REJECTED;
            return RETRY;
        } catch (Throwable e) {
            return RETRY;
        }
    }

    private static boolean sameRemote(String path, byte[] bytes) {
        try (Response response = client().newCall(request(path).header("Accept", "application/vnd.github.raw+json").get().build()).execute()) {
            return response.code() == 200 && java.util.Arrays.equals(response.body().bytes(), bytes);
        } catch (Throwable e) {
            return false;
        }
    }

    /** 被拒的檔移到 outbox/failed（最多留 10 份），不再重試，也不擋住後面的檔。 */
    private static void quarantine(File file) {
        try {
            File dir = new File(file.getParentFile(), FAILED);
            if (!dir.exists()) dir.mkdirs();
            if (!file.renameTo(new File(dir, file.getName()))) file.delete();
            File[] old = dir.listFiles();
            if (old != null && old.length > 10) {
                Arrays.sort(old, (a, b) -> a.getName().compareTo(b.getName()));
                for (int i = 0; i < old.length - 10; i++) old[i].delete();
            }
        } catch (Throwable ignored) {
        }
    }

    private static void refreshControl() {
        long last = Prefers.getLong(KEY_CONTROL_AT, 0);
        long now = System.currentTimeMillis();
        if (now - last >= 0 && now - last < CONTROL_EVERY) return;
        try (Response response = client().newCall(request("control.json").header("Accept", "application/vnd.github.raw+json").get().build()).execute()) {
            if (response.code() == 200 && response.body() != null) ProblemLog.setControl(response.body().string());
            else if (response.code() == 404) ProblemLog.setControl("{}");
            else return;
            Prefers.put(KEY_CONTROL_AT, now);
        } catch (Throwable ignored) {
        }
    }

    private static Request.Builder request(String path) {
        return new Request.Builder().url(API + repo() + "/contents/" + path)
                .header("Authorization", "Bearer " + token())
                .header("Accept", "application/vnd.github+json")
                .header("X-GitHub-Api-Version", "2022-11-28")
                .header("User-Agent", "SammyTV-problem-log");
    }

    private static OkHttpClient client() {
        if (client == null) {
            synchronized (ProblemUpload.class) {
                if (client == null) {
                    OkHttpClient.Builder builder = OkHttp.client().newBuilder();
                    builder.interceptors().clear();
                    builder.networkInterceptors().clear();
                    ProxySelector system = ProxySelector.getDefault();
                    if (system != null) builder.proxySelector(system);
                    client = builder.dns(Dns.SYSTEM).proxyAuthenticator(Authenticator.NONE).authenticator(Authenticator.NONE)
                            .connectTimeout(15, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS).writeTimeout(20, TimeUnit.SECONDS)
                            .callTimeout(40, TimeUnit.SECONDS).build();
                }
            }
        }
        return client;
    }

    private static String repo() {
        return BuildConfig.LOG_REPO == null ? "" : BuildConfig.LOG_REPO;
    }

    private static volatile String token;

    /** 編譯時把金鑰做簡單的位元遮罩後放進 BuildConfig.LOG_KEY（避免被直接用文字搜尋找到）。 */
    private static String token() {
        if (token != null) return token;
        String hex = keySource();
        byte[] mask = "sammytv-problem-log".getBytes(StandardCharsets.US_ASCII);
        byte[] out = new byte[hex.length() / 2];
        try {
            for (int i = 0; i < out.length; i++) out[i] = (byte) (Integer.parseInt(hex.substring(i * 2, i * 2 + 2), 16) ^ mask[i % mask.length]);
            token = new String(out, StandardCharsets.US_ASCII);
        } catch (Throwable e) {
            token = "";
        }
        return token;
    }

    private static String keySource() {
        return BuildConfig.LOG_KEY == null ? "" : BuildConfig.LOG_KEY;
    }

    /** CrashActivity 在另一個程序（:error_activity），那邊不上傳，避免兩邊同時傳同一份。 */
    static boolean isMainProcess() {
        if (main != null) return main;
        try {
            String name = new String(Files.readAllBytes(new File("/proc/self/cmdline").toPath()), StandardCharsets.UTF_8).trim();
            int zero = name.indexOf('\0');
            if (zero >= 0) name = name.substring(0, zero);
            main = name.isEmpty() || name.equals(App.get().getPackageName());
        } catch (Throwable e) {
            main = true;
        }
        return main;
    }
}
