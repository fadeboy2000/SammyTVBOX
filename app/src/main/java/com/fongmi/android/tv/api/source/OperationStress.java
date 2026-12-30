package com.fongmi.android.tv.api.source;

import android.app.Activity;
import android.content.Intent;
import android.os.SystemClock;
import android.text.TextUtils;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.api.SiteApi;
import com.fongmi.android.tv.api.config.LiveConfig;
import com.fongmi.android.tv.api.config.VodConfig;
import com.fongmi.android.tv.api.remote.SpiderRemote;
import com.fongmi.android.tv.bean.History;
import com.fongmi.android.tv.bean.Result;
import com.fongmi.android.tv.bean.Site;
import com.fongmi.android.tv.bean.Vod;
import com.fongmi.android.tv.player.PlayerManager;
import com.fongmi.android.tv.server.Server;
import com.fongmi.android.tv.service.PlaybackService;
import com.fongmi.android.tv.utils.CloudLoginWatcher;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Random;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

/**
 * 各種操作方式的壓力測試（Mina 2026-12-25：不同面向的操作、不同站點實際驗證）。
 *
 * <p>由 {@link StressTest} 啟動，系統屬性值：{@code O|模式|倉口序號（-1 = 總倉口、-2 = 假的壞倉口）|亂數種子}。模式：</p>
 * <ul>
 *   <li>{@code home}：首頁亂走、快速捲動、換站點／換倉口／篩選視窗；</li>
 *   <li>{@code player}：不同站點的影片放起來後，控制列每個按鈕、快轉、換集、換線路、換站點、詳情頁按鈕混著按；</li>
 *   <li>{@code history}：看一段離開，再從觀看紀錄接著看，位置要對；</li>
 *   <li>{@code settings}：每個設定頁的每一項都打開、亂按、返回，最後確認影片還能播；</li>
 *   <li>{@code live}：連續換台、換群組、按數字、換線路、控制列、進進出出；</li>
 *   <li>{@code mpv}：同 player，全程用 MPV 播放器（緩衝在原生記憶體）；</li>
 *   <li>{@code touch}：手機版，隨機點看得到的按鈕、滑動、返回；</li>
 *   <li>{@code bad}：倉口與站點傳回壞掉的內容（scripts/ci_bad_api.py）。</li>
 * </ul>
 * <p>每一輪寫一行，issues 為空才算順利。每輪都檢查：反應超過 2 秒、焦點不見、一直轉圈沒有說明、
 * 離開播放頁後還有聲音、按返回回不到首頁。</p>
 */
final class OperationStress {

    private static final int UP = 19, DOWN = 20, LEFT = 21, RIGHT = 22, OK = 23, BACK = 4, MENU = 82;
    private static final String BAD = "http://10.0.2.2:8766";
    private static final String TOP_VIDEO = "VideoActivity", TOP_HOME = "HomeActivity", TOP_LIVE = "LiveActivity";

    private static JsonArray issues = new JsonArray();
    private static final StringBuilder trail = new StringBuilder();
    private static JsonObject plan;

    private OperationStress() {
    }

    static void run(String[] args, File dir) throws Exception {
        // Android 11 讀不到 adb 放進外部資料夾的檔案，腳本另外放一份在程式自己的資料夾
        File own = new File(App.get().getFilesDir(), "search.json");
        File source = own.exists() ? own : new File(dir, "search.json");
        plan = JsonParser.parseString(new String(Files.readAllBytes(source.toPath()), StandardCharsets.UTF_8)).getAsJsonObject();
        String mode = args[1];
        int depot = Integer.parseInt(args[2]);
        int seed = Integer.parseInt(args[3]);
        StressTest.setScope(mode + depot);
        loadDepot(depot);
        for (int r = 0; r < 100_000; r++) {
            int round = r;
            Random random = new Random(seed * 10_007L + r);
            StressTest.step(mode, "#" + r, () -> {
                issues = new JsonArray();
                trail.setLength(0);
                JsonObject out = new JsonObject();
                out.add("issues", issues);
                StressTest.backHome();
                switch (mode) {
                    case "home" -> home(out, round, random);
                    case "player" -> player(out, random);
                    case "mpv" -> {
                        com.fongmi.android.tv.setting.PlayerSetting.putEngine(com.fongmi.android.tv.setting.PlayerSetting.ENGINE_MPV);
                        player(out, random);
                    }
                    case "history" -> history(out, random);
                    case "settings" -> settings(out, round, random);
                    case "live" -> live(out, random);
                    case "touch" -> touch(out, random);
                    case "bad" -> bad(out, round, random);
                }
                quiet(random);
                if (!issues.isEmpty()) out.addProperty("trail", trail.toString());
                return out;
            });
        }
    }

    private static void loadDepot(int depot) throws Exception {
        JsonObject item = depot < 0 ? null : plan.getAsJsonArray("depots").get(depot).getAsJsonObject();
        String url = depot == -2 ? BAD + "/config.json" : item == null ? SourceManager.MERGED_URL : item.get("url").getAsString();
        String name = depot == -2 ? "壞倉口" : item == null ? SourceManager.MERGED_NAME : item.get("name").getAsString();
        String error = null;
        for (int i = 0; i < 3; i++) if ((error = StressTest.load(url, name)) == null) break;
        JsonObject loaded = StressTest.object("msg", error == null ? "ok" : error);
        loaded.addProperty("sites", VodConfig.get().getSites().size());
        StressTest.write("depot", url, loaded);
    }

    // ---- 首頁 -----------------------------------------------------------------------------------

    private static void home(JsonObject out, int round, Random random) throws Exception {
        String[] buttons = {"", "switchSite", "", "filter", "switchSite", "viewMode", "refresh", round % 14 == 13 ? "switchSource" : "switchSite"};
        String button = buttons[round % buttons.length];
        out.addProperty("button", button);
        if (!button.isEmpty() && focus(button)) {
            press(OK, 1200);
            for (int i = 6 + random.nextInt(20); i > 0 && dialogOpen(); i--) press(pick(random, DOWN, DOWN, DOWN, RIGHT, LEFT, UP), 120);
            if (dialogOpen()) press(OK, 1500);
            closeDialogs();
            settle(out, 50_000);
        }
        // 快速往下捲再捲回來，中間不等圖片
        for (int i = 0; i < 40; i++) press(DOWN, 30);
        for (int i = 0; i < 40; i++) press(UP, 30);
        checkFocus("快速捲動後");
        // 亂走
        for (int i = 0; i < 120; i++) {
            int code = pick(random, DOWN, DOWN, DOWN, DOWN, RIGHT, RIGHT, RIGHT, LEFT, LEFT, UP, UP, OK, MENU);
            press(code, random.nextInt(4) == 0 ? 700 : 110);
            String top = StressTest.top();
            if (dialogOpen()) {
                for (int j = random.nextInt(6); j > 0; j--) press(pick(random, DOWN, DOWN, RIGHT, UP, OK), 200);
                closeDialogs();
            } else if (!TOP_HOME.equals(top)) {
                SystemClock.sleep(random.nextInt(4000));
                for (int j = random.nextInt(5); j > 0; j--) press(pick(random, DOWN, RIGHT, UP, LEFT), 200);
                StressTest.backHome();
            } else if (i % 10 == 9) checkFocus("首頁亂走");
        }
        settle(out, 50_000);
    }

    /** 等首頁的轉圈結束：50 秒還在轉就是卡住（單一站點最多等 30 秒）。 */
    private static void settle(JsonObject out, long limit) throws Exception {
        long start = SystemClock.elapsedRealtime();
        SystemClock.sleep(600);
        while (SystemClock.elapsedRealtime() - start < limit && StressTest.spinning()) SystemClock.sleep(500);
        long took = SystemClock.elapsedRealtime() - start;
        out.addProperty("settleMs", took);
        if (StressTest.spinning()) issue("一直轉圈超過 " + took / 1000 + " 秒：" + StressTest.top() + " " + screen());
    }

    // ---- 播放 -----------------------------------------------------------------------------------

    /** 放得出來的站點，之後優先再用，免得時間都花在連不上的站點。 */
    private static final List<Vod> good = new ArrayList<>();

    /** 隨便挑一個站點、挑一部片打開，等它放出來；最多試四次。 */
    private static Vod openFilm(JsonObject out, Random random) throws Exception {
        JsonArray tried = new JsonArray();
        out.add("tried", tried);
        for (int i = 0; i < 4; i++) {
            Vod vod = !good.isEmpty() && (i == 3 || random.nextInt(3) == 0) ? good.get(random.nextInt(good.size())) : film(random);
            if (vod == null) continue;
            JsonObject info = StressTest.object("site", vod.getSiteKey());
            info.addProperty("name", vod.getName());
            tried.add(info);
            long start = SystemClock.elapsedRealtime();
            StressTest.takeNotes();
            StressTest.open(StressTest.intent(TOP_VIDEO).putExtra("key", vod.getSiteKey()).putExtra("id", vod.getId()).putExtra("name", vod.getName()).putExtra("pic", vod.getPic()));
            if (!StressTest.waitActivity(TOP_VIDEO, 10_000)) issue("播放頁打不開：" + vod.getName());
            boolean played = waitPlaying(90_000);
            info.addProperty("played", played);
            info.addProperty("ms", SystemClock.elapsedRealtime() - start);
            if (played) {
                if (good.size() < 30) good.add(vod);
                return vod;
            }
            info.addProperty("notes", StressTest.takeNotes());
            info.addProperty("error", errorText());
            info.addProperty("player", StressTest.onMain(OperationStress::playerState));
            // 放不出來的畫面也要能操作：錯誤畫面上每個按鈕都按得到、不能讓程式關掉
            for (int j = 0; j < 12; j++) press(pick(random, OK, DOWN, RIGHT, LEFT, UP), 250);
            closeDialogs();
            StressTest.backHome();
        }
        return null;
    }

    private static Vod film(Random random) throws Exception {
        List<Site> sites = new ArrayList<>(VodConfig.get().getSites());
        if (sites.isEmpty()) return null;
        Site site = sites.get(random.nextInt(sites.size()));
        FutureTask<List<Vod>> task = new FutureTask<>(() -> {
            Result result = SpiderRemote.inBackground(() -> SiteApi.homeContent(site));
            List<Vod> items = new ArrayList<>(result.getList());
            if (!result.getTypes().isEmpty() && (items.isEmpty() || random.nextBoolean())) {
                String type = result.getTypes().get(random.nextInt(result.getTypes().size())).getTypeId();
                items.addAll(SpiderRemote.inBackground(() -> SiteApi.categoryContent(site.getKey(), type, String.valueOf(1 + random.nextInt(3)), false, new HashMap<>())).getList());
            }
            return items;
        });
        new Thread(task, "StressFilm").start();
        try {
            List<Vod> items = task.get(25, TimeUnit.SECONDS);
            items.removeIf(item -> TextUtils.isEmpty(item.getId()) || item.isFolder() || item.isAction());
            if (items.isEmpty()) return null;
            Vod vod = items.get(random.nextInt(items.size()));
            vod.setSite(site);
            return vod;
        } catch (Exception e) {
            task.cancel(true);
            return null;
        }
    }

    private static void player(JsonObject out, Random random) throws Exception {
        Vod vod = openFilm(out, random);
        out.addProperty("played", vod != null);
        if (vod == null) return;
        out.addProperty("film", vod.getSiteKey() + " " + vod.getName());
        int ops = 12 + random.nextInt(14);
        for (int i = 0; i < ops && TOP_VIDEO.equals(StressTest.top()); i++) {
            playerOp(random);
            closeDialogs();
            // 「重新搜尋」會打開結果頁：退回來
            for (int j = 0; j < 4 && !TOP_VIDEO.equals(StressTest.top()) && !TOP_HOME.equals(StressTest.top()); j++) press(BACK, 900);
            if (i % 4 == 3) alive(random);
        }
        if (TOP_VIDEO.equals(StressTest.top())) alive(random);
        else issue("操作中離開了播放頁：" + StressTest.top());
    }

    private static void playerOp(Random random) throws Exception {
        switch (random.nextInt(10)) {
            case 0, 1, 2 -> {
                // 叫出控制列，往右走幾格按下去
                fullscreen();
                press(random.nextBoolean() ? DOWN : MENU, 400);
                int steps = random.nextInt(18);
                for (int i = 0; i < steps; i++) press(RIGHT, 60);
                if (random.nextInt(5) == 0) for (int i = 0; i < 3; i++) press(UP, 100);
                mark("控制列:" + focusName());
                press(OK, 900);
                dialog(random);
            }
            case 3 -> {
                fullscreen();
                mark("快轉");
                int code = random.nextInt(3) == 0 ? LEFT : RIGHT;
                for (int i = 1 + random.nextInt(12); i > 0; i--) press(code, 60);
                SystemClock.sleep(1500);
            }
            case 4 -> {
                fullscreen();
                int code = pick(random, LEFT, RIGHT, UP);
                mark("按住" + code);
                StressTest.hold(code, 1000 + random.nextInt(5000));
                SystemClock.sleep(1200);
            }
            case 5 -> {
                mark("暫停再播");
                fullscreen();
                press(OK, 600 + random.nextInt(3000));
                press(OK, 600);
            }
            case 6 -> {
                // 離開全螢幕，往下選線路／集數
                windowed();
                for (int i = 1 + random.nextInt(6); i > 0; i--) press(DOWN, 200);
                for (int i = random.nextInt(8); i > 0; i--) press(RIGHT, 100);
                checkFocus("選集");
                mark("選集:" + focusName());
                press(OK, 1200);
            }
            case 7 -> {
                windowed();
                String button = new String[]{"content", "keep", "change", "research", "keep"}[random.nextInt(5)];
                mark("詳情:" + button);
                if (focus(button)) press(OK, 1500);
                dialog(random);
            }
            case 8 -> {
                int code = pick(random, 85, 87, 88, 89, 90, 126, 127, 165, 8, 9, 16);
                mark("按鍵" + code);
                press(code, 900);
            }
            default -> {
                mark("亂按");
                for (int i = 0; i < 15; i++) {
                    press(pick(random, DOWN, RIGHT, LEFT, UP, OK, MENU), pick(random, 40, 150, 600));
                    if (!TOP_VIDEO.equals(StressTest.top())) break;
                }
            }
        }
    }

    /** 操作完還要能播：正在播、暫停中（按一下就播）、或畫面上有說明文字都算正常。 */
    private static void alive(Random random) throws Exception {
        long start = SystemClock.elapsedRealtime();
        boolean resumed = false;
        while (SystemClock.elapsedRealtime() - start < 100_000) {
            if (!TOP_VIDEO.equals(StressTest.top()) || !errorText().isEmpty() || waitPlaying(2500)) return;
            String state = StressTest.onMain(OperationStress::playerState);
            // 播完了（最後一集停在結尾）是正常的
            if (state != null && state.contains("state=4")) return;
            if (!resumed && state != null && state.contains("state=3") && state.contains("ready=false")) {
                resumed = true;
                closeDialogs();
                fullscreen();
                press(OK, 500);
            }
        }
        if (dialogOpen()) return;
        issue("操作後一直播不動：" + StressTest.onMain(OperationStress::playerState) + " 畫面=" + screen());
    }

    private static void fullscreen() throws Exception {
        if (!TOP_VIDEO.equals(StressTest.top()) || shown("row2") == Boolean.FALSE) return;
        if (focus("video")) press(OK, 700);
    }

    private static void windowed() throws Exception {
        for (int i = 0; i < 3 && TOP_VIDEO.equals(StressTest.top()) && shown("row2") == Boolean.FALSE; i++) press(BACK, 600);
    }

    // ---- 觀看紀錄 -------------------------------------------------------------------------------

    private static void history(JsonObject out, Random random) throws Exception {
        Vod vod = openFilm(out, random);
        out.addProperty("played", vod != null);
        if (vod == null) return;
        // 快轉一段，再看幾秒
        for (int i = 4 + random.nextInt(8); i > 0; i--) press(RIGHT, 60);
        SystemClock.sleep(1500);
        if (!waitPlaying(40_000)) return;
        SystemClock.sleep(6000);
        long position = position();
        String title = StressTest.onMain(OperationStress::title);
        out.addProperty("title", title);
        out.addProperty("left", position);
        out.addProperty("state", StressTest.onMain(OperationStress::playerState));
        if (position <= 0) return;
        StressTest.backHome();
        quiet(random);
        SystemClock.sleep(800);
        List<History> items = History.get();
        History first = items.isEmpty() ? null : items.get(0);
        out.addProperty("saved", first == null ? "" : first.getVodName() + " " + first.getPosition());
        if (first == null) {
            issue("看過的影片沒有出現在觀看紀錄");
            return;
        }
        StressTest.open(StressTest.intent("HistoryActivity"));
        StressTest.waitActivity("HistoryActivity", 10_000);
        SystemClock.sleep(1500);
        checkFocus("觀看紀錄");
        if (random.nextInt(3) == 0) for (int key : new int[]{RIGHT, RIGHT, LEFT, LEFT, LEFT}) press(key, 150);
        out.addProperty("picked", focusName());
        press(OK, 1500);
        if (!StressTest.waitActivity(TOP_VIDEO, 15_000)) {
            issue("從觀看紀錄打不開：" + StressTest.top() + " 焦點=" + focusName());
            return;
        }
        boolean played = waitPlaying(90_000);
        long again = position();
        out.addProperty("again", again);
        out.addProperty("againTitle", StressTest.onMain(OperationStress::title));
        out.addProperty("againPlayed", played);
        if (played && String.valueOf(title).equals(out.get("againTitle").getAsString()) && again < position - 20_000) issue("接著看的位置不對：離開 " + position / 1000 + " 秒，回來 " + again / 1000 + " 秒");
        StressTest.backHome();
        // 最愛（收藏）頁也走一趟
        StressTest.open(StressTest.intent("KeepActivity"));
        SystemClock.sleep(1500);
        for (int i = 0; i < 8; i++) press(pick(random, DOWN, RIGHT, LEFT, UP, MENU), 150);
        if (random.nextBoolean()) press(OK, 4000);
        closeDialogs();
    }

    // ---- 設定 -----------------------------------------------------------------------------------

    private static final String[] PAGES = {"SettingActivity", "SettingPlayerActivity", "SettingDecodeActivity", "SettingPreloadActivity", "SettingDanmakuActivity",
            "ElderSettingsActivity", "SiteManageActivity", "CloudAccountActivity", "GuideActivity", "PushActivity", "SearchActivity", "HistoryActivity", "KeepActivity", "FileActivity", "ElderLockActivity"};
    /** 會離開程式、開始長時間測試、或整個還原資料的項目不按。 */
    private static final List<String> SKIP = List.of("selfTest", "deviceStress", "restore", "version", "backup", "autoUpdate");

    private static void settings(JsonObject out, int round, Random random) throws Exception {
        if (round % (PAGES.length + 1) == PAGES.length) {
            Vod vod = openFilm(out, random);
            out.addProperty("page", "播放確認");
            out.addProperty("played", vod != null);
            return;
        }
        String page = PAGES[round % (PAGES.length + 1)];
        out.addProperty("page", page);
        StressTest.open(StressTest.intent(page));
        if (!StressTest.waitActivity(page, 8000)) {
            out.addProperty("missing", true);
            return;
        }
        SystemClock.sleep(1000);
        // 推送頁只有一個 QR 碼，本來就沒有可以選的東西
        if (!page.equals("PushActivity")) checkFocus(page);
        List<String> ids = StressTest.onMain(OperationStress::focusableIds);
        if (ids == null) return;
        out.addProperty("items", ids.size());
        for (String id : ids) {
            if (SKIP.contains(id)) continue;
            if (!page.equals(StressTest.top())) {
                StressTest.backHome();
                StressTest.open(StressTest.intent(page));
                if (!StressTest.waitActivity(page, 8000)) break;
                SystemClock.sleep(700);
            }
            if (!focus(id)) continue;
            mark(id);
            press(random.nextInt(4) == 0 ? RIGHT : OK, 900);
            dialog(random);
            closeDialogs();
            for (int i = 0; i < 4 && !page.equals(StressTest.top()) && !TOP_HOME.equals(StressTest.top()); i++) press(BACK, 700);
        }
        for (int i = 0; i < 40 && page.equals(StressTest.top()); i++) {
            press(pick(random, DOWN, DOWN, RIGHT, LEFT, UP), 60);
            if (i % 10 == 9 && !page.equals("PushActivity")) checkFocus(page);
        }
    }

    // ---- 直播 -----------------------------------------------------------------------------------

    private static void live(JsonObject out, Random random) throws Exception {
        out.addProperty("lives", LiveConfig.get().getLives().size());
        StressTest.open(StressTest.intent(TOP_LIVE).putExtra("empty", LiveConfig.isEmpty()));
        if (!StressTest.waitActivity(TOP_LIVE, 10_000)) {
            issue("直播頁打不開：" + StressTest.top());
            return;
        }
        // 有時一進去就離開
        if (random.nextInt(5) == 0) {
            SystemClock.sleep(random.nextInt(1500));
            StressTest.backHome();
            return;
        }
        boolean first = waitLive(60_000);
        out.addProperty("first", first);
        int played = first ? 1 : 0, failed = 0;
        for (int i = 0; i < 14 && TOP_LIVE.equals(StressTest.top()); i++) {
            switch (random.nextInt(8)) {
                case 0, 1 -> {
                    mark("連續換台");
                    int code = random.nextBoolean() ? UP : DOWN;
                    for (int j = 1 + random.nextInt(10); j > 0; j--) press(code, pick(random, 60, 250, 900));
                }
                case 2, 3 -> {
                    mark("頻道列表");
                    press(OK, 700);
                    for (int j = 3 + random.nextInt(25); j > 0; j--) press(pick(random, DOWN, DOWN, DOWN, UP, LEFT, RIGHT), 80);
                    press(OK, 900);
                }
                case 4 -> {
                    mark("換線路");
                    for (int j = 1 + random.nextInt(5); j > 0; j--) press(random.nextBoolean() ? RIGHT : LEFT, 300);
                }
                case 5 -> {
                    mark("數字");
                    for (int j = 1 + random.nextInt(4); j > 0; j--) press(7 + random.nextInt(10), 200);
                    SystemClock.sleep(1500);
                }
                case 6 -> {
                    press(MENU, 500);
                    for (int j = random.nextInt(14); j > 0; j--) press(RIGHT, 70);
                    mark("控制列:" + focusName());
                    press(OK, 900);
                    dialog(random);
                    closeDialogs();
                }
                default -> {
                    mark("按住");
                    StressTest.hold(pick(random, UP, DOWN, LEFT, RIGHT, OK), 1500);
                }
            }
            if (i % 3 == 2 && TOP_LIVE.equals(StressTest.top())) {
                if (waitLive(40_000)) played++;
                else {
                    failed++;
                    if (errorText().isEmpty() && !dialogOpen() && TOP_LIVE.equals(StressTest.top()) && StressTest.spinning()) issue("直播一直轉圈沒有說明：" + screen());
                }
            }
        }
        out.addProperty("ok", played);
        out.addProperty("fail", failed);
        StressTest.backHome();
    }

    private static boolean waitLive(long limit) throws Exception {
        long start = SystemClock.elapsedRealtime();
        while (SystemClock.elapsedRealtime() - start < limit && TOP_LIVE.equals(StressTest.top())) {
            if (waitPlaying(1500)) return true;
            // 直播的位置不一定會動，正在播就算
            if (Boolean.TRUE.equals(StressTest.onMain(OperationStress::isPlaying))) return true;
        }
        return false;
    }

    // ---- 手機版 ---------------------------------------------------------------------------------

    private static final java.util.regex.Pattern NO_TOUCH = java.util.regex.Pattern.compile("連線測試|壓力測試|還原|備份|版本|更新|安裝|分享|外部|瀏覽器|GitHub");

    private static void touch(JsonObject out, Random random) throws Exception {
        if (random.nextInt(3) == 0) {
            Vod vod = openFilm(out, random);
            out.addProperty("played", vod != null);
        } else if (random.nextInt(4) == 0) {
            StressTest.open(StressTest.intent(PAGES[random.nextInt(PAGES.length)]));
            SystemClock.sleep(1200);
        }
        int empty = 0;
        for (int i = 0; i < 90; i++) {
            int kind = random.nextInt(20);
            String top = StressTest.top();
            if (kind < 13) {
                Object[] target = StressTest.onMain(() -> clickable(random));
                if (target == null) empty++;
                else {
                    mark(top.replace("Activity", "") + ":" + target[2]);
                    timed(() -> StressTest.touch((float) target[0], (float) target[1], (float) target[0], (float) target[1]));
                }
            } else if (kind < 18) {
                float[] size = StressTest.onMain(OperationStress::screenSize);
                if (size == null) continue;
                float x = size[0] * (0.2f + random.nextFloat() * 0.6f), y = size[1] * (0.3f + random.nextFloat() * 0.4f);
                float dx = random.nextInt(3) == 0 ? size[0] * 0.3f * (random.nextBoolean() ? 1 : -1) : 0, dy = dx != 0 ? 0 : size[1] * 0.28f * (random.nextInt(3) == 0 ? 1 : -1);
                timed(() -> StressTest.touch(x, y, x + dx, y + dy));
            } else if (!TOP_HOME.equals(top) || dialogOpen()) {
                mark("返回");
                press(BACK, 100);
            }
            SystemClock.sleep(pick(random, 60, 400, 900, 1500));
        }
        out.addProperty("empty", empty);
        closeDialogs();
        if (TOP_HOME.equals(StressTest.top())) settle(out, 50_000);
    }

    private static Object[] clickable(Random random) throws Exception {
        View root = topRoot();
        if (root == null) return null;
        List<View> items = new ArrayList<>();
        collect(root, items);
        for (int i = 0; i < 20 && !items.isEmpty(); i++) {
            View view = items.get(random.nextInt(items.size()));
            StringBuilder text = new StringBuilder();
            texts(view, text, 40);
            if (NO_TOUCH.matcher(text).find()) continue;
            android.graphics.Rect rect = new android.graphics.Rect();
            if (!view.getGlobalVisibleRect(rect) || rect.isEmpty()) continue;
            int[] window = new int[2], screen = new int[2];
            view.getLocationInWindow(window);
            view.getLocationOnScreen(screen);
            return new Object[]{(float) rect.centerX() + screen[0] - window[0], (float) rect.centerY() + screen[1] - window[1], name(view) + " " + text};
        }
        return null;
    }

    private static void collect(View view, List<View> out) {
        if (!view.isShown()) return;
        if (view.isClickable() && view.isEnabled()) out.add(view);
        if (view instanceof ViewGroup group) for (int i = 0; i < group.getChildCount(); i++) collect(group.getChildAt(i), out);
    }

    private static float[] screenSize() {
        Activity activity = App.activity();
        View view = activity == null ? null : activity.getWindow().getDecorView();
        return view == null ? null : new float[]{view.getWidth(), view.getHeight()};
    }

    // ---- 壞掉的內容 -----------------------------------------------------------------------------

    private static void bad(JsonObject out, int round, Random random) throws Exception {
        if (round % 4 == 3) {
            // 倉口本身壞掉：載入失敗要說清楚，原本的倉口要能繼續用
            String kind = String.valueOf(round / 4);
            out.addProperty("config", kind);
            out.addProperty("result", String.valueOf(StressTest.load(BAD + "/cfg/" + kind + ".json", "壞" + kind)));
            out.addProperty("sites", VodConfig.get().getSites().size());
            settle(out, 50_000);
            for (int i = 0; i < 15; i++) press(pick(random, DOWN, RIGHT, UP, LEFT), 100);
            checkFocus("壞倉口首頁");
            closeDialogs();
            loadDepot(-2);
            return;
        }
        List<Site> sites = VodConfig.get().getSites();
        if (sites.isEmpty()) {
            loadDepot(-2);
            return;
        }
        Site site = sites.get(round % sites.size());
        out.addProperty("site", site.getName());
        App.post(() -> VodConfig.get().setHome(site));
        settle(out, 50_000);
        for (int i = 0; i < 25; i++) {
            press(pick(random, DOWN, DOWN, RIGHT, UP, LEFT, OK), 150);
            if (dialogOpen()) closeDialogs();
            else if (!TOP_HOME.equals(StressTest.top())) {
                SystemClock.sleep(1500);
                StressTest.backHome();
            }
        }
        checkFocus("壞站點首頁");
        for (int i = 0; i < 3; i++) {
            String id = "bad-" + random.nextInt(100_000);
            mark("詳情 " + id);
            StressTest.open(StressTest.intent(TOP_VIDEO).putExtra("key", site.getKey()).putExtra("id", id).putExtra("name", "測試片"));
            StressTest.waitActivity(TOP_VIDEO, 8000);
            waitPlaying(6000);
            for (int j = 0; j < 14; j++) press(pick(random, DOWN, RIGHT, OK, UP, LEFT, MENU), 200);
            closeDialogs();
            StressTest.backHome();
        }
        if (round % 3 == 0) {
            StressTest.open(StressTest.intent("CollectActivity").putExtra("keyword", "測試片" + round));
            SystemClock.sleep(6000);
            for (int i = 0; i < 20; i++) press(pick(random, DOWN, RIGHT, UP, LEFT), 100);
        }
        if (round % 3 == 1) {
            StressTest.open(StressTest.intent(TOP_LIVE).putExtra("empty", LiveConfig.isEmpty()));
            SystemClock.sleep(4000);
            for (int i = 0; i < 25; i++) press(pick(random, DOWN, RIGHT, OK, UP, LEFT, MENU, 8, 9), 200);
            closeDialogs();
        }
    }

    // ---- 檢查與工具 -----------------------------------------------------------------------------

    private static void issue(String text) {
        if (issues.size() < 12) issues.add(text);
    }

    private static void mark(String text) {
        if (trail.length() < 1800) trail.append(text.replace('\n', ' ')).append(" > ");
    }

    /** 回到首頁後不能還有影片或直播的聲音。 */
    private static void quiet(Random random) throws Exception {
        StressTest.backHome();
        if (!TOP_HOME.equals(StressTest.top())) return;
        for (int i = 0; i < 8; i++) {
            if (!Boolean.TRUE.equals(StressTest.onMain(OperationStress::isPlaying))) return;
            SystemClock.sleep(500);
        }
        if (TOP_HOME.equals(StressTest.top())) issue("回到首頁後還在播：" + StressTest.onMain(OperationStress::playerState));
    }

    /** 站在要按方向鍵的頁面上卻沒有任何東西有焦點，而且等 2 秒還是沒有。 */
    private static void checkFocus(String where) throws Exception {
        for (int i = 0; i < 8; i++) {
            if (StressTest.top().isEmpty() || !focusName().isEmpty() || StressTest.spinning()) return;
            SystemClock.sleep(250);
        }
        issue(where + "：焦點不見了（" + StressTest.top() + "）" + screen());
    }

    /** 在跳出的視窗裡隨便選。 */
    private static void dialog(Random random) throws Exception {
        if (!dialogOpen()) return;
        mark("視窗");
        for (int i = 2 + random.nextInt(8); i > 0 && dialogOpen(); i--) press(pick(random, DOWN, DOWN, RIGHT, LEFT, UP, OK), 220);
    }

    private static void closeDialogs() throws Exception {
        for (int i = 0; i < 6 && dialogOpen(); i++) press(BACK, 500);
        if (dialogOpen()) issue("視窗按返回關不掉：" + StressTest.onMain(CloudLoginWatcher::describe));
    }

    private static boolean dialogOpen() throws Exception {
        return Boolean.TRUE.equals(StressTest.onMain(() -> {
            Activity activity = App.activity();
            View root = topRoot();
            return activity != null && root != null && root != activity.getWindow().getDecorView() && root.hasWindowFocus();
        }));
    }

    /** 最上面、有焦點的視窗；都沒有焦點時用目前頁面。 */
    private static View topRoot() throws Exception {
        for (View root : CloudLoginWatcher.windowRoots()) if (root.isShown() && root.hasWindowFocus()) return root;
        Activity activity = App.activity();
        return activity == null ? null : activity.getWindow().getDecorView();
    }

    private static boolean focus(String id) throws Exception {
        return Boolean.TRUE.equals(StressTest.onMain(() -> {
            View view = find(id);
            return view != null && view.isShown() && view.requestFocus();
        }));
    }

    private static Boolean shown(String id) throws Exception {
        return StressTest.onMain(() -> {
            View view = find(id);
            return view != null && view.isShown();
        });
    }

    private static View find(String id) {
        Activity activity = App.activity();
        return activity == null ? null : activity.findViewById(activity.getResources().getIdentifier(id, "id", activity.getPackageName()));
    }

    private static List<String> focusableIds() {
        List<String> ids = new ArrayList<>();
        Activity activity = App.activity();
        if (activity != null) focusableIds(activity.getWindow().getDecorView(), ids);
        return ids;
    }

    private static void focusableIds(View view, List<String> out) {
        if (view.getVisibility() != View.VISIBLE) return;
        if (view.isFocusable() && view.isClickable() && view.getId() != View.NO_ID && !out.contains(name(view))) out.add(name(view));
        if (view instanceof ViewGroup group) for (int i = 0; i < group.getChildCount(); i++) focusableIds(group.getChildAt(i), out);
    }

    private static String name(View view) {
        try {
            return view.getId() == View.NO_ID ? view.getClass().getSimpleName() : view.getResources().getResourceEntryName(view.getId());
        } catch (Throwable e) {
            return view.getClass().getSimpleName();
        }
    }

    private static String focusName() throws Exception {
        String name = StressTest.onMain(() -> {
            View root = topRoot();
            View focus = root == null ? null : root.findFocus();
            if (focus == null) return "";
            StringBuilder text = new StringBuilder(name(focus)).append(' ');
            texts(focus, text, 60);
            return text.toString();
        });
        // 主執行緒忙到沒回應時不當成焦點不見（另外有卡頓紀錄）
        return name == null ? "?" : name;
    }

    private static String screen() throws Exception {
        String text = StressTest.onMain(() -> {
            StringBuilder out = new StringBuilder();
            View root = topRoot();
            if (root != null) texts(root, out, 160);
            return out.toString();
        });
        return text == null ? "?" : text;
    }

    private static void texts(View view, StringBuilder out, int max) {
        if (!view.isShown() || out.length() > max) return;
        if (view instanceof TextView text && text.length() > 0) out.append(text.getText()).append('/');
        if (view instanceof ViewGroup group) for (int i = 0; i < group.getChildCount(); i++) texts(group.getChildAt(i), out, max);
    }

    private static String errorText() throws Exception {
        String text = StressTest.onMain(() -> {
            View view = find("error");
            StringBuilder out = new StringBuilder();
            if (view != null) texts(view, out, 80);
            return out.toString();
        });
        return text == null ? "" : text;
    }

    private static String title() {
        return find("name") instanceof TextView text ? text.getText().toString() : "";
    }

    private static PlayerManager manager() {
        PlaybackService service = Server.get().getService();
        return service == null ? null : service.player();
    }

    private static Boolean isPlaying() {
        PlayerManager player = manager();
        return player != null && player.isPlaying();
    }

    private static String playerState() {
        PlayerManager player = manager();
        if (player == null || player.getPlayer() == null) return "none";
        return "state=" + player.getPlaybackState() + " playing=" + player.isPlaying() + " ready=" + player.getPlayer().getPlayWhenReady()
                + " pos=" + player.getPosition() + "/" + player.getDuration() + " speed=" + player.getSpeed() + " size=" + player.getVideoWidth() + "x" + player.getVideoHeight()
                + " engine=" + player.getEngine() + " decode=" + player.getDecodeText();
    }

    private static long position() throws Exception {
        Long value = StressTest.onMain(() -> Boolean.TRUE.equals(isPlaying()) ? manager().getPosition() : 0L);
        return value == null ? 0 : value;
    }

    /** 位置真的在前進才算在播。 */
    private static boolean waitPlaying(long limit) throws Exception {
        long start = SystemClock.elapsedRealtime();
        while (SystemClock.elapsedRealtime() - start < limit) {
            long before = position();
            SystemClock.sleep(before > 0 ? 1200 : 400);
            if (before > 0 && position() > before + 300) return true;
            if (TOP_HOME.equals(StressTest.top())) return false;
        }
        return false;
    }

    private static int pick(Random random, int... values) {
        return values[random.nextInt(values.length)];
    }

    private static void press(int code, long gap) {
        timed(() -> StressTest.send(code));
        SystemClock.sleep(gap);
    }

    private static void timed(Runnable action) {
        long start = SystemClock.elapsedRealtime();
        action.run();
        long took = SystemClock.elapsedRealtime() - start;
        if (took > 2000) issue("反應超過 2 秒：" + took + " " + StressTest.top());
    }
}
