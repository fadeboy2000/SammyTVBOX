package com.fongmi.android.tv.api.source;

import android.os.Looper;

import com.fongmi.android.tv.App;

import java.io.File;
import java.io.FileOutputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/**
 * 站點程式在「自己開的背景執行緒」裡出錯時，不讓整個 App 跟著關掉（Mina 2026-12-15：
 * 自主測試跑一晚後電視停在「出現異常」畫面，原因是某倉口的爬蟲 jar 在自己的執行緒池裡呼叫
 * 沒載入的原生函式 MyCrypto.extDe → UnsatisfiedLinkError）。
 *
 * <p>這種錯誤發生在站點自己建的執行緒，我們的 try/catch 包不到，只能在全域的
 * 「未攔截錯誤處理器」這一層攔：不是主執行緒、而且呼叫堆疊裡有「App 本身沒有、從站點 jar 載入」
 * 的類別 ⇒ 認定是站點的錯，記錄下來、讓那條執行緒結束，App 照常運作。當時正在跑的站點各記一次
 * （跟程式被關掉一樣用 {@link SpiderGuard} 計次，累積到就自動略過）。</p>
 *
 * <p>自主測試進行中（沒人看著）如果還是有攔不到的錯誤：不顯示「出現異常」畫面，直接結束程式，
 * 讓看門狗鬧鐘把測試叫回來接著測；錯誤內容寫到 filesDir/last_crash.txt。不然測試接著跑完後，
 * 那個錯誤畫面會一直留在電視上。</p>
 */
public final class SpiderCrashGuard implements Thread.UncaughtExceptionHandler {

    private static final String FILE = "last_crash.txt";
    private static final Set<String> APP_CLASS = new HashSet<>();
    private static final Set<String> FOREIGN_CLASS = new HashSet<>();
    private static volatile int swallowed;

    private final Thread.UncaughtExceptionHandler next;

    private SpiderCrashGuard(Thread.UncaughtExceptionHandler next) {
        this.next = next;
    }

    /** 在 App.onCreate 呼叫（CustomActivityOnCrash 已先裝好，這裡包在它外面）。 */
    public static void install() {
        Thread.UncaughtExceptionHandler current = Thread.getDefaultUncaughtExceptionHandler();
        if (current instanceof SpiderCrashGuard) return;
        Thread.setDefaultUncaughtExceptionHandler(new SpiderCrashGuard(current));
    }

    /** 這次開 App 以來攔下幾次站點錯誤。 */
    public static int swallowed() {
        return swallowed;
    }

    @Override
    public void uncaughtException(Thread thread, Throwable error) {
        try {
            boolean main = thread == Looper.getMainLooper().getThread();
            // 2026-12-20（b116 閃退）：執行緒開太多、系統不給開新的（pthread_create 失敗）。
            // 常發生在背景執行緒池補人手時；不是主執行緒就只結束這條，記下分組、放掉閒置站點，App 照常運作。
            // 主執行緒碰到則照常閃退，但先記下分組，閃退畫面會附上。
            if (com.fongmi.android.tv.utils.ThreadWatch.isThreadLimit(error)) {
                com.fongmi.android.tv.utils.ThreadWatch.dump("pthread_create failed on " + thread.getName());
                if (!main) {
                    swallowed++;
                    log("thread limit on " + thread.getName(), error);
                    com.fongmi.android.tv.utils.problem.ProblemLog.reportText(com.fongmi.android.tv.utils.problem.ErrorCode.THREAD_LIMIT,
                            com.fongmi.android.tv.utils.ThreadWatch.summary(), "thread", thread.getName(), "error", String.valueOf(error.getMessage()));
                    try {
                        com.fongmi.android.tv.api.loader.BaseLoader.get().trim(true);
                    } catch (Throwable ignored) {
                    }
                    return;
                }
            }
            if (!main && fromSpider(error)) {
                swallowed++;
                log("swallowed spider error on " + thread.getName(), error);
                com.fongmi.android.tv.utils.problem.ProblemLog.report(com.fongmi.android.tv.utils.problem.ErrorCode.SPIDER_ERROR, error, "thread", thread.getName(), "kind", error.getClass().getSimpleName());
                SpiderGuard.onSpiderError();
                return; // 只結束這條執行緒；執行緒池會自己補新的
            }
            if (SelfTest.isRunning()) {
                log("crash during self-test on " + thread.getName(), error);
                android.os.Process.killProcess(android.os.Process.myPid());
                System.exit(10);
                return;
            }
        } catch (Throwable ignored) {
        }
        // 2026-12-20：真的要閃退了 ⇒ 先記下來。閃退若發生在待機或背景，系統不顯示錯誤畫面、程式就直接不見了
        // （CaocConfig BACKGROUND_MODE_SILENT），下次開啟時由 MemoryWatch 顯示這份紀錄。
        com.fongmi.android.tv.utils.MemoryWatch.onFatal(thread, error);
        if (next != null) next.uncaughtException(thread, error);
    }

    /** 錯誤（含 cause）的堆疊裡有任何一個類別不是 App 自己的（＝從站點 jar 動態載入）。 */
    static boolean fromSpider(Throwable error) {
        int depth = 0;
        for (Throwable t = error; t != null && depth < 8; t = t.getCause(), depth++) {
            for (StackTraceElement e : t.getStackTrace()) {
                if (isForeign(e.getClassName())) return true;
            }
        }
        return false;
    }

    private static boolean isForeign(String name) {
        if (name == null || name.isEmpty()) return false;
        if (name.startsWith("java.") || name.startsWith("javax.") || name.startsWith("android.") || name.startsWith("androidx.") || name.startsWith("dalvik.") || name.startsWith("kotlin.") || name.startsWith("libcore.") || name.startsWith("sun.") || name.startsWith("com.android.") || name.startsWith("jdk.")) return false;
        synchronized (APP_CLASS) {
            if (APP_CLASS.contains(name)) return false;
            if (FOREIGN_CLASS.contains(name)) return true;
        }
        boolean foreign;
        try {
            Class.forName(name, false, SpiderCrashGuard.class.getClassLoader());
            foreign = false;
        } catch (Throwable e) {
            foreign = true;
        }
        synchronized (APP_CLASS) {
            (foreign ? FOREIGN_CLASS : APP_CLASS).add(name);
        }
        return foreign;
    }

    private static void log(String title, Throwable error) {
        try {
            StringWriter writer = new StringWriter();
            error.printStackTrace(new PrintWriter(writer));
            String time = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(new Date());
            String text = time + " " + title + "\n" + writer + "\n";
            File file = new File(App.get().getFilesDir(), FILE);
            boolean append = file.exists() && file.length() < 64 * 1024;
            try (FileOutputStream out = new FileOutputStream(file, append)) {
                out.write(text.getBytes(StandardCharsets.UTF_8));
            }
        } catch (Throwable ignored) {
        }
    }
}
