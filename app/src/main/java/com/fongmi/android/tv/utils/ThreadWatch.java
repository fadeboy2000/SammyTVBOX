package com.fongmi.android.tv.utils;

import com.fongmi.android.tv.App;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.FileReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 執行緒數量看守（2026-12-20，Mina：b116 在小米盒子上閃退
 * 「OutOfMemoryError: pthread_create (1040KB stack) failed」）。
 *
 * <p>這個錯誤不是記憶體真的用完，而是整個程式開的執行緒太多、系統不給再開新的。
 * 站點程式（jar／JS／Python）常常自己開執行緒，數量我們管不到，所以這裡做三件事：</p>
 * <ul>
 *   <li>{@link #count()}：讀 /proc/self/status 的真實執行緒數（Thread.activeCount 只算同一組，會少算）。</li>
 *   <li>{@link #dump(String)}：把目前所有執行緒依名字分組計數，寫到 filesDir/threads.txt，
 *       下次閃退畫面會附上，才知道是誰開了一堆執行緒。</li>
 *   <li>{@link #isThreadLimit(Throwable)}：認出「開不了新執行緒」這種錯誤。</li>
 * </ul>
 */
public final class ThreadWatch {

    private static final String FILE = "threads.txt";
    /** 超過這個數就當成吃緊：先放掉閒置站點，並記錄一次分組。 */
    public static final int HIGH = 300;
    /** 閃退畫面只附這段時間內寫的紀錄。 */
    private static final long FRESH = 5 * 60 * 1000L;

    private ThreadWatch() {
    }

    /** 目前程式的執行緒數；讀不到時退回 Thread.activeCount()。 */
    public static int count() {
        try (BufferedReader reader = new BufferedReader(new FileReader("/proc/self/status"))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.startsWith("Threads:")) return Integer.parseInt(line.substring(8).trim());
            }
        } catch (Throwable ignored) {
        }
        return Thread.activeCount();
    }

    /** 「開不了新執行緒」：OutOfMemoryError 且訊息含 pthread_create。 */
    public static boolean isThreadLimit(Throwable error) {
        for (Throwable t = error; t != null; t = t.getCause()) {
            if (t instanceof OutOfMemoryError && t.getMessage() != null && t.getMessage().contains("pthread_create")) return true;
        }
        return false;
    }

    /** 依名字分組（去掉結尾數字），多的排前面，最多 20 組。 */
    public static String summary() {
        Map<String, Integer> groups = new HashMap<>();
        int java = 0;
        try {
            for (Thread thread : Thread.getAllStackTraces().keySet()) {
                java++;
                String name = thread.getName() == null ? "?" : thread.getName().replaceAll("[-_#\\s]*\\d+$", "").replaceAll("\\d+", "#");
                Integer n = groups.get(name);
                groups.put(name, n == null ? 1 : n + 1);
            }
        } catch (Throwable ignored) {
        }
        List<Map.Entry<String, Integer>> list = new ArrayList<>(groups.entrySet());
        list.sort((a, b) -> b.getValue() - a.getValue());
        StringBuilder sb = new StringBuilder();
        sb.append("Threads: ").append(count()).append(" (java ").append(java).append(")\n");
        for (int i = 0; i < list.size() && i < 20; i++) sb.append("  ").append(list.get(i).getValue()).append(" × ").append(list.get(i).getKey()).append('\n');
        return sb.toString();
    }

    /** 寫一次分組紀錄（覆蓋舊的）。 */
    public static void dump(String reason) {
        try {
            String time = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(new Date());
            String text = time + " " + reason + "\n" + summary();
            try (FileOutputStream out = new FileOutputStream(new File(App.get().getFilesDir(), FILE), false)) {
                out.write(text.getBytes(StandardCharsets.UTF_8));
            }
        } catch (Throwable ignored) {
        }
    }

    /** 閃退畫面用：最近 5 分鐘內有紀錄就回傳內容，否則空字串。 */
    public static String recent() {
        try {
            File file = new File(App.get().getFilesDir(), FILE);
            if (!file.exists() || System.currentTimeMillis() - file.lastModified() > FRESH) return "";
            return new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
        } catch (Throwable e) {
            return "";
        }
    }
}
