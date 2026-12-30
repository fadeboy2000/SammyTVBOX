package com.fongmi.android.tv.playback.vod;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.R;
import com.fongmi.android.tv.api.config.VodConfig;
import com.fongmi.android.tv.bean.Flag;
import com.fongmi.android.tv.bean.Result;
import com.fongmi.android.tv.bean.Site;
import com.fongmi.android.tv.bean.Vod;
import com.fongmi.android.tv.setting.Setting;
import com.fongmi.android.tv.utils.ResUtil;

import com.fongmi.android.tv.api.source.Favorites;
import com.fongmi.android.tv.api.source.SourceHealth;
import com.fongmi.android.tv.api.source.SourceManager;
import com.fongmi.android.tv.api.source.SourceSetting;
import com.fongmi.android.tv.bean.Config;
import com.fongmi.android.tv.impl.Callback;
import com.fongmi.android.tv.utils.Notify;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 播放回退的唯一规则：一个顺序推进器。
 *
 * <p>进详情页跟随媒体卡片源起播；失败（播放器错误或 10 秒起播看门狗超时）后按固定顺序推进：
 * <b>顺序换下一条线路 → 线路试完顺序换下一个源 → 新源再从线路 1 顺序试</b>，循环直到起播成功；
 * 候选源与线路全部试完 → 用最后一次真实错误提示用户。没有健康分、没有择优、没有原地重试。</p>
 *
 * <ul>
 *   <li><b>候选源</b> = 站点管理可见列表（{@code VodConfig#getSites()}，用户关掉的源天然不参与）
 *       中可搜索的源；跨源搜索一次，候选按「片名与关键字逐字相等」过滤（同 id / 已失败源剔除），
 *       宁可换不动也绝不放错片；</li>
 *   <li><b>index 站源特例</b>：它只有数据、没有播放线路，详情必然为空 —— 无视开关直接跨源，
 *       是整条链里唯一不看「自动换源」开关的路径；换源过程中若换到另一个 index 候选，
 *       它的空详情同样触发「继续下一个」，顺序机自然跳过；</li>
 *   <li><b>总闸</b>：「自动换源」关闭（且非 index）= 完全原生 —— 失败即停，展示真实错误，
 *       不换线不跨源；</li>
 *   <li><b>手动换源</b>与自动同一顺序链：跳过当前源取下一个候选（无候选先搜索），明确意图不受开关限制；</li>
 *   <li><b>用户主动操作</b>（返回 / 选集 / 手动选线路 / 手动换源）立即终止自动链（现有机制）。</li>
 * </ul>
 */
class VodFallbackPolicy {

    private final VodPlaybackController controller;
    private final VodPlaybackState state;
    private final VodPlaybackHost host;
    private final VodDataSource dataSource;

    /** 本倉口所有站點都找不到這部片時，最多再換幾個倉口去搜（自動倉口開啟時）。 */
    private static final int MAX_DEPOT_HOPS = 3;
    /** 這部片已經搜過的倉口網址，避免來回換。 */
    private final Set<String> triedDepots = new HashSet<>();
    private int depotHops;

    /**
     * 同一个「起播尝试」只允许推进一格（R171 取代了原来的 1 秒去抖）。
     *
     * <p><b>为什么不再用时间</b>：旧的 {@code ADVANCE_DEBOUNCE_MS = 1000} 是拿时间猜「这是不是同一个故障」
     * —— 慢回调 1.1 秒后到就被当成新故障，多推进一格（可能跳过一条本来能播的线路）；
     * 而两个真故障间隔不足 1 秒又会被吞掉。</p>
     *
     * <p><b>事实判据</b>：{@link VodPlaybackController#attemptSeq()} —— 每发出一次详情请求 / 起播请求 /
     * 换线路 / 换清晰度就 +1，首帧成功也算一次（其后才发生的错误属于新故障）。同一次尝试内的多个
     * 失败回调（播放器 onError、看门狗超时）必然拿到<b>同一个代次</b>，因此只推进一次；
     * 新尝试的代次更大，正常推进。旧代次的迟到回调（{@code seq <} 已推进的代次）直接丢弃。</p>
     */
    private int lastAdvancedSeq = -1;
    /** 最近一次換線路／換站點的原因（顯示在切換提示上，讓使用者知道為什麼換）；手動換站點時為空。 */
    private String reason = "";

    /**
     * 同一個站點最多試幾個結果（2026-12-24 反覆測試）：雲盤站點搜一部片會回傳幾十個分享連結，
     * 以前每個都試一次，每個都說「未掃碼登入」，一直在同一個站點打轉、輪不到別的站點。
     */
    private static final int MAX_PER_SITE = 3;
    private static final java.util.regex.Pattern LOGIN = java.util.regex.Pattern.compile("登[录錄陆陸入]|扫码|掃碼");
    /** 這部片在各站點失敗幾次；站點說要登入時直接記滿。 */
    private final java.util.Map<String, Integer> siteFails = new java.util.HashMap<>();
    /** 有站點說要登入：最後全部失敗時告訴使用者去哪裡登入。 */
    private boolean needLogin;

    VodFallbackPolicy(VodPlaybackController controller, VodPlaybackState state, VodPlaybackHost host, VodDataSource dataSource) {
        this.controller = controller;
        this.state = state;
        this.host = host;
        this.dataSource = dataSource;
    }

    /** 播放失败（播放器 onError 或看门狗超时）。msg = 底层真实错误，最终终止时原样展示。 */
    void playbackError(String msg) {
        advance(msg);
    }

    /** 线路列表为空：该源当前没有可试的线路。 */
    void emptyFlag() {
        advance("");
    }

    /**
     * 详情为空：该源当前整体不可用。
     *
     * @param msg 站源返回的原始错误文案（可能为空）；沿 {@link #advance} 一路传到链尾，
     *            只有真的走不动了才会展示（此时若为空，链尾兜底成「该站源没有可播放的线路」）。
     */
    void emptyDetail(String msg) {
        advance(msg == null ? "" : msg);
    }

    /**
     * 跨源搜索的<b>兜底</b>结算窗口（R171 起不再是主判据）。
     *
     * <p><b>现在谁在结算</b>：完成计数 —— {@link VodDataSource#searchContent} 的 {@code onDone}
     * 在「所有站源都到达终态」时回调，那一刻才结算。于是「全部源 2 秒就失败」2 秒就报错，
     * 「慢源 18 秒才回」也不会在 15 秒先误报一次（旧实现 {@code SEARCH_SETTLE_MS = 15s} 的两头毛病）。</p>
     *
     * <p>这个 20 秒只防「结算信号没来」这种异常（runner 线程池被系统掐死等）：
     * 取 20 秒是为了仍早于单源 30 秒超时，避免异常时让老人干等半分钟。<b>正常情况下它永远不触发。</b></p>
     */
    private static final long SEARCH_BACKSTOP_MS = 20000L;

    /** 本轮搜索是否已经换过源（一次搜索只换一次，其余结果只入候选池）。 */
    private boolean searchConsumed;
    /** 本轮搜索是否已经结算（完成计数 / 兜底定时器 / 首次换源 —— 三者只能生效一个）。 */
    private boolean searchSettled;
    /** 搜索轮次：旧一轮迟到的结算回调必须失效，否则会把新一轮提前结算掉。 */
    private int searchRound;
    /** 本轮搜索是不是用户<b>手动</b>点「换源」发起的：手动意图必须放行，见 {@link #onSearchResult}。 */
    private boolean manualSearch;
    /** 兜底结算任务：见 {@link #SEARCH_BACKSTOP_MS}。 */
    private final Runnable searchBackstop = () -> settleSearch("兜底超时");
    /** 先回來的不是最愛站點時，從搜尋開始最多等最愛站點這麼久，再用先回來的。 */
    private static final long FAVORITE_GRACE_MS = 3000L;
    private long searchStart;
    private final Runnable favoriteGrace = () -> switchToFound(false);

    /**
     * 手动换源（双端「换源」按钮 / 错误页「重试」）：清空本轮记录重新找一遍。
     *
     * <p>⛔ 旧写法 {@code if (hasSources()) nextSource(); else search();} 有三个死角，合起来就是
     * 「换源按钮有时点了没反应」：</p>
     * <ol>
     *   <li>池里只剩已失败过的源 → {@code nextSource()} 空手而归、<b>静默 return</b>，界面毫无变化；</li>
     *   <li>走 {@code search()} 时若画面早已播起来，{@code onSearchResult} 的
     *       {@code hasPlaybackStarted} 守卫会把结果全部丢掉 —— 锁定了能播的源、
     *       或从搜索 / 历史 / 收藏进详情页时必中；</li>
     *   <li>自动链换了一圈全失败后，所有候选都被 failedIds 标记，再点换源同样一个候选都找不到。</li>
     * </ol>
     *
     * <p>现在一律「清干净 + 重新搜」：清空候选池、失败记录、已试线路，再用「手动」标记发起搜索，
     * 保证每次点击都有可见反馈（先弹「正在查找其它站源…」，找到后换过去，找不到再明确提示）。
     * 当前源由 {@link #mismatch} 按 id 排除，不会原地打转。</p>
     */
    void manualSwitchSource() {
        // 每按一次換站點都重新給 MAX_DEPOT_HOPS 次換倉口機會（已搜過的倉口仍不會換回去）
        depotHops = 0;
        reason = "";
        state.clearSources();
        state.clearFailedIds();
        state.clearTriedFlags();
        clearSiteFails();
        host.showDetailMessage(ResUtil.getString(R.string.detail_switch_searching));
        search(host.getVodName(), true);
    }

    void search(String keyword) {
        search(keyword, false);
    }

    private void search(String keyword, boolean manual) {
        manualSearch = manual;
        searchConsumed = false;
        searchSettled = false;
        int round = ++searchRound;
        state.setSearchKeyword(keyword);
        // ⚠ 先撤上一轮残留的兜底再排新的：顺序链会连着搜好几次，
        // 定时器叠加会让上一轮的结算在本轮中途到点，凭空多换一次源。
        App.removeCallbacks(searchBackstop, favoriteGrace);
        searchStart = System.currentTimeMillis();
        App.post(searchBackstop, SEARCH_BACKSTOP_MS);
        // ⚠ quick 必须是 false：SearchTask 里 `if (quick && !site.isQuickSearch()) return Result.empty()`，
        // 只有配了 quickSearch=1 的站源才真的去搜，其余一律空结果 ——
        // 那就是「明明有片却一直提示找不到」。搜索页（CollectActivity）用的也是 false。
        dataSource.searchContent(com.fongmi.android.tv.api.source.SiteCategory.searchFirst(getSearchableSites(), VodConfig.get().getSite(host.getVodKey())), keyword, false, () -> onSearchDone(round));
    }

    /**
     * 本轮搜索<b>到齐</b>：所有站源都到达终态（成功 / 异常 / 30 秒超时）。R171 新增。
     *
     * <p>这是「搜完了」的唯一事实来源 —— 不再靠定时器猜。旧的「一个候选都没攒到」判定
     * 因此可以提前到「所有人都说过话」的那一刻：全部源 2 秒失败就是 2 秒报错。</p>
     */
    private void onSearchDone(int round) {
        if (round != searchRound) return;   // 上一轮迟到的结算：本轮仍在进行，不能替它下结论
        settleSearch("到齐");
    }

    /** 页面销毁 / 会话重置时撤掉兜底定时器并让本轮结算失效，避免在死掉的 Activity 上弹提示。 */
    void cancelSearch() {
        App.removeCallbacks(searchBackstop, favoriteGrace);
        searchRound++;
        manualSearch = false;
        clearSiteFails();
    }

    private void clearSiteFails() {
        siteFails.clear();
        needLogin = false;
    }

    /** 目前站點整個失敗（所有線路都試過），記一次；要登入的站點再試其他結果也一樣，直接記滿。 */
    private void addSiteFail() {
        boolean login = LOGIN.matcher(reason).find();
        needLogin |= login;
        siteFails.merge(host.getVodKey(), login ? MAX_PER_SITE : 1, Integer::sum);
    }

    private boolean isSiteTried(Vod item) {
        return siteFails.getOrDefault(item.getSiteKey(), 0) >= MAX_PER_SITE;
    }

    /**
     * 跨源搜索的<b>单个站源</b>结果。
     *
     * <p>⛔ 这里不是「一次汇总」，而是每个站源各来一次（{@code ViewModelSearchRunner} 逐个 submit
     * 并各自回调）。按汇总处理会出两件事：① 后到的结果把先攒的候选覆盖掉；
     * ② 某个站源返回空就立刻弹「未找到同一影片」—— 而其它站源其实马上就有结果。
     * 表现就是「不停换源 + 一直提示找不到」。</p>
     */
    void onSearchResult(Result result) {
        // ① 页面已经关了 —— 不该再动
        if (host.isHostFinishing()) return;
        // ② 画面早就播起来了：自动链不该抢（用户没要求换），
        //    但<b>手动</b>换源必须放行 —— 否则「播得好好的，点换源却没反应」。
        if (!manualSearch && controller.hasPlaybackStarted()) return;
        List<Vod> items = new ArrayList<>(result.getList());
        items.removeIf(this::mismatch);
        if (items.isEmpty()) return;   // 这个站源没匹配上：忽略，等其它站源
        state.addSources(items);       // 累加，绝不覆盖
        switchToFound(true);
    }

    /** 用目前找到的候選換站點；wait = true 時先等一下還沒回來的最愛站點。 */
    private void switchToFound(boolean wait) {
        if (host.isHostFinishing() || !state.hasSources()) return;
        if (!manualSearch && controller.hasPlaybackStarted()) return;
        // 已有线路正在起播（还没判成败）：只入池，别打断它 —— 但手動按了換站點就是要換，不能被擋住
        if (!manualSearch && controller.isPlayPending()) return;
        if (searchConsumed) return;    // 本轮搜索已经换过一次源了
        long left = searchStart + FAVORITE_GRACE_MS - System.currentTimeMillis();
        if (wait && left > 0 && !Favorites.isFavorite(state.getSources().get(0).getSiteKey()) && hasOtherFavorite()) {
            App.removeCallbacks(favoriteGrace);
            App.post(favoriteGrace, left);
            return;
        }
        searchConsumed = true;
        searchSettled = true;          // 换了源 = 本轮已结算，后续结果只入池
        App.removeCallbacks(searchBackstop, favoriteGrace);
        nextSource();
    }

    /**
     * 结算：一个候选都没攒到才报错。手动换源只提示，绝不停掉正在播的画面。
     *
     * <p>三个入口共用本方法，靠 {@link #searchSettled} 保证只生效一次：
     * 完成计数（{@code onDone}）、20 秒兜底、首个候选到达就换源（换源等价于本轮已结算）。</p>
     *
     * @param reason 仅用于日志，便于真机上分辨这次结算到底是谁触发的
     */
    private void settleSearch(String reason) {
        if (searchSettled) return;
        if (host.isHostFinishing()) return;
        boolean manual = manualSearch;
        if (!manual && controller.hasPlaybackStarted()) return;
        // 手動換站點時即使目前線路還在起播也要結算，否則「找不到 → 換下一個倉口」永遠不會發生
        if (!manual && controller.isPlayPending()) return;
        searchSettled = true;
        searchConsumed = true;
        manualSearch = false;
        App.removeCallbacks(searchBackstop, favoriteGrace);
        if (state.hasSources()) {
            nextSource();
            return;
        }
        String msg = ResUtil.getString(needLogin ? R.string.error_need_login : R.string.error_no_matching_source);
        if (tryNextDepot(manual, msg)) return;
        if (manual) host.showDetailMessage(msg);
        else giveUp(msg);
    }

    /** 整條順序鏈都失敗、要把錯誤顯示給使用者：記一筆 E301（輕微，只計數，每天彙總）。 */
    private void giveUp(String msg) {
        if (controller.scheduleStartRetry(msg)) return;
        try {
            com.fongmi.android.tv.utils.problem.ProblemLog.report(com.fongmi.android.tv.utils.problem.ErrorCode.VOD_ALL_FAILED, null,
                    "site", host.getSite() == null ? "" : host.getSite().getKey(), "vod", host.getVodName(), "msg", msg, "depotHops", String.valueOf(depotHops));
        } catch (Throwable ignored) {
        }
        host.resetPlaybackForError(controller.finalErrorMessage(msg));
    }

    /**
     * 目前倉口的所有站點都找不到這部片：換到下一個檢測可用的倉口，再用片名搜一次。
     *
     * <p>只在「自動倉口」開啟時生效；每部片最多換 {@link #MAX_DEPOT_HOPS} 個倉口，
     * 已搜過的倉口不會再換回去。換倉口後首頁也會跟著使用新的倉口。</p>
     *
     * @return true 表示已開始換倉口，結果由載入回呼接手
     */
    private boolean tryNextDepot(boolean manual, String msg) {
        if (!SourceSetting.isDepotFallback() || depotHops >= MAX_DEPOT_HOPS) return false;
        String current = VodConfig.getUrl();
        if (current != null) triedDepots.add(current);
        SourceHealth next = SourceManager.get().pickBest(triedDepots);
        if (next == null) return false;
        depotHops++;
        triedDepots.add(next.getUrl());
        String keyword = host.getVodName();
        Config config = Config.find(next.getUrl(), next.getName(), 0);
        String hint = ResUtil.getString(R.string.source_search_depot, config.getDesc());
        if (manual) host.showDetailMessage(hint);
        else Notify.show(hint);
        VodConfig.load(config, new Callback() {
            @Override
            public void success() {
                if (host.isHostFinishing()) return;
                state.clearSources();
                search(keyword, manual);
            }

            @Override
            public void error(String error) {
                if (host.isHostFinishing()) return;
                if (tryNextDepot(manual, msg)) return;
                if (manual) host.showDetailMessage(msg);
                else giveUp(msg);
            }
        });
        return true;
    }

    /**
     * 顺序推进器（唯一的回退规则）：
     * ① 总闸：「自动换源」关闭且不是 index 站源 → 完全原生，失败即停，展示真实错误；
     * ② 顺序换下一条未试线路（无多条线路 / 全部试过 → 转换源）；
     * ③ 顺序换下一个候选源（队列为空先发起一次跨源搜索）；
     * ④ 候选耗尽（第二次搜索必无新候选，见 failedIds 单调性）→ 终止，展示真实错误。
     */
    private void advance(String msg) {
        // 页面已经关了就别再折腾：此时换线/换源/弹提示都是在死掉的 Activity 上操作。
        if (host.isHostFinishing()) return;
        // R171：**同一次起播尝试只推进一格** —— 判据是「尝试代次」而不是时间。
        //   同一代次内的多个失败回调（播放器 onError + 看门狗超时）只推进一次；
        //   比已推进代次更旧的迟到回调直接丢弃（换线/换源后旧请求的错误常会晚到）。
        int seq = controller.attemptSeq();
        if (seq <= lastAdvancedSeq) return;
        lastAdvancedSeq = seq;
        reason = msg == null || msg.isEmpty() ? ResUtil.getString(R.string.error_no_playable_line) : msg;
        // 正在做起播失敗後的重試：直接排下一次（或結束），不要再把線路和站點全部找一遍
        if (controller.isStartRetrying()) {
            giveUp(reason);
            return;
        }
        if (!Setting.isAutoFallback() && !host.getSite().isIndex()) {
            // msg 为空 = 这个源压根没有可播的东西（详情空 / 没有线路），不是超时也不是网络问题，
            // 提示「连接超时」会把老人往错误的方向上引，所以要分开说。
            String error = msg.isEmpty() ? ResUtil.getString(R.string.error_no_playable_line) : msg;
            // 自動換站點關閉時，若自動換倉口仍開著，直接到下一個倉口找同一部片。
            if (tryNextDepot(false, error)) return;
            giveUp(error);
            return;
        }
        if (fallbackToNextLine()) return;
        // 別的 App 送來的網址或檔案：沒有片名，拿網址去各站點搜尋一定找不到，只會讓人多等
        if (isPushedAddress()) {
            giveUp(reason);
            return;
        }
        addSiteFail();
        if (state.hasSources()) {
            nextSource();
            return;
        }
        // 找其他站點可能要二、三十秒，先說一聲，不要只有轉圈
        Notify.show(R.string.detail_switch_searching);
        search(host.getVodName());
    }

    private boolean isPushedAddress() {
        String id = host.getVodId();
        return com.fongmi.android.tv.api.SiteApi.PUSH.equals(host.getVodKey()) && (id.equals(host.getVodName()) || id.startsWith("file:") || id.startsWith("content:"));
    }

    /**
     * 顺序换线：按线路列表取下一条未试的。
     *
     * <p>无多条线路（≤1 条，用户规则：没有多条线路就直接换源）或全部试过 → false 转换源。
     * 并列无优先级，第一次使用与原生顺序一致。</p>
     */
    private boolean fallbackToNextLine() {
        List<Flag> flags = state.getFlags();
        if (flags.size() < 2) return false;
        Flag current = state.getFlag();
        state.addTriedFlag(current.getFlag());
        for (Flag flag : flags) {
            if (state.getTriedFlags().contains(flag.getFlag())) continue;
            if (reason.isEmpty()) host.showSwitchLine(flag);
            else Notify.show(ResUtil.getString(R.string.play_switch_flag_reason, shortReason(), flag.getFlag()));
            controller.selectFlag(flag);
            return true;
        }
        return false;
    }

    /** 播放器的錯誤文字可能很長（含網址、例外類別），提示上只留前 24 個字。 */
    private String shortReason() {
        String text = reason.replaceAll("\\s+", " ").trim();
        return text.length() > 24 ? text.substring(0, 24) + "…" : text;
    }

    /** 顺序换源：候选队列取第一个还没试过失败的；换源后从新源第一条线路重新顺序试。 */
    private void nextSource() {
        // 候选池是跨轮次累加的，里面可能残留上一轮已经证明播不了的源
        // （正常路径下 mismatch 过滤过一遍，这里是防御：绝不把一次起播浪费在已知坏源上）。
        Vod item = null;
        while (state.hasSources()) {
            Vod first = state.getSources().get(0);
            state.removeSource(first);
            if (!state.hasFailedId(first.getId()) && !isSiteTried(first)) {
                item = first;
                break;
            }
        }
        if (item == null) {
            // ⛔ 这里原来是「静默 return」：候选池里全是已试过的源时（自动链换过一圈之后），
            // 手动换源会一路走到这里然后什么都不做 —— 按钮看起来就是坏的。
            // 改成再搜一轮：本轮搜索结果按 failedIds 过滤，若真一个新源都没有，
            // 结算（所有站源到齐 / 20 秒兜底）会给出明确提示（手动=弹提示，自动=展示错误并停）。
            search(host.getVodName(), manualSearch);
            return;
        }
        if (reason.isEmpty()) host.showSwitchSource(item);
        else Notify.show(ResUtil.getString(R.string.play_switch_site_reason, shortReason(), item.getSiteName()));
        state.addFailedId(host.getVodId());
        // 换了数据源，线路完全是另一套，已试线路重新计
        state.clearTriedFlags();
        controller.fallbackSource(item);
    }

    /**
     * 跨源搜索的源列表：站点管理可见列表（{@code getSites()} 已过滤用户关掉的源）中可搜索的源。
     */
    private List<Site> getSearchableSites() {
        List<Site> sites = new ArrayList<>();
        for (Site site : Favorites.sortSites(VodConfig.get().getSites())) if (site.isSearchable()) sites.add(site);
        return sites;
    }

    /** 除了正在用的站點，還有沒有會參與搜尋的最愛站點。 */
    private boolean hasOtherFavorite() {
        for (Site site : getSearchableSites()) {
            if (!Favorites.isFavorite(site)) return false;   // 最愛都排在最前面
            if (!site.getKey().equals(host.getVodKey())) return true;
        }
        return false;
    }

    /**
     * 同一部片的候选过滤：同 id / 已失败过的源剔除；片名与关键字<b>逐字相等</b> ——
     * 顺序链会把候选逐个真的拿去起播，宁可换不动也绝不放错片。
     *
     * <p>⛔ 不做任何归一化（不繁转简、不去标点、不去「更新至N集」这类后缀）：
     * 与上游 {@code VodFallbackPolicy#mismatch} 的自动档保持一致。
     * 放宽就会把「庆余年」匹配到「庆余年2」，老人看很久才发现放错了片，那种伤害远大于换源失败。</p>
     */
    private boolean mismatch(Vod item) {
        if (host.getVodId().equals(item.getId())) return true;
        if (state.hasFailedId(item.getId()) || isSiteTried(item)) return true;
        if (!com.fongmi.android.tv.api.source.MinQuality.allow(item)) return true;   // 備註標明解析度低於設定
        return !sameTitle(item.getName(), state.getSearchKeyword());
    }

    /**
     * 片名比對：只做「不改變片名意思」的正規化 —— 繁轉簡、去空白與標點符號。
     * 「復仇者聯盟5」=「复仇者联盟 5」，但「庆余年」≠「庆余年2」（數字與文字都保留）。
     */
    static boolean sameTitle(String a, String b) {
        if (a == null || b == null) return false;
        if (a.equals(b)) return true;
        return normalizeTitle(a).equals(normalizeTitle(b));
    }

    /**
     * 站點回傳的是不是另一部片。只在非常確定時才回 true：兩邊都至少有兩個中文字，而且一個相同的字都沒有
     * （繁轉簡後比較；「第幾季」「的」這類字不算）。雲盤資料夾名、英文片名都不會誤判。
     */
    static boolean otherTitle(String wanted, String actual) {
        String a = chineseOnly(wanted);
        String b = chineseOnly(actual);
        if (a.length() < 2 || b.length() < 2) return false;
        for (int i = 0; i < a.length(); i++) if (b.indexOf(a.charAt(i)) >= 0) return false;
        return true;
    }

    private static String chineseOnly(String name) {
        return name == null ? "" : normalizeTitle(name).replaceAll("[^\\u4e00-\\u9fff]|[的之了第季集部]", "");
    }

    private static String normalizeTitle(String name) {
        String text = name;
        try {
            text = com.github.catvod.utils.Trans.t2s(false, text);
        } catch (Throwable ignored) {
        }
        return text.toLowerCase(java.util.Locale.ROOT).replaceAll("[\\s\\p{P}\\p{S}\u3000·]+", "");
    }
}
