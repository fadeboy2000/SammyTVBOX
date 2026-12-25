package com.fongmi.android.tv.api.source;

import android.app.Activity;
import android.os.SystemClock;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.api.config.VodConfig;
import com.fongmi.android.tv.player.PlayerManager;
import com.fongmi.android.tv.server.Server;
import com.fongmi.android.tv.service.PlaybackService;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Random;

/**
 * 搜尋反覆測試（Mina 2026-12-24）：打開搜尋 → 等全部站點跑完 → 方向鍵在結果裡來回瀏覽 → 打開一部確認真的在播，算一輪。
 *
 * <p>由 {@link StressTest} 啟動，系統屬性值：{@code S|倉口序號（-1 = 總倉口）|從第幾個片名|幾個片名|每個片名幾輪}。
 * 最後可以再加 {@code |busy}：不等搜完，搜尋還在跑就操作（見 {@link #busy}）。
 * 片名與倉口清單放在外部檔案目錄的 search.json（scripts/ci_search.json）。每一輪寫一行結果，issues 為空才算順利。</p>
 */
final class SearchStress {

    private static final long SEARCH_LIMIT = 300_000;
    private static final long PLAY_LIMIT = 90_000;
    private static final int UP = 19, DOWN = 20, LEFT = 21, RIGHT = 22, OK = 23, BACK = 4;

    private SearchStress() {
    }

    static void run(String[] args, File dir) throws Exception {
        JsonObject plan = JsonParser.parseString(new String(Files.readAllBytes(new File(dir, "search.json").toPath()), StandardCharsets.UTF_8)).getAsJsonObject();
        JsonArray words = plan.getAsJsonArray("words");
        int depot = Integer.parseInt(args[1]);
        int from = Integer.parseInt(args[2]);
        int count = Integer.parseInt(args[3]);
        int rounds = Integer.parseInt(args[4]);
        boolean busy = args.length > 5 && "busy".equals(args[5]);
        boolean mix = args.length > 5 && "mix".equals(args[5]);
        JsonObject item = depot < 0 ? null : plan.getAsJsonArray("depots").get(depot).getAsJsonObject();
        String url = item == null ? SourceManager.MERGED_URL : item.get("url").getAsString();
        String name = item == null ? SourceManager.MERGED_NAME : item.get("name").getAsString();
        StressTest.setScope(url);
        String error = null;
        for (int i = 0; i < 3; i++) if ((error = StressTest.load(url, name)) == null) break;
        JsonObject loaded = StressTest.object("msg", error == null ? "ok" : error);
        loaded.addProperty("sites", VodConfig.get().getSites().size());
        StressTest.write("depot", url, loaded);
        if (VodConfig.get().getSites().isEmpty()) return;
        dialog();
        // 片名輪流搜，和一般人一樣不會連續搜同一個
        for (int r = 0; r < rounds; r++) {
            for (int w = from; w < Math.min(words.size(), from + count); w++) {
                String word = words.get(w).getAsString();
                int seed = r * 100 + w;
                String next = words.get((w + 1) % words.size()).getAsString();
                int kind = (r + w) % 5;
                // mix：六成照原本的步驟，四成混入搜尋中的操作（每種最後一樣會搜完、瀏覽、播放）
                boolean mixed = mix && random(seed, 10) < 4;
                if (busy || mixed) StressTest.step("busy" + kind, word + "#" + r, () -> busy(kind, word, next, new Random(seed)));
                else StressTest.step("round", word + "#" + r, () -> round(word, new Random(seed)));
            }
        }
    }

    /** 站點在自己的程序裡開的視窗，要疊在主程式畫面上、拿得到按鍵、按返回能關掉（返回鍵由 ci_search.sh 送）。 */
    private static void dialog() {
        JsonObject out = new JsonObject();
        try {
            StressTest.backHome();
            SystemClock.sleep(1500);
            out.addProperty("before", focused());
            out.addProperty("screen", com.fongmi.android.tv.api.remote.SpiderRemote.site().testDialog());
            SystemClock.sleep(2000);
            out.addProperty("covered", !focused());
        } catch (Throwable e) {
            out.addProperty("error", String.valueOf(e));
        }
        StressTest.write("dialog", "", out);
        try {
            for (int i = 0; i < 45 && !focused(); i++) SystemClock.sleep(1000);
            StressTest.write("dialogClosed", "", StressTest.object("focus", String.valueOf(focused())));
            // 站點代理要能完整傳回內容：站點靠它找到本機伺服器的埠
            StressTest.write("proxy", "", StressTest.object("ck", com.github.catvod.net.OkHttp.string(com.fongmi.android.tv.server.Server.get().getAddress(true) + "/proxy?do=ck")));
        } catch (Throwable ignored) {
        }
    }

    private static boolean focused() throws Exception {
        return StressTest.onMain(() -> App.activity() != null && App.activity().getWindow().getDecorView().hasWindowFocus());
    }

    private static int random(int seed, int bound) {
        return new Random(seed * 31L + 7).nextInt(bound);
    }

    private static JsonObject round(String word, Random random) throws Exception {
        JsonObject out = new JsonObject();
        JsonArray issues = new JsonArray();
        out.add("issues", issues);
        StressTest.backHome();
        // 1. 從搜尋頁輸入片名、按搜尋
        if (!submit(word, issues)) return out;
        // 2. 等全部站點跑完
        if (!waitDone(out, issues)) return out;
        finish(out, issues, random);
        StressTest.backHome();
        return out;
    }

    /**
     * 搜尋還在跑就操作，更接近平常的用法：
     * 0 = 一邊搜一邊按方向鍵；1 = 搜到一半就打開影片，看完回來繼續；
     * 2 = 搜到一半返回，馬上改搜別的片，連續三次；3 = 搜到一半程式被關掉（站點元件弄當機時就是這樣），看系統重開後能不能接著搜；
     * 4 = 搜尋中什麼鍵都亂按一分鐘（方向、確定、返回、選單、切換列表樣式），再重新搜一次。
     */
    private static JsonObject busy(int kind, String word, String next, Random random) throws Exception {
        JsonObject out = new JsonObject();
        JsonArray issues = new JsonArray();
        out.add("issues", issues);
        StressTest.backHome();
        if (!submit(word, issues)) return out;
        if (kind == 2) {
            for (int i = 0; i < 3; i++) {
                SystemClock.sleep(500 + random.nextInt(6000));
                mash(random, 5, issues, new int[]{DOWN, RIGHT, UP});
                // 捲到下面時第一下返回是回到最上面，第二下才離開
                for (int j = 0; j < 3 && "CollectActivity".equals(StressTest.top()); j++) press(BACK, 900);
                if (!"SearchActivity".equals(StressTest.top())) {
                    issues.add("搜尋中按返回沒有回到搜尋頁：" + StressTest.top());
                    return out;
                }
                if (!submit(i % 2 == 0 ? next : word, issues)) return out;
            }
        } else if (kind == 4) {
            int[] keys = {DOWN, DOWN, DOWN, RIGHT, RIGHT, LEFT, UP, UP, OK, OK, BACK, 82};
            StringBuilder trail = new StringBuilder();
            String page = StressTest.top();
            for (long end = SystemClock.elapsedRealtime() + 60_000; SystemClock.elapsedRealtime() < end; ) {
                int code = keys[random.nextInt(keys.length)];
                long took = press(code, random.nextInt(3) == 0 ? 800 : 120);
                if (took > 2000) issues.add("亂按時反應超過 2 秒：" + took + " " + StressTest.top());
                String now = StressTest.top();
                if (!now.equals(page) && !now.isEmpty() && trail.length() < 600) trail.append(now.replace("Activity", "")).append(' ');
                if (!now.isEmpty()) page = now;
                // 到首頁就回搜尋頁繼續，不然下一個返回鍵會離開程式
                if ("HomeActivity".equals(now) && !submit(word, issues)) return out;
            }
            out.addProperty("trail", trail.toString());
            StressTest.backHome();
            if (!submit(next, issues)) return out;
        } else if (kind == 3) {
            SystemClock.sleep(3000 + random.nextInt(8000));
            if ("CollectActivity".equals(StressTest.top())) {
                StressTest.write("kill", word, new JsonObject());
                android.os.Process.killProcess(android.os.Process.myPid());
            }
            issues.add("還沒關閉就離開了結果頁：" + StressTest.top());
            return out;
        } else {
            // 有第一批結果就開始按
            for (int i = 0; i < 60 && gridCount() == 0 && !text().contains("已搜尋完畢"); i++) SystemClock.sleep(500);
            out.addProperty("firstResult", gridCount() > 0);
            mash(random, 50, issues, new int[]{DOWN, DOWN, RIGHT, RIGHT, LEFT, UP});
            if (kind == 1 && "CollectActivity".equals(StressTest.top()) && enterGrid()) {
                out.addProperty("openedAt", text());
                String chosen = focusName();
                play(out, issues, chosen, 9);
                if (!leavePlayer(issues, chosen)) return out;
                mash(random, 20, issues, new int[]{DOWN, RIGHT, LEFT, UP});
            }
        }
        if (!waitDone(out, issues)) return out;
        finish(out, issues, random);
        StressTest.backHome();
        return out;
    }

    private static void mash(Random random, int count, JsonArray issues, int[] mix) throws Exception {
        int lost = 0;
        for (int i = 0; i < count; i++) {
            long took = press(mix[random.nextInt(mix.length)], random.nextInt(4) == 0 ? 600 : 100);
            if (took > 2000) issues.add("搜尋中按鍵反應超過 2 秒：" + took);
            if (!"CollectActivity".equals(StressTest.top())) {
                issues.add("搜尋中按方向鍵離開了結果頁：" + StressTest.top());
                return;
            }
            if (focusName().isEmpty()) lost++;
        }
        if (lost > 0) issues.add("搜尋中焦點消失 " + lost + " 次");
    }

    /** 上一次是測試自己把程式關掉的：看系統有沒有回到搜尋結果頁並重新搜完。 */
    static void recover() throws Exception {
        JsonObject out = StressTest.object("kind", "killed");
        JsonArray issues = new JsonArray();
        out.add("issues", issues);
        long start = SystemClock.elapsedRealtime();
        String first = "";
        while (SystemClock.elapsedRealtime() - start < 30_000 && !"CollectActivity".equals(StressTest.top())) {
            if (first.isEmpty()) first = StressTest.top();
            SystemClock.sleep(200);
        }
        out.addProperty("first", first);
        out.addProperty("page", StressTest.top());
        out.addProperty("backMs", SystemClock.elapsedRealtime() - start);
        if (!"CollectActivity".equals(StressTest.top())) issues.add("程式被關掉後沒有回到結果頁：" + StressTest.top());
        else if (waitDone(out, issues)) finish(out, issues, new Random(1));
        out.addProperty("pss", 0);
        out.addProperty("threads", 0);
        out.addProperty("scope", "");
        StressTest.write("end", "killed" + System.currentTimeMillis(), out);
    }

    /** 真的離開那一頁了：換頁中途會有一小段沒有任何頁面在最前面，要持續 3 秒才算。 */
    private static boolean left(String page) {
        for (int i = 0; i < 6; i++) {
            String now = StressTest.top();
            if (page.equals(now)) return false;
            if (!now.isEmpty()) return true;
            SystemClock.sleep(500);
        }
        return true;
    }

    private static String text() throws Exception {
        String text = StressTest.onMain(StressTest::searchText);
        return text == null ? "" : text;
    }

    private static int gridCount() throws Exception {
        Integer count = StressTest.onMain(SearchStress::gridItems);
        return count == null ? 0 : count;
    }

    private static boolean submit(String word, JsonArray issues) throws Exception {
        if (!"SearchActivity".equals(StressTest.top())) StressTest.open(StressTest.intent("SearchActivity"));
        if (!StressTest.waitActivity("SearchActivity", 10_000)) issues.add("搜尋頁打不開");
        SystemClock.sleep(600);
        String typed = StressTest.onMain(() -> {
            Activity activity = App.activity();
            if (activity != null && find(activity, "keyword") instanceof TextView text) {
                text.setText(word);
                text.onEditorAction(android.view.inputmethod.EditorInfo.IME_ACTION_DONE);
                return "已輸入 " + text.getText();
            }
            return "沒輸入 " + activity;
        });
        if (!StressTest.waitActivity("CollectActivity", 10_000)) {
            issues.add("結果頁打不開：" + StressTest.top() + " " + typed + " " + StressTest.takeNotes());
            // 頁面開關的順序：看搜尋頁是不是中途又被換掉
            String trace = com.fongmi.android.tv.utils.LifeTrace.text();
            StressTest.write("trace", word, StressTest.object("text", trace.substring(Math.max(0, trace.length() - 1500))));
            return false;
        }
        return true;
    }

    private static boolean waitDone(JsonObject out, JsonArray issues) throws Exception {
        long start = SystemClock.elapsedRealtime();
        String text = "";
        while (SystemClock.elapsedRealtime() - start < SEARCH_LIMIT) {
            SystemClock.sleep(500);
            text = text();
            if (text.contains("已搜尋完畢") || left("CollectActivity")) break;
        }
        out.addProperty("result", text);
        out.addProperty("searchMs", SystemClock.elapsedRealtime() - start);
        if (!"CollectActivity".equals(StressTest.top())) {
            issues.add("搜尋中離開了結果頁：" + StressTest.top());
            return false;
        }
        if (!text.contains("已搜尋完畢")) issues.add("五分鐘還沒搜完");
        return true;
    }

    private static void finish(JsonObject out, JsonArray issues, Random random) throws Exception {
        String text = text();
        // 3. 方向鍵來回瀏覽
        if (!enterGrid()) {
            boolean empty = text.contains("，0 站有結果") || gridCount() == 0;
            out.addProperty("empty", empty);
            if (!empty) issues.add("按下鍵進不了結果：" + focusName());
            return;
        }
        browse(random, out, issues);
        // 4. 打開一部確認能播；這部放不出來就像一般人一樣退回去換一部，最多三部
        for (int i = 0; i < 3; i++) {
            if (!enterGrid()) {
                issues.add("回結果頁後選不到影片：" + focusName());
                break;
            }
            for (int j = random.nextInt(5); j > 0; j--) press(random.nextBoolean() ? RIGHT : DOWN, 120);
            enterGrid();
            String chosen = focusName();
            boolean played = play(out, issues, chosen, i);
            if (!leavePlayer(issues, chosen)) break;
            if (played) {
                out.addProperty("played", i + 1);
                break;
            }
        }
        if (!out.has("played")) issues.add("三部都放不出來");
    }

    /** 上下左右混著按，中間夾幾段連續快按；每按一下都檢查焦點還在不在。 */
    private static void browse(Random random, JsonObject out, JsonArray issues) throws Exception {
        java.util.Set<String> seen = new java.util.HashSet<>();
        int lost = 0;
        long slowest = 0;
        int[] mix = {DOWN, DOWN, DOWN, RIGHT, RIGHT, LEFT, UP};
        for (int i = 0; i < 40; i++) {
            int code = mix[random.nextInt(mix.length)];
            // 後半段多往上走，最後會回到上面的站點列再下來
            if (i > 25 && random.nextInt(3) == 0) code = UP;
            slowest = Math.max(slowest, press(code, 120));
            if (!"CollectActivity".equals(StressTest.top())) {
                issues.add("瀏覽時離開了結果頁：" + StressTest.top());
                return;
            }
            String name = focusName();
            if (name.isEmpty()) lost++;
            seen.add(name);
        }
        for (int code : new int[]{DOWN, UP, RIGHT, LEFT}) for (int i = 0; i < 12; i++) slowest = Math.max(slowest, press(code, 15));
        SystemClock.sleep(400);
        if (focusName().isEmpty()) lost++;
        // 切到另一個站點的分頁再回來
        for (int i = 0; i < 60 && inGrid(); i++) press(UP, 60);
        press(RIGHT, 400);
        press(RIGHT, 400);
        press(DOWN, 300);
        press(UP, 300);
        press(LEFT, 400);
        press(LEFT, 400);
        out.addProperty("seen", seen.size());
        out.addProperty("slowKeyMs", slowest);
        if (lost > 0) issues.add("焦點消失 " + lost + " 次");
        if (slowest > 2000) issues.add("按鍵反應超過 2 秒：" + slowest);
    }

    private static boolean play(JsonObject out, JsonArray issues, String chosen, int index) throws Exception {
        long start = SystemClock.elapsedRealtime();
        StressTest.takeNotes();
        press(OK, 200);
        if (!StressTest.waitActivity("VideoActivity", 10_000)) {
            issues.add("點了沒打開播放頁：" + chosen);
            return false;
        }
        boolean played = false;
        while (SystemClock.elapsedRealtime() - start < PLAY_LIMIT && !left("VideoActivity")) {
            SystemClock.sleep(500);
            long before = position();
            if (before <= 0) continue;
            SystemClock.sleep(3000);
            if (position() > before + 1000) {
                played = true;
                break;
            }
        }
        JsonObject info = StressTest.object("title", chosen);
        info.addProperty("ms", SystemClock.elapsedRealtime() - start);
        info.addProperty("played", played);
        info.addProperty("page", StressTest.top());
        String notes = StressTest.takeNotes();
        if (!played) info.addProperty("notes", notes);
        if (!played) info.addProperty("player", StressTest.onMain(SearchStress::playerState));
        info.addProperty("screen", StressTest.onMain(SearchStress::screenText));
        out.add("play" + index, info);
        return played;
    }

    /** 按返回鍵從播放頁回到搜尋結果頁，正常最多三下（關控制列、離開全螢幕、離開播放頁）。 */
    private static boolean leavePlayer(JsonArray issues, String chosen) throws Exception {
        for (int i = 0; i < 6; i++) {
            if ("CollectActivity".equals(StressTest.top())) {
                SystemClock.sleep(500);
                if (focusName().isEmpty()) issues.add("從播放頁回來後沒有焦點：" + chosen);
                return true;
            }
            if ("HomeActivity".equals(StressTest.top())) break;
            press(BACK, 900);
        }
        if ("CollectActivity".equals(StressTest.top())) return true;
        issues.add("從播放頁按返回沒有回到搜尋結果：" + StressTest.top());
        return false;
    }

    /** 放不出來時記下播放器的狀態，才分得出是沒資料、暫停、還是畫面定格。 */
    private static String playerState() {
        PlaybackService service = Server.get().getService();
        PlayerManager player = service == null ? null : service.player();
        if (player == null || player.getPlayer() == null) return "none";
        return "state=" + player.getPlaybackState() + " playing=" + player.isPlaying() + " ready=" + player.getPlayer().getPlayWhenReady()
                + " suppress=" + player.getPlayer().getPlaybackSuppressionReason() + " pos=" + player.getPosition() + "/" + player.getDuration()
                + " speed=" + player.getSpeed() + " size=" + player.getVideoWidth() + "x" + player.getVideoHeight() + " engine=" + player.getEngine() + " decode=" + player.getDecodeText();
    }

    private static long position() throws Exception {
        Long value = StressTest.onMain(() -> {
            PlaybackService service = Server.get().getService();
            PlayerManager player = service == null ? null : service.player();
            return player != null && player.isPlaying() ? player.getPosition() : 0L;
        });
        return value == null ? 0 : value;
    }

    // ---- 畫面 -----------------------------------------------------------------------------------

    /** 從站點列（或標題列）往下按到影片上。 */
    private static boolean enterGrid() throws Exception {
        for (int i = 0; i < 5; i++) {
            if (inGrid()) return true;
            press(DOWN, 300);
        }
        return inGrid();
    }

    private static boolean inGrid() throws Exception {
        return Boolean.TRUE.equals(StressTest.onMain(() -> {
            Activity activity = App.activity();
            View focus = activity == null ? null : activity.getCurrentFocus();
            View pager = activity == null ? null : find(activity, "pager");
            for (Object v = focus; v instanceof View view; v = view.getParent()) if (view == pager) return focus != pager && !(focus instanceof androidx.recyclerview.widget.RecyclerView);
            return false;
        }));
    }

    private static int gridItems() {
        Activity activity = App.activity();
        View pager = activity == null ? null : find(activity, "pager");
        return pager == null ? 0 : focusables(pager);
    }

    private static int focusables(View view) {
        if (!view.isShown()) return 0;
        int count = view.isFocusable() && !(view instanceof androidx.recyclerview.widget.RecyclerView) ? 1 : 0;
        if (view instanceof ViewGroup group) for (int i = 0; i < group.getChildCount(); i++) count += focusables(group.getChildAt(i));
        return count;
    }

    /** 目前焦點上的文字（片名、站點）；沒有焦點回傳空字串。 */
    private static String focusName() throws Exception {
        String name = StressTest.onMain(() -> {
            Activity activity = App.activity();
            View focus = activity == null ? null : activity.getCurrentFocus();
            if (focus == null) return "";
            StringBuilder text = new StringBuilder();
            texts(focus, text, 80);
            return text.length() == 0 ? focus.getClass().getSimpleName() : text.toString();
        });
        return name == null ? "" : name;
    }

    private static String screenText() {
        Activity activity = App.activity();
        StringBuilder text = new StringBuilder();
        if (activity != null) texts(activity.getWindow().getDecorView(), text, 200);
        return text.toString();
    }

    private static void texts(View view, StringBuilder out, int max) {
        if (!view.isShown() || out.length() > max) return;
        if (view instanceof TextView text && text.length() > 0) out.append(text.getText()).append('/');
        if (view instanceof ViewGroup group) for (int i = 0; i < group.getChildCount(); i++) texts(group.getChildAt(i), out, max);
    }

    private static View find(Activity activity, String id) {
        return activity.findViewById(activity.getResources().getIdentifier(id, "id", activity.getPackageName()));
    }

    /** @return 這一下按鍵處理了多久（毫秒） */
    private static long press(int code, long gap) {
        long start = SystemClock.elapsedRealtime();
        StressTest.send(code);
        long took = SystemClock.elapsedRealtime() - start;
        SystemClock.sleep(gap);
        return took;
    }
}
