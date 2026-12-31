package com.fongmi.android.tv.playback.vod;

import androidx.media3.common.C;
import androidx.media3.common.MediaMetadata;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.R;
import com.fongmi.android.tv.api.config.VodConfig;
import com.fongmi.android.tv.api.source.Favorites;
import com.fongmi.android.tv.bean.Episode;
import com.fongmi.android.tv.bean.Flag;
import com.fongmi.android.tv.bean.History;
import com.fongmi.android.tv.bean.Keep;
import com.fongmi.android.tv.bean.Parse;
import com.fongmi.android.tv.bean.Result;
import com.fongmi.android.tv.bean.Vod;
import com.fongmi.android.tv.playback.PlaybackResult;
import com.fongmi.android.tv.setting.Setting;
import com.fongmi.android.tv.utils.ResUtil;

import java.util.Collections;
import java.util.List;

public class VodPlaybackController {

    private static final String PUSH_PREFIX = "push://";
    private static final String SEARCH_PREFIX = "msearch:";
    /**
     * 起播看门狗超时：发出线路请求后 15 秒仍未出首帧即判定该线路失败。
     *
     * <p>有些线路会永远停在缓冲态而不触发播放器错误事件，若只依赖 onError，
     * 老人就会面对一个一直转圈的播放页 —— 看门狗保证这种情况也会自动换线/换源。</p>
     *
     * <p>⚠ 2026-10-27：10 秒 → 15 秒。低端电视上「线路只是慢、并没有坏」很常见，
     * 10 秒会把这类线路误判成失败而白白换走，结果老人等得更久（换过去的源还要重新起播）。
     * 15 秒既能兜住真卡死的无限转圈，又给慢线路留足机会。</p>
     */
    private static final long START_TIMEOUT_MS = 15000L;
    /**
     * 起播換線路／換站點的時機（2026-12-19 合理化，Mina）：
     * <ul>
     *   <li>每 15 秒看一次：這 15 秒內收到的資料 &lt; 100KB ⇒ 視為「沒有資料」，換；</li>
     *   <li>≥ 100KB ⇒ 「慢但在動」，再等 15 秒；</li>
     *   <li>第二個 15 秒起要平均每秒 40KB 以上才繼續等（2026-12-24 反覆測試：同一個站點每秒只來 15KB，
     *       永遠放不出來，卻等滿 90 秒才換）；</li>
     *   <li>一直有資料但仍沒畫面：起播總共收到 &lt; 2MB 最多等 90 秒，≥ 2MB（明顯順暢）最多等 150 秒。</li>
     * </ul>
     * 播放器本身的起播逾時（{@code PlayerManager}）也改成同一套規則，不會再在有資料時 15 秒硬切。
     */
    private static final long TRANSFER_MIN_BYTES = 100 * 1024L;
    private static final long TRANSFER_MIN_RATE = 40 * 1024L;

    /** 這段時間收到的資料夠不夠多、值得繼續等。first = 起播後的第一段（連線、解析也算在內，標準放寬）。 */
    public static boolean worthWaiting(long bytes, long windowMs, boolean first) {
        return bytes >= (first ? TRANSFER_MIN_BYTES : TRANSFER_MIN_RATE * windowMs / 1000);
    }
    /** 有零星傳輸時的總上限。 */
    private static final long START_MAX_WAIT_MS = 90000L;
    /** 起播期間已收超過此量（順暢在傳）時的總上限。 */
    static final long FLOWING_BYTES = 2 * 1024 * 1024L;
    static final long START_MAX_WAIT_FLOWING_MS = 150000L;
    /**
     * 播放中斷線（已經看到畫面之後才出錯）：先在原線路原位置重新連線，不立刻換線路／站點。
     * 10 分鐘內最多重連 {@link #MAX_RECONNECTS} 次，超過才走換線路／換站點。
     */
    private static final int MAX_RECONNECTS = 2;
    private static final long RECONNECT_WINDOW_MS = 10 * 60 * 1000L;
    /** 播放位置連續停住幾秒算定格，見 {@link #onPlayTick}。 */
    private static final int FROZEN_TICKS = 12;
    private long frozenPosition = C.TIME_UNSET;
    private int frozenTicks;
    /** 看到畫面後又轉圈：每這麼多秒檢查一次有沒有在收資料；有在收也最多等 {@link #BUFFER_MAX_TICKS} 秒。 */
    private static final int BUFFER_TICKS = 20;
    private static final int BUFFER_MAX_TICKS = 100;
    private long bufferPosition = C.TIME_UNSET;
    private long bufferRxBytes;
    private int bufferTicks;
    private int reconnects;
    private long lostAt;
    private long reconnectWindowStart;
    /** 開播後重看畫質的時間點：自適應串流常常先從低畫質開始，一次 8 秒就判死會誤換。 */
    private static final long[] QUALITY_RECHECK_MS = {12000L, 20000L};
    private int qualityChecks;

    private final VodPlaybackHost host;
    private final VodDataSource dataSource;
    private final VodPlaybackState state;
    private final VodHistoryPolicy historyPolicy;
    private final VodFallbackPolicy fallbackPolicy;
    private final VodPreloader preloader;
    private final VodStartRetry startRetry;
    private History lastHistory;
    /** 本次线路请求的发出时刻（0 表示当前没有待统计的请求）；也是起播看门狗的守卫标记。 */
    private long playRequestTime;
    /** 起播看门狗任务：到点仍未出首帧就走 playbackError 同链路自动换线/换源。 */
    private final Runnable startWatchdog = this::onStartTimeout;
    /** 開播後檢查實際解析度（最低解析度設定）；等幾秒讓自適應串流升上去再看。 */
    private final Runnable qualityCheck = this::onQualityCheck;
    private final Runnable bufferCheck = this::onBufferCheck;
    private static final long QUALITY_CHECK_MS = 8000L;
    /** 看门狗上一次计时起点的 App 已收字节数（TrafficStats），用来判断「这 15 秒内有没有传输」。 */
    private long watchdogRxBytes;
    /** 本次起播请求发出时的已收字节数，用来算起播期间的下载速度（站点评分）。 */
    private long requestRxBytes;
    /**
     * 首帧是否已经出来过（本次起播是否真的成功）。
     *
     * <p>跨源搜索是异步的：结果回来时画面可能早已播起来（例如换线成功的回调先到）。
     * 没有这个标记，晚到的搜索结果会无条件把已经正常播放的片子换走 ——
     * 表现就是「明明在放，突然跳到另一个源从头开始」。</p>
     */
    private boolean started;

    /**
     * 「尝试代次」（R171）：每开始一次可能失败的尝试就 +1。
     *
     * <p><b>谁能改它</b>：{@link #requestDetail()}（详情请求）、{@link #armStartGuard()}（起播请求）、
     * {@link #selectFlag(Flag, boolean)}（换线路）、{@link #selectQuality(Result)}（换清晰度）、
     * {@link #playbackStarted()}（首帧成功 —— 它结束了上一次尝试，其后发生的错误属于新故障）。</p>
     *
     * <p><b>谁来读</b>：{@code VodFallbackPolicy#advance} 拿它替代原来的 1 秒去抖 ——
     * 同一代次只推进一格，旧代次的迟到回调丢弃。详见那里的注释。</p>
     *
     * <p>⛔ 只增不减，{@link #reset()} 也不清：代次是单调的，任何「清零」都会让
     * 已推进的记录变成「未来」，从而把后续推进全部挡死。</p>
     */
    private int attemptSeq;

    /** 当前尝试代次：见 {@link #attemptSeq}。 */
    public int attemptSeq() {
        return attemptSeq;
    }

    public VodPlaybackController(VodPlaybackHost host, VodDataSource dataSource, VodPlaybackState state) {
        this.host = host;
        this.dataSource = dataSource;
        this.state = state;
        this.historyPolicy = new VodHistoryPolicy();
        this.fallbackPolicy = new VodFallbackPolicy(this, state, host, dataSource);
        this.preloader = new VodPreloader(host, dataSource, state);
        this.startRetry = new VodStartRetry(host, this::requestAgain);
    }

    public void reset() {
        com.fongmi.android.tv.utils.MemoryWatch.setPlaying(null);
        App.removeCallbacks(qualityCheck);
        App.removeCallbacks(bufferCheck);
        playRequestTime = 0L;
        started = false;
        cancelStartWatchdog();
        startRetry.cancel();
        fallbackPolicy.cancelSearch();
        preloader.clear();
        state.reset();
    }

    /** 起播看门狗：每次发出线路请求都重新计时。 */
    private void armStartWatchdog() {
        App.removeCallbacks(startWatchdog);
        watchdogRxBytes = rxBytes();
        App.post(startWatchdog, START_TIMEOUT_MS);
    }

    private static long rxBytes() {
        long bytes = android.net.TrafficStats.getUidRxBytes(App.get().getApplicationInfo().uid);
        return bytes == android.net.TrafficStats.UNSUPPORTED ? -1L : bytes;
    }

    private void cancelStartWatchdog() {
        App.removeCallbacks(startWatchdog);
    }

    /** 畫質低於「最低解析度」：當成這條線路失敗，走同一條換線路／換站點鏈。 */
    private void onQualityCheck() {
        if (!started || host.isHostFinishing()) return;
        int[] size = host.getVideoSize();
        if (size == null || size[0] <= 0 || size[1] <= 0) return;
        if (com.fongmi.android.tv.api.source.MinQuality.meets(size[0], size[1])) return;
        // 自適應串流會先播低畫質再升上去：共看 3 次（8 秒、20 秒、40 秒）都不達標才換
        if (qualityChecks < QUALITY_RECHECK_MS.length) {
            App.post(qualityCheck, QUALITY_RECHECK_MS[qualityChecks++]);
            return;
        }
        startRetry.record(null);
        String need = com.fongmi.android.tv.api.source.MinQuality.getName();
        fail(ResUtil.getString(R.string.error_quality_low, need));
    }

    /** 看门狗到点：仍未出首帧（playRequestTime 未清零）按播放错误处理，走同一条换线/换源链路。 */
    private void onStartTimeout() {
        if (playRequestTime == 0L) return;
        // 規則見 TRANSFER_MIN_BYTES 上方說明
        long now = rxBytes();
        long elapsed = System.currentTimeMillis() - playRequestTime;
        boolean transferring = now >= 0 && watchdogRxBytes >= 0 && worthWaiting(now - watchdogRxBytes, START_TIMEOUT_MS, elapsed < START_TIMEOUT_MS * 3 / 2);
        boolean flowing = now >= 0 && requestRxBytes >= 0 && now - requestRxBytes >= FLOWING_BYTES;
        long cap = flowing ? START_MAX_WAIT_FLOWING_MS : START_MAX_WAIT_MS;
        if (transferring && elapsed < cap) {
            watchdogRxBytes = now;
            App.post(startWatchdog, START_TIMEOUT_MS);
            return;
        }
        recordLineFailure();
        startRetry.record(com.fongmi.android.tv.player.PlaybackFailure.TEMPORARY);
        // ⚠ 文案只描述「发生了什么」，不带「正在尝试…」这类过程性措辞 ——
        // 这条消息一路传到顺序链的终点才展示，那时已经不再尝试，写着「正在尝试」会自相矛盾。
        if (now < 0 || now - watchdogRxBytes < TRANSFER_MIN_BYTES) fail(ResUtil.getString(R.string.error_play_no_data, START_TIMEOUT_MS / 1000));
        else fail(ResUtil.getString(R.string.error_play_too_slow, elapsed / 1000));
    }

    /** 本次起播是否真的出过首帧（异步回调回来时用它判断「还要不要继续换」）。 */
    public boolean hasPlaybackStarted() {
        return started;
    }

    /**
     * 当前是否有一条线路正在起播、还没判出成败（看门狗正在计时）。
     *
     * <p>跨源搜索的结果会在起播途中陆续到达，此时换源等于把正在起播的线路掐掉 ——
     * 那是「播不起来」最隐蔽的一种成因：每次都差一点就被换走了。</p>
     */
    public boolean isPlayPending() {
        return playRequestTime != 0L;
    }

    /** 播放真正开始（首帧已出）：撤销起播看门狗，并重置「已试线路」——下一集若出问题，从全部线路重新顺序试。 */
    public void playbackStarted() {
        if (playRequestTime == 0L) return;
        startRetry.cancel();
        recordStartScore();
        playRequestTime = 0L;
        started = true;
        attemptSeq++;   // R171：这次尝试成功了；之后若再报错，是「播放中掉流」的新故障，必须能推进
        // 首帧已出，撤销起播看门狗
        cancelStartWatchdog();
        App.removeCallbacks(qualityCheck);
        qualityChecks = 0;
        // 關掉自動換線路時不檢查：沒有下一條可換，擋掉只會讓畫面停掉
        if (com.fongmi.android.tv.api.source.MinQuality.minHeight() > 0 && com.fongmi.android.tv.setting.Setting.isAutoFallback()) App.post(qualityCheck, QUALITY_CHECK_MS);
        state.clearTriedFlags();
    }

    /** 站点实际播放评分：记录起播耗时与期间的平均下载速度。 */
    private void recordStartScore() {
        long ms = Math.max(1L, System.currentTimeMillis() - playRequestTime);
        long now = rxBytes();
        long kbps = now >= 0 && requestRxBytes >= 0 ? (now - requestRxBytes) / 1024L * 1000L / ms : -1L;
        com.fongmi.android.tv.api.source.SiteScore.success(host.getVodKey(), ms, kbps);
        if (state.hasFlags()) Favorites.lineOk(host.getSite(), state.getFlag());
        com.fongmi.android.tv.utils.problem.ProblemLog.event("play ok site=" + host.getVodKey() + " ms=" + ms);
        // 記下正在播放的站點：播放中程式被關掉時，下次啟動知道是哪個站點（見 MemoryWatch）
        com.fongmi.android.tv.utils.MemoryWatch.setPlaying(host.getVodKey());
    }

    public void checkId() {
        String id = resolveVodId();
        if (id.isEmpty() || id.startsWith(SEARCH_PREFIX)) detailEmpty("");
        else if (!state.isDetailRequested(host.getVodKey(), id)) requestDetail();
    }

    private String resolveVodId() {
        String id = host.getVodId();
        if (!id.startsWith(PUSH_PREFIX)) return id;
        host.usePushId(id.substring(PUSH_PREFIX.length()));
        return host.getVodId();
    }

    public void requestDetail() {
        String key = host.getVodKey();
        String id = host.getVodId();
        startRetry.cancel();
        attemptSeq++;   // R171：空详情 / 详情异常都属于「这一次尝试失败」，见 VodFallbackPolicy#advance
        state.setDetailRequest(key, id);
        dataSource.detailContent(key, id);
    }

    public void onDetailResult(VodDetailResult detail) {
        if (detail == null || !detail.matches(host.getVodKey(), host.getVodId())) return;
        Result result = detail.result();
        // ⚠ 站源 msg 不再在这里无条件 Toast（见 {@link #detailEmpty}）：它作为「最后一次真实错误」
        // 交给回退链，只有真的走不动了才展示一次。成功加载时绝不该弹站源自己的文案。
        if (result.getList().isEmpty()) detailEmpty(result.getMsg());
        // 站點把別部片的內容回給我們（2026-12-24 反覆測試：點「流浪地球」打開「名偵探柯南」）：當作沒有內容，換下一個站點
        else if (Setting.isAutoFallback() && VodFallbackPolicy.otherTitle(host.getVodName(), result.getVod().getName())) detailEmpty(ResUtil.getString(R.string.error_other_title));
        else detailLoaded(result.getVod());
    }

    public void updateVod(Vod item) {
        if (preloader.isRequestPending()) return;
        // 详情还没回来时 history 仍是 null（推送/YouTube 回调会在这个窗口到达）⇒ 早退，不要解引用。
        if (state.getHistory() == null) return;
        History history = state.getHistory();
        replaceVodId(history, item.getId());
        mergeFlags(item.getFlags());
        updateHistory(history, item);
        host.renderVodUpdate(item);
        publishActivePlaybackMetadata();
    }

    private void updateHistory(History history, Vod item) {
        String pic = item.getPic();
        String name = item.getName();
        boolean hasPic = !pic.isEmpty();
        boolean hasName = !name.isEmpty();
        if (hasPic) history.setVodPic(pic);
        if (hasName) history.setVodName(name);
        if (hasName || hasPic) historyPolicy.saveCurrent(history);
    }

    private void publishActivePlaybackMetadata() {
        Episode episode = findEpisode(state.getActiveRequest());
        if (episode != null) publishPlaybackMetadata(episode);
    }

    private void replaceVodId(History history, String id) {
        if (id.isEmpty() || id.equals(host.getVodId())) return;
        String oldKey = host.getHistoryKey();
        host.setVodId(id);
        String newKey = host.getHistoryKey();
        history.replace(newKey);
        Keep.replace(oldKey, newKey);
    }

    public void onPlaybackResult(PlaybackResult<VodPlayRequest> playback) {
        if (playback == null || cannotApply(playback)) return;
        applyPlaybackResult(playback.result(), playback.request());
    }

    private void applyPlaybackResult(Result result, VodPlayRequest request) {
        Episode episode = findEpisode(request);
        if (episode == null) return;
        applyPlaybackState(result, request);
        renderPlaybackResult(result);
        updatePlaybackPosition(result);
        host.loadDanmaku(result, state.getHistory(), episode);
        startPlayback(result, startPositionMs(), episode);
        preloader.update(result);
    }

    private void applyPlaybackState(Result result, VodPlayRequest request) {
        state.setQuality(result);
        state.setPlayingRequest(request);
        state.setUseParse(result.isUseParse());
        result.getUrl().set(state.getQualityPosition());
    }

    private void renderPlaybackResult(Result result) {
        host.renderUseParse(state.isUseParse());
        host.renderQuality(result, result.getUrl().isMulti());
        if (result.hasDesc()) host.renderDescription(result.getDesc());
        if (result.hasArtwork()) host.renderArtwork(result.getArtwork());
    }

    private void updatePlaybackPosition(Result result) {
        if (result.hasPosition()) state.getHistory().setPosition(result.getPosition());
    }

    private void startPlayback(Result result, long startPositionMs, Episode episode) {
        MediaMetadata metadata = publishPlaybackMetadata(episode);
        host.startPlayback(result, state.isUseParse(), startPositionMs, metadata);
    }

    public void onSearchResult(Result result) {
        fallbackPolicy.onSearchResult(result);
    }

    public void selectFlag(Flag item) {
        selectFlag(item, false);
    }

    private void selectFlag(Flag item, boolean force) {
        if (!state.hasFlags()) return;
        // R171：换线路 = 新尝试。seamless 里「这条线路没有剧集」会紧接着走 emptyFlag → advance，
        //   若代次还停在上一次失败上，那一次推进会被去重逻辑挡掉 ⇒ 顺序链停住。
        attemptSeq++;
        Flag selected = resolveFlag(item);
        if (!force && selected.isSelected()) return;
        startRetry.cancel();
        preloader.clear();
        for (Flag flag : state.getFlags()) flag.setSelected(selected);
        host.renderFlagSelection(selected);
        host.renderEpisodes(selected.getEpisodes());
        host.renderQualityVisible(false);
        seamless(selected);
    }

    public void selectEpisode(Episode item) {
        selectEpisode(item, true);
    }

    /**
     * @param notify 全螢幕時是否提示「準備播放：集名」。只有使用者選集／自動下一集才提示；
     *               換線路、換站點（自動或手動）走 {@link #seamless} 時不提示 —— 以前每換一次就跳一次
     *               「準備播放」，看起來像每個片源都出問題，其實只是換線路的過程。
     */
    private void selectEpisode(Episode item, boolean notify) {
        if (!state.hasFlags()) return;
        startRetry.cancel();
        resetReconnects();
        saveCurrentHistory();
        Flag selected = state.getFlag();
        for (Flag flag : state.getFlags()) flag.toggle(flag == selected, item);
        historyPolicy.updateEpisode(state.getHistory(), state.getFlag(), item);
        host.renderEpisodeSelection(item);
        if (notify && host.isFullscreenForPlayback()) host.showEpisodeReady(item);
        playEpisode(item);
    }

    private void playEpisode(Episode item) {
        Result result = preloader.consume(item);
        host.stopPlaybackForRefresh();
        if (result == null) requestSelectedEpisode();
        else {
            // ⚠ 2026-10-16 审计修复（P5）：预加载命中的这条路**必须**走 armStartGuard
            // （看门狗 + 请求时刻复位），否则预加载的下一集若永远缓冲不出画，
            // 没有看门狗兜底 ⇒ 无限转圈。
            armStartGuard();
            applyPlaybackResult(result, VodPlayRequest.create(host.getVodKey(), state.getFlag(), item));
        }
    }

    /**
     * 起播守卫：记录请求时刻 + 起看门狗。
     *
     * <p>{@link #requestPlayer} 与 {@link #playEpisode}（预加载命中）两条起播路径<b>必须</b>共用本方法 ——
     * 少一处就会出现「无兜底无限转圈」（P5）。</p>
     */
    private void armStartGuard() {
        playRequestTime = System.currentTimeMillis();
        requestRxBytes = rxBytes();
        started = false;
        attemptSeq++;   // R171：一次新的起播尝试（requestPlayer 与预加载命中共用）
        armStartWatchdog();
    }

    public void selectQuality(Result result) {
        if (!state.hasEpisode()) return;
        startRetry.cancel();
        attemptSeq++;   // R171：换清晰度直接起播（不经 armStartGuard），失败也必须能推进
        state.setQuality(result);
        state.setQualityPosition(result.getUrl().getPosition());
        preloader.clear();
        startPlayback(result, host.getPlayerPosition(), state.getEpisode());
        preloader.preloadNext();
    }

    public void selectParse(Parse item) {
        VodConfig.get().setParse(item);
        refresh();
    }

    private void mergeFlags(List<Flag> items) {
        if (items.isEmpty()) return;
        if (state.hasFlags()) {
            Flag activated = state.getFlag();
            for (Flag item : items) mergeFlag(activated, item);
            host.renderFlags(state.getFlags());
        } else {
            state.setFlags(items);
            host.renderFlags(state.getFlags());
        }
    }

    void fallbackSource(Vod item) {
        switchSource(item);
    }

    private void switchSource(Vod item) {
        resetReconnects();
        saveCurrentHistory();
        preloader.clear();
        state.clearPlayRequest();
        state.clearTriedFlags();
        playRequestTime = 0L;
        cancelStartWatchdog();
        host.prepareSource(item);
        requestDetail();
    }

    public void search(String keyword) {
        fallbackPolicy.search(keyword);
    }

    public void manualSwitchSource() {
        startRetry.cancel();
        fallbackPolicy.manualSwitchSource();
    }

    /** 播放器回報錯誤（onError）。已經看到畫面後才斷：先原地重連，見 {@link #MAX_RECONNECTS}。 */
    public void playbackError(String msg) {
        restoreLostPosition();
        if (started && tryReconnect()) return;
        if (!started) recordLineFailure();
        startRetry.record(host.getPlaybackFailure());
        fail(msg);
    }

    /** 最愛線路起播失敗（畫質太低、播到一半斷線不算），長期都失敗時由 Favorites 移除。 */
    private void recordLineFailure() {
        if (state.hasFlags()) Favorites.lineFail(host.getSite(), state.getFlag());
    }

    /** 剛剛才因為跳過一大段而重新連線：播放器晚到的「播完了」不算數。 */
    private boolean lostNow() {
        return lostAt > 0 && android.os.SystemClock.elapsedRealtime() - lostAt < 3000;
    }

    /** 斷線時播放器跳過了一大段：觀看位置改回跳過之前。 */
    private void restoreLostPosition() {
        com.fongmi.android.tv.player.PlaybackFailure failure = host.getPlaybackFailure();
        if (failure == null || failure.positionMs() <= 0 || host.isLivePlayback()) return;
        lostAt = android.os.SystemClock.elapsedRealtime();
        if (state.getHistory() != null) state.getHistory().setPosition(failure.positionMs());
    }

    private void resetReconnects() {
        reconnects = 0;
        reconnectWindowStart = 0L;
    }

    /**
     * 播放中斷線：同一線路、同一位置重新取網址再播（很多站點的網址有時效，重取比換站點好）。
     * 重連後若 15 秒內起不來，看門狗會照起播規則判定，那時才換線路／站點。
     */
    private boolean tryReconnect() {
        if (host.isHostFinishing() || !state.hasEpisode() || state.getPlayingRequest() == null) return false;
        long now = System.currentTimeMillis();
        if (now - reconnectWindowStart > RECONNECT_WINDOW_MS) {
            reconnectWindowStart = now;
            reconnects = 0;
        }
        if (reconnects >= MAX_RECONNECTS) return false;
        reconnects++;
        App.removeCallbacks(qualityCheck);
        // 位置：onTimeChanged 每秒寫進 history，斷線後 player 位置可能已歸零，所以只在有效時補寫
        long position = lostNow() ? 0 : host.getPlayerPosition();
        History history = state.getHistory();
        if (history != null && position > 0 && !host.isLivePlayback()) history.setPosition(position);
        com.fongmi.android.tv.utils.Notify.show(R.string.play_reconnect);
        preloader.clear();
        host.stopPlaybackForRefresh();
        restorePlaybackSelection(state.getPlayingRequest());
        requestSelectedEpisode();
        return true;
    }

    /** 確定這條線路失敗：計分並交給換線路／換站點的順序鏈。 */
    private void fail(String msg) {
        com.fongmi.android.tv.utils.problem.ProblemLog.event("play fail site=" + host.getVodKey() + " msg=" + msg);
        App.removeCallbacks(qualityCheck);
        com.fongmi.android.tv.api.source.SiteScore.failure(host.getVodKey());
        playRequestTime = 0L;
        started = false;
        cancelStartWatchdog();
        preloader.clear();
        // 错误提示交给策略在「整条顺序链终止」时展示；中间换线/换源不打扰用户
        fallbackPolicy.playbackError(msg);
    }

    public void playbackEnded() {
        if (lostNow()) return;
        nextEpisode(true);
    }

    public void replay() {
        if (state.getHistory() != null) state.getHistory().setPosition(C.TIME_UNSET);
        if (host.isPlayerEmpty()) refresh();
        else host.replay(startPositionMs());
    }

    public void refresh() {
        startRetry.cancel();
        requestAgain();
    }

    /** 同一集重新向站點要網址再播（重新整理、起播失敗後重試共用）。 */
    private void requestAgain() {
        saveCurrentHistory();
        preloader.clear();
        host.stopPlaybackForRefresh();
        restorePlaybackSelection(state.getPlayingRequest());
        requestSelectedEpisode();
    }

    /**
     * 按了確定鍵、播放鍵，或同一部片又被送來一次：起播失敗停在錯誤畫面時重新要求。
     * 那時播放器裡已經沒有東西可以「繼續播」，只叫播放器播放不會有任何反應。
     *
     * @return false = 現在不是起播失敗，照一般的播放／暫停處理
     */
    public boolean retryFailedStart() {
        if (!startRetry.canRetryNow() || !state.hasEpisode()) return false;
        refresh();
        return true;
    }

    /** 換線路、換站點都走完了：能重試就先重試。 */
    boolean scheduleStartRetry(String msg) {
        return startRetry.schedule(msg, state.hasEpisode());
    }

    boolean isStartRetrying() {
        return startRetry.isRunning();
    }

    String finalErrorMessage(String msg) {
        return startRetry.finalMessage(msg);
    }

    public void onPlaybackServiceReady() {
        MediaMetadata metadata = state.getPlaybackMetadata();
        if (metadata != null) host.renderPlaybackMetadata(metadata);
        VodPlayRequest request = state.getPlayingRequest();
        if (request == null || host.hasPlaybackSession()) return;
        restorePlaybackSelection(request);
        requestSelectedEpisode();
    }

    private void requestSelectedEpisode() {
        if (state.hasEpisode()) requestPlayer(state.getFlag(), state.getEpisode());
    }

    public void nextEpisode(boolean notify) {
        boolean reversed = state.getHistory() != null && state.getHistory().isRevPlay();
        moveEpisode(reversed ? -1 : 1, notify, reversed);
    }

    public void prevEpisode(boolean notify) {
        boolean reversed = state.getHistory() != null && state.getHistory().isRevPlay();
        moveEpisode(reversed ? 1 : -1, notify, reversed);
    }

    private void moveEpisode(int offset, boolean notify, boolean reversed) {
        if (!state.hasEpisode()) return;
        Episode item = state.getRelativeEpisode(offset);
        if (!item.isSelected()) selectEpisode(item);
        else if (notify && offset > 0) host.showNoNext(reversed);
        else if (notify) host.showNoPrev(reversed);
    }

    public void reverseEpisode(boolean scroll) {
        if (!state.hasFlags()) return;
        for (Flag flag : state.getFlags()) reverseEpisodes(flag);
        host.renderReverseEpisodes(state.getFlag().getEpisodes(), scroll);
    }

    private void reverseEpisodes(Flag flag) {
        List<Episode> episodes = flag.getEpisodes();
        int position = flag.getPosition();
        Collections.reverse(episodes);
        if (position >= 0 && position < episodes.size()) flag.setPosition(episodes.size() - position - 1);
    }

    private void saveCurrentHistory() {
        if (state.getPlayingRequest() == null || !host.canTrackPlaybackProgress()) historyPolicy.save(currentHistory());
        else saveHistory(false, System.currentTimeMillis(), host.getPlayerPosition(), host.getPlayerDuration());
    }

    public void saveHistory(boolean exit, long time, long position, long duration) {
        History history = exit ? historyForExit() : currentHistory();
        if (host.isLivePlayback()) historyPolicy.saveVisit(history, exit, time);
        else historyPolicy.saveProgress(history, exit, time, position, duration);
    }

    /**
     * 播放中每秒呼叫一次：播放器說正在播、位置卻停住不動（畫面定格、沒有轉圈也沒有錯誤），
     * 滿 {@link #FROZEN_TICKS} 秒就當成播放中斷，先原地重連、再不行才換線路（2026-12-24 反覆測試）。
     */
    public void onPlayTick(boolean playing, long position) {
        if (!playing || position != frozenPosition) {
            frozenPosition = playing ? position : C.TIME_UNSET;
            frozenTicks = 0;
            return;
        }
        if (++frozenTicks < FROZEN_TICKS) return;
        frozenTicks = 0;
        playbackError(ResUtil.getString(R.string.error_play_frozen));
    }

    /**
     * 播到一半轉圈、播放器又不報錯（快轉到伺服器不回應的地方最常見）：起播時的監看已經結束，沒有人管就會一直轉下去
     * （2026-12-25 操作測試：同一個位置轉了好幾分鐘）。幾乎沒收到資料就當成斷線，先原地重連，再不行才換線路。
     *
     * <p>自己計時：播放頁的每秒計時（{@code mClock}）在轉圈時是停掉的，掛在那裡永遠不會執行。</p>
     */
    public void onBuffering(boolean buffering) {
        App.removeCallbacks(bufferCheck);
        bufferPosition = C.TIME_UNSET;
        if (buffering) App.post(bufferCheck, 1000);
    }

    private void onBufferCheck() {
        if (host.isHostFinishing()) return;
        // 點播站點放的直播（體育等）：位置會隨時間窗移動，不拿來比
        boolean waiting = started && host.isWaitingForData();
        onBufferTick(waiting, !waiting || host.isLivePlayback() ? 0 : host.getPlayerPosition());
        App.post(bufferCheck, 1000);
    }

    private void onBufferTick(boolean buffering, long position) {
        if (!buffering || bufferPosition != position) {
            bufferPosition = buffering ? position : C.TIME_UNSET;
            bufferRxBytes = rxBytes();
            bufferTicks = 0;
            return;
        }
        if (++bufferTicks % BUFFER_TICKS != 0) return;
        long now = rxBytes();
        boolean receiving = now >= 0 && bufferRxBytes >= 0 && worthWaiting(now - bufferRxBytes, BUFFER_TICKS * 1000L, true);
        bufferRxBytes = now;
        if (receiving && bufferTicks < BUFFER_MAX_TICKS) return;
        bufferTicks = 0;
        playbackError(ResUtil.getString(R.string.error_play_no_data, BUFFER_TICKS));
    }

    public void onTimeChanged(long time, long position, long duration) {
        History history = currentHistory();
        historyPolicy.updateProgress(history, time, position, duration);
        if (history != null && history.getEnding() > 0 && history.getEnding() + position >= duration) nextEpisode(false);
    }

    /**
     * 起播位置。
     *
     * <p><b>续播规则（分两层）</b>：只要还在<b>本次软件会话内</b>（进程存活），任何入口都续播 ——
     * 最近观看 / 历史记录 / 投屏 / 普通点播只要历史里有记录，一律接着上次的位置看。
     * 「退出自动续播」开关只在<b>冷启动那一刻</b>起作用，它的作用是「开机不自动跳进上次的节目」
     * （门控在 {@code HomeActivity.checkBootDirect()}），所以这里不做任何开关判断。</p>
     */
    public long startPositionMs() {
        return historyPolicy.startPositionMs(state.getHistory());
    }

    private History currentHistory() {
        History history = state.getHistory();
        if (history != null) lastHistory = history;
        return history;
    }

    private History historyForExit() {
        History history = currentHistory();
        return history == null ? lastHistory : history;
    }

    public void onPreloadResult(PlaybackResult<VodPlayRequest> preload) {
        preloader.onResult(preload);
    }

    public void setOpening(long opening) {
        if (state.getHistory() != null) state.getHistory().setOpening(opening);
    }

    public void setEnding(long ending) {
        if (state.getHistory() != null) state.getHistory().setEnding(ending);
    }

    public void setScale(int scale) {
        if (state.getHistory() != null) state.getHistory().setScale(scale);
    }

    public void setRevSort(boolean revSort) {
        if (state.getHistory() != null) state.getHistory().setRevSort(revSort);
    }

    public void setRevPlay(boolean revPlay) {
        if (state.getHistory() != null) state.getHistory().setRevPlay(revPlay);
    }

    /**
     * 详情为空：这个源当前拿不到这部片的内容。
     *
     * <p>⛔ 2026-10-27（R96）删掉了原来的两条「直接关掉详情页」短路：</p>
     * <pre>
     * if (shouldFinish || host.isFromCollect()) { host.finishVod(); return; }
     * </pre>
     * <ul>
     *   <li>{@code host.isFromCollect()}：从搜索结果页点进来的详情页会带 {@code collect=true}，
     *       于是<b>任意一次详情请求返回空列表就直接 finish 回搜索页</b> ——
     *       用户观感是「闪退」。而手动换源会高频换到没有这部片的源，这条必中；</li>
     *   <li>{@code shouldFinish}（= 站源返回了非空 msg）：**任何入口**（首页 / 历史 / 收藏 /
     *       搜索）都会直接关页，比上一条更狠。</li>
     * </ul>
     * 现在一律交给回退链：能换线就换线、能换源就换源，真走不动了才展示真实错误并停在错误页，
     * 用户随时可以按返回键或继续手动换源。「关页面」只能由用户自己按返回键触发。
     *
     * @param msg 站源返回的原始错误文案，作为「最后一次真实错误」沿回退链传下去；
     *            为空时由链尾兜底成「该站源没有可播放的线路」。
     */
    private void detailEmpty(String msg) {
        String name = host.getVodName();
        if (name.isEmpty()) {
            host.renderEmptyDetail();
            return;
        }
        host.renderFallbackName(name);
        host.onDetailFallbackScheduled();
        fallbackPolicy.emptyDetail(msg);
    }

    private void detailLoaded(Vod item) {
        VodPlayRequest activeRequest = state.getActiveRequest();
        History history = applyDetail(item);
        if (state.hasFlags()) restoreDetail(activeRequest, history);
        else fallbackPolicy.emptyFlag();
    }

    private History applyDetail(Vod item) {
        item.checkPic(host.getVodPic());
        item.checkName(host.getVodName());
        // 最愛線路排前面：第一次播放先試它，失敗換線路也先輪到它
        List<Flag> flags = Favorites.sortFlags(host.getSite(), item.getFlags());
        item.setFlags(flags);
        state.setFlags(flags);
        History history = historyPolicy.findOrCreate(host.getHistoryKey(), host.getVodMark(), item);
        state.setHistory(history);
        lastHistory = history;
        host.renderDetail(item, history);
        host.renderFlags(flags);
        host.renderHistory(history);
        host.onDetailFallbackCancelled();
        return history;
    }

    private void restoreDetail(VodPlayRequest activeRequest, History history) {
        if (restorePlaybackSelection(activeRequest)) publishPlaybackMetadata(state.getEpisode());
        else selectFlag(history.getFlag(), true);
        if (history.isRevSort()) reverseEpisode(true);
        if (state.getPlayingRequest() != null && !host.hasPlaybackSession()) requestSelectedEpisode();
    }

    private boolean restorePlaybackSelection(VodPlayRequest request) {
        Flag flag = state.findFlag(host.getVodKey(), request);
        Episode episode = state.findEpisode(host.getVodKey(), flag, request);
        if (flag == null || episode == null) return false;
        for (Flag item : state.getFlags()) item.setSelected(flag);
        for (Flag item : state.getFlags()) item.toggle(item == flag, episode);
        historyPolicy.updateEpisode(state.getHistory(), flag, episode);
        host.renderFlagSelection(flag);
        host.renderEpisodes(flag.getEpisodes());
        host.renderEpisodeSelection(episode);
        host.renderQualityVisible(state.getQuality().getUrl().isMulti());
        return true;
    }

    private void requestPlayer(Flag flag, Episode episode) {
        historyPolicy.updateEpisode(state.getHistory(), flag, episode);
        VodPlayRequest request = VodPlayRequest.create(host.getVodKey(), flag, episode);
        state.setPendingRequest(request);
        armStartGuard();   // 与预加载路径共用（见 armStartGuard 的说明）
        publishPlaybackMetadata(episode);
        dataSource.playerContent(request);
        host.onPlaybackRequested();
    }

    private Episode findEpisode(VodPlayRequest request) {
        return state.findEpisode(host.getVodKey(), request);
    }

    private MediaMetadata publishPlaybackMetadata(Episode episode) {
        MediaMetadata metadata = VodPlaybackMedia.metadata(state.getHistory(), episode);
        state.setPlaybackMetadata(metadata);
        host.renderPlaybackMetadata(metadata);
        return metadata;
    }

    private void seamless(Flag flag) {
        History history = state.getHistory();
        // 续播规则见 startPositionMs()：软件内一律续播（无历史时才退化为第一集），
        // 「退出自动续播」开关只门控冷启动的「开机直达」，不参与这里。
        Episode episode = history != null ? flag.find(history.getVodRemarks(), host.getVodMark().isEmpty()) : null;
        host.renderQualityVisible(episode != null && episode.isSelected() && state.getQuality().getUrl().isMulti());
        if (episode == null) {
            // 集名完全对不上（新线路用纯文字集名、position=-1）：退化为新线路第 1 集。
            // ⛔ 不能静默 return —— 此时 selectFlag() 已把高亮切到新线路，静默返回会让
            //    「提示已切换到线路 X + 高亮在 X」但画面还是旧流，老人会认为「换线没用」。
            List<Episode> episodes = flag.getEpisodes();
            // R129：换到的这条线路**没有剧集**时不能静默 return —— 那样既不起播、也不武装看门狗，
            //   表现就是「线路高亮切过去了，却什么都没发生」。交给推进器继续试下一条。
            if (episodes == null || episodes.isEmpty()) {
                fallbackPolicy.emptyFlag();
                return;
            }
            episode = episodes.get(0);
            if (history != null) history.setVodRemarks(episode.getName());
            host.renderQualityVisible(episode.isSelected() && state.getQuality().getUrl().isMulti());
            selectEpisode(episode, false);
            return;
        }
        // R129：⛔ 这里原本是 `if (episode.isSelected()) return;` —— **必须删掉**。
        //   走到这里说明线路真的换了（selectFlag 开头已用 `selected.isSelected()` 拦过「同线路」），
        //   而每条线路的播放地址完全不同 ⇒ 不重新请求就等于「提示已切到线路 X、画面还是旧流」。
        //   更关键：首次起播走 startPlayback，没经过 Flag#toggle(false, …) 去清其它线路的选中态，
        //   所以其它线路的第 1 集**一直是 selected**；换线时集名对不上就退化成「取第 1 集」，
        //   本条判断几乎必然命中 ⇒ 表现为「自动换线但像跳过、没有任何尝试播放的动作」。
        if (history != null) history.setVodRemarks(episode.getName());
        selectEpisode(episode, false);
    }

    private void mergeFlag(Flag activated, Flag item) {
        Flag target = findFlag(item);
        if (target == null) {
            state.getFlags().add(item);
        } else {
            target.mergeEpisodes(item.getEpisodes(), state.getHistory() != null && state.getHistory().isRevSort());
            if (target.equals(activated)) host.renderEpisodes(target.getEpisodes());
        }
    }

    private Flag resolveFlag(Flag item) {
        Flag flag = findFlag(item);
        if (flag != null) return flag;
        return state.getFlags().get(0);
    }

    private Flag findFlag(Flag item) {
        if (item != null) for (Flag flag : state.getFlags()) if (flag.equals(item)) return flag;
        return null;
    }

    private boolean cannotApply(PlaybackResult<VodPlayRequest> playback) {
        VodPlayRequest pending = state.getPendingRequest();
        VodPlayRequest request = playback.request();
        if (host.isHostFinishing() || pending == null || request == null) return true;
        return !pending.matches(request) || findEpisode(request) == null || !request.accepts(playback.result());
    }
}
