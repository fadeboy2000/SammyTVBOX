package com.fongmi.android.tv.utils;

import android.app.Activity;

import com.fongmi.android.tv.App;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.Date;
import java.util.Locale;

/**
 * 頁面生命週期與待機事件的流水帳（2026-12-21，Mina：按電源鍵後程式就沒了，小米盒子上別的 App 不會）。
 *
 * <p>每個事件（頁面建立／顯示／暫停／停止／結束、熄屏／亮屏、系統要求釋放記憶體、程式啟動）
 * 都記一行到 filesDir/life_trace.txt（最多 80 行，當場寫入），程式被關掉或醒來後沒回到本程式時，
 * 附在問題記錄裡上傳。看這份就知道是頁面被結束（finish）、被移到後面，還是整個程式被關掉。</p>
 */
public final class LifeTrace {

    private static final String FILE = "life_trace.txt";
    private static final int MAX = 80;
    private static final ArrayDeque<String> lines = new ArrayDeque<>();
    private static boolean loaded;

    private LifeTrace() {
    }

    public static void activity(Activity activity, String state) {
        if (activity == null) return;
        String extra = "";
        if ("destroyed".equals(state) || "paused".equals(state) || "stopped".equals(state)) {
            extra = (activity.isFinishing() ? " finishing" : "") + (activity.isChangingConfigurations() ? " config" : "") + (activity.isTaskRoot() ? " root" : "");
        }
        add(activity.getClass().getSimpleName() + " " + state + extra + " task=" + activity.getTaskId());
    }

    public static synchronized void add(String event) {
        try {
            load();
            String time = new SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US).format(new Date());
            lines.addLast(time + " [" + android.os.Process.myPid() + "] " + event);
            while (lines.size() > MAX) lines.removeFirst();
            StringBuilder sb = new StringBuilder();
            for (String line : lines) sb.append(line).append('\n');
            try (FileOutputStream out = new FileOutputStream(file(), false)) {
                out.write(sb.toString().getBytes(StandardCharsets.UTF_8));
            }
        } catch (Throwable ignored) {
        }
    }

    /** 目前的流水帳全文（含上一次程式的紀錄）。 */
    public static synchronized String text() {
        load();
        StringBuilder sb = new StringBuilder();
        for (String line : lines) sb.append(line).append('\n');
        return sb.toString();
    }

    private static File file() {
        return new File(App.get().getFilesDir(), FILE);
    }

    private static void load() {
        if (loaded) return;
        loaded = true;
        try {
            File file = file();
            if (!file.exists()) return;
            for (String line : new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8).split("\n")) {
                if (!line.isEmpty()) lines.addLast(line);
            }
            while (lines.size() > MAX) lines.removeFirst();
        } catch (Throwable ignored) {
        }
    }
}
