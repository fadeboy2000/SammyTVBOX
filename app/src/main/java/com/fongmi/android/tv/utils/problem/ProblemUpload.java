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
            ProblemLog.post(ProblemUpload::run);
        }, SOON_DELAY);
    }

    private static void periodic() {
        App.removeCallbacks(periodic);
        App.post(periodic, PERIOD);
        ProblemLog.post(ProblemUpload::run);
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

    /** 在 problem-log 執行緒上執行（與寫記錄同一條，不會同時讀寫同一個檔）。 */
    private static void run() {
        if (!enabled()) return;
        try {
            refreshControl();
            ProblemLog.flushDigest(false);
            File[] files = ProblemLog.outbox().listFiles((d, n) -> n.endsWith(".txt"));
            if (files == null || files.length == 0) return;
            Arrays.sort(files, (a, b) -> a.getName().compareTo(b.getName()));
            int sent = 0;
            for (File file : files) {
                if (sent >= MAX_PER_RUN) break;
                if (!upload(file)) break;
                file.delete();
                sent++;
            }
        } catch (Throwable ignored) {
        }
    }

    private static boolean upload(File file) {
        try {
            byte[] bytes = Files.readAllBytes(file.toPath());
            String name = file.getName();
            String month = name.length() >= 6 ? name.substring(0, 4) + "-" + name.substring(4, 6) : "misc";
            String base = name.substring(0, name.length() - 4);
            String path = "inbox/" + month + "/" + base + "-" + BuildConfig.VERSION_NAME + "-" + ProblemLog.deviceTag() + ".txt";
            JsonObject body = new JsonObject();
            body.addProperty("message", base + " " + BuildConfig.VERSION_NAME + " " + ProblemLog.deviceTag());
            body.addProperty("content", Base64.encodeToString(bytes, Base64.NO_WRAP));
            Request request = request(path).put(RequestBody.create(body.toString(), JSON)).build();
            try (Response response = client().newCall(request).execute()) {
                // 201 新建；422 同名檔已存在（上次其實傳成功了）：都算完成
                return response.code() == 201 || response.code() == 200 || response.code() == 422;
            }
        } catch (Throwable e) {
            return false;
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
