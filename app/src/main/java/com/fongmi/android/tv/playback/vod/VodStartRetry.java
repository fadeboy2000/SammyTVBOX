package com.fongmi.android.tv.playback.vod;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.R;
import com.fongmi.android.tv.player.PlaybackFailure;
import com.fongmi.android.tv.utils.ResUtil;

/**
 * 起播失敗後的有限次重試（2026-12-30，issue 13：斷線或伺服器 503 恢復後，自動 0/8、按播放鍵也 0/8）。
 *
 * <ul>
 *   <li>只在換線路、換站點都走完、要顯示錯誤的那一刻才開始；只有「過一下可能就好」的失敗才重試
 *       （見 {@link PlaybackFailure}），影片不存在或格式不支援就直接顯示錯誤。</li>
 *   <li>最多 {@link #DELAYS} 這幾次，間隔越來越長；伺服器有給 Retry-After 就照它的，但最多等 {@link #MAX_DELAY}。</li>
 *   <li>重試時重新向站點要網址，不是只叫播放器繼續；看到畫面才算成功。</li>
 *   <li>換片、換集、換線路、換站點、離開頁面都會取消，舊的重試不會影響新的影片。</li>
 *   <li>用完之後按確定鍵或播放鍵仍可再試（{@link #retryNow}）。</li>
 * </ul>
 */
final class VodStartRetry {

    private static final long[] DELAYS = {5_000L, 15_000L, 30_000L};
    private static final long MAX_DELAY = 60_000L;

    private final VodPlaybackHost host;
    /** 重新要求目前選的這一集。 */
    private final Runnable request;
    private final Runnable task = this::run;

    private PlaybackFailure failure;
    /** 失敗當時的站點與影片：已經換成別的內容就不重試。 */
    private String target = "";
    private int count;
    private boolean running;
    private boolean failed;

    VodStartRetry(VodPlaybackHost host, Runnable request) {
        this.host = host;
        this.request = request;
    }

    /** 每次播放失敗都記下原因；null = 不是連線問題。 */
    void record(PlaybackFailure failure) {
        this.failure = failure;
        this.target = target();
    }

    /** 正在重試：再失敗就直接排下一次，不要再把所有站點找一遍。 */
    boolean isRunning() {
        return running;
    }

    void cancel() {
        App.removeCallbacks(task);
        failure = null;
        target = "";
        running = false;
        failed = false;
        count = 0;
    }

    /**
     * 換線路、換站點都走完了。
     *
     * @return true = 已排定重試（畫面顯示幾秒後再試）；false = 不重試，由呼叫的一方顯示最後的錯誤
     */
    boolean schedule(String msg, boolean hasEpisode) {
        running = false;
        failed = hasEpisode && target().equals(target);
        if (!failed || failure == null || !failure.recoverable() || count >= DELAYS.length || host.isHostFinishing()) return false;
        long delay = Math.min(MAX_DELAY, Math.max(DELAYS[count], failure.retryAfterMs()));
        count++;
        host.resetPlaybackForError(msg + "\n" + ResUtil.getString(R.string.play_start_retry, delay / 1000, count, DELAYS.length));
        App.post(task, delay);
        com.fongmi.android.tv.utils.problem.ProblemLog.event("start retry " + count + " in " + delay + "ms");
        return true;
    }

    /** 最後的錯誤要不要加上「按確定鍵再試」。 */
    String finalMessage(String msg) {
        return failed ? msg + "\n" + ResUtil.getString(R.string.play_start_retry_key) : msg;
    }

    /** 使用者按確定鍵／播放鍵：起播失敗停在錯誤畫面時，立刻重新要求。 */
    boolean canRetryNow() {
        return failed;
    }

    private void run() {
        if (host.isHostFinishing() || !target().equals(target)) return;
        running = true;
        failed = false;
        request.run();
    }

    private String target() {
        return host.getVodKey() + "|" + host.getVodId();
    }
}
