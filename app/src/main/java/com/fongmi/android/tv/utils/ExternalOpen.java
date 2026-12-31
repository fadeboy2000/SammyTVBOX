package com.fongmi.android.tv.utils;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.text.TextUtils;

import androidx.fragment.app.FragmentActivity;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.R;
import com.fongmi.android.tv.api.SiteApi;
import com.fongmi.android.tv.api.config.LiveConfig;
import com.fongmi.android.tv.bean.Config;
import com.fongmi.android.tv.impl.Callback;
import com.fongmi.android.tv.ui.activity.HomeActivity;
import com.fongmi.android.tv.ui.activity.LiveActivity;
import com.fongmi.android.tv.ui.activity.OpenActivity;
import com.fongmi.android.tv.ui.activity.VideoActivity;

import java.util.Locale;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;

/**
 * 從別的 App「分享」或「開啟方式」送影片進來（2026-12-30，issue 13）。電視版與手機版共用。
 *
 * <ul>
 *   <li>播放頁已經開著就換片，不再多疊一頁；沒開著才新開，原本停在搜尋、詳情、紀錄的位置不變。</li>
 *   <li>首頁已經在的時候系統又多開一個首頁（目前最上面是播放頁就會這樣）：把內容轉交給 {@link OpenActivity}，
 *       多出來的首頁立刻收掉。</li>
 *   <li>「開啟方式」給的網路影片直接播；本機檔案維持原來的權限與檔案流程；.m3u 頻道清單當直播載入
 *       （.m3u8 是影片，不是清單）。看不懂的內容要說明原因，不能沒反應。</li>
 *   <li>連續送好幾個時只開最後一個；同一個內容只處理一次（畫面重建、設定載入完成都不會再開一次）。</li>
 * </ul>
 */
public final class ExternalOpen {

    private static final String EXTRA_DONE = "external_open_done";
    private static final String TEXT = "text/plain";
    /** 整段就是一個網址（rtmp、rtsp、smb 這些 Sniffer 不認得的也算）。 */
    private static final Pattern ADDRESS = Pattern.compile("[A-Za-z][A-Za-z0-9+.-]*:\\S+");
    private static final AtomicInteger latest = new AtomicInteger();

    private ExternalOpen() {
    }

    /** 是不是別的 App 送來的內容（而且還沒處理過）。 */
    public static boolean isPending(Intent intent) {
        if (intent == null || intent.getBooleanExtra(EXTRA_DONE, false)) return false;
        return Intent.ACTION_SEND.equals(intent.getAction()) || Intent.ACTION_VIEW.equals(intent.getAction());
    }

    /**
     * 首頁剛建立時呼叫：已經有另一個首頁在，就把內容轉交出去。
     *
     * @return true = 已轉交，這個多出來的首頁應該立刻結束
     */
    public static boolean handOver(Activity home) {
        Intent source = home.getIntent();
        if (!isPending(source) || OpenPages.count(HomeActivity.class, home) == 0) return false;
        Intent intent = new Intent(source).setClass(home, OpenActivity.class);
        intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | (source.getFlags() & Intent.FLAG_GRANT_READ_URI_PERMISSION));
        home.startActivity(intent);
        return true;
    }

    public static void handle(FragmentActivity activity, Intent intent) {
        handle(activity, intent, () -> {
        });
    }

    /** @param done 已經開好、開不了、或被更新的內容取代時呼叫一次 */
    public static void handle(FragmentActivity activity, Intent intent, Runnable done) {
        if (!isPending(intent)) {
            done.run();
            return;
        }
        intent.putExtra(EXTRA_DONE, true);
        int id = latest.incrementAndGet();
        if (Intent.ACTION_SEND.equals(intent.getAction())) send(activity, intent, id, done);
        else view(activity, intent, id, done);
    }

    private static void send(FragmentActivity activity, Intent intent, int id, Runnable done) {
        String text = intent.getStringExtra(Intent.EXTRA_TEXT);
        if (TextUtils.isEmpty(text) || text.trim().isEmpty()) {
            fail(done);
            return;
        }
        text = text.trim();
        Uri uri = UrlUtil.uri(text);
        if (FileChooser.isFileSource(uri)) {
            file(activity, uri, false, id, done);
            return;
        }
        String url = Sniffer.getUrl(text);
        // 只有一般文字、找不到任何網址：說明原因，不要開一個永遠放不出來的播放頁
        if (url.equals(text) && !ADDRESS.matcher(text).matches() && !text.contains("$") && !text.startsWith("{")) fail(done);
        else play(activity, url, url, id, done);
    }

    private static void view(FragmentActivity activity, Intent intent, int id, Runnable done) {
        Uri uri = intent.getData();
        if (uri == null || TextUtils.isEmpty(uri.getScheme())) {
            fail(done);
            return;
        }
        boolean channels = TEXT.equals(intent.getType()) || UrlUtil.path(uri).toLowerCase(Locale.ROOT).endsWith(".m3u");
        if (FileChooser.isFileSource(uri)) PermissionUtil.requestFile(activity, granted -> file(activity, uri, channels, id, done));
        else if (channels) live(activity, uri.toString(), id, done);
        else play(activity, uri.toString(), uri.toString(), id, done);
    }

    private static void file(FragmentActivity activity, Uri uri, boolean channels, int id, Runnable done) {
        FileChooser.getFileUriOrNull(uri, file -> {
            // 讀不到檔案時 FileChooser 已經顯示原因
            if (file == null) done.run();
            else if (channels) live(activity, UrlUtil.toLocalUrl(file), id, done);
            else play(activity, file.toString(), FileUtil.getDisplayName(file), id, done);
        });
    }

    private static void play(Activity activity, String url, String name, int id, Runnable done) {
        if (current(activity, id)) {
            Intent intent = new Intent(activity, VideoActivity.class);
            intent.putExtra("key", SiteApi.PUSH);
            intent.putExtra("id", url);
            intent.putExtra("name", name);
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            if (OpenPages.count(VideoActivity.class, null) > 0) intent.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            activity.startActivity(intent);
        }
        done.run();
    }

    private static void live(Activity activity, String url, int id, Runnable done) {
        LiveConfig.load(Config.find(url, 1), new Callback() {
            @Override
            public void success() {
                if (current(activity, id)) LiveActivity.start(activity);
                done.run();
            }

            @Override
            public void error(String msg) {
                Notify.show(TextUtils.isEmpty(msg) ? ResUtil.getString(R.string.open_live_failed) : msg);
                done.run();
            }
        });
    }

    private static boolean current(Activity activity, int id) {
        return id == latest.get() && !activity.isFinishing() && !activity.isDestroyed();
    }

    private static void fail(Runnable done) {
        App.post(() -> Notify.show(R.string.open_nothing));
        done.run();
    }
}
