package com.fongmi.android.tv.api.source;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Intent;
import android.os.Debug;
import android.os.Looper;
import android.os.SystemClock;
import android.text.TextUtils;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.api.config.LiveConfig;
import com.fongmi.android.tv.api.config.VodConfig;
import com.fongmi.android.tv.api.loader.BaseLoader;
import com.fongmi.android.tv.bean.Config;
import com.fongmi.android.tv.bean.Result;
import com.fongmi.android.tv.bean.Site;
import com.fongmi.android.tv.bean.Vod;
import com.fongmi.android.tv.event.RefreshEvent;
import com.fongmi.android.tv.impl.Callback;
import com.fongmi.android.tv.player.PlayerManager;
import com.fongmi.android.tv.server.Server;
import com.fongmi.android.tv.service.PlaybackService;
import com.fongmi.android.tv.utils.ThreadWatch;
import com.github.catvod.net.OkHttp;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 伺服器（CI 模擬器）用的操作壓力測試：照使用者的操作順序，真的打開首頁、分類、播放頁、搜尋頁、直播，
 * 一個倉口一個倉口、一個站點一個站點地跑，並記下卡頓、失敗、記憶體與執行緒數。
 *
 * <p>只有電腦用 adb 設了系統屬性 {@code debug.sammytv.stress} 才會啟動（一般裝置沒有這個值，App 自己也設不了）。
 * 值的格式：{@code 從第幾個倉口|幾個|每個倉口幾站|總倉口從第幾站（-1 不測）|總倉口測幾站}（見 scripts/ci_stress.sh）。</p>
 *
 * <p>每一步開始與結束各寫一行到外部檔案目錄的 stress.jsonl（同步落盤）。程式被關掉後重新打開時，
 * 從最後一個「開始了但沒結束」的步驟之後接著跑，那一步就是讓程式關掉的步驟。</p>
 */
public final class StressTest {

    private static final String PROP = "debug.sammytv.stress";
    private static final String LIST = "https://raw.githubusercontent.com/fadeboy2000/SammyTVBOX/sources/healthy.json";
    private static final String UI = "com.fongmi.android.tv.ui.activity.";
    private static final long HOME_WAIT = 35_000;
    private static final long PLAY_WAIT = 60_000;
    private static final long SEARCH_WAIT = 90_000;
    private static final String[] WORDS = {"庆余年", "哆啦A梦", "复仇者联盟"};

    private static File log;
    /** 之前（程式被關掉以前）已經開始過／已經結束的步驟。 */
    private static final java.util.Set<String> begun = new java.util.HashSet<>();
    private static final java.util.Set<String> ended = new java.util.HashSet<>();
    private static final java.util.Map<String, Integer> reloads = new java.util.HashMap<>();
    private static String scope = "";
    private static volatile String now = "";

    private StressTest() {
    }

    public static boolean isEnabled() {
        return !TextUtils.isEmpty(prop());
    }

    private static String prop() {
        try {
            return (String) Class.forName("android.os.SystemProperties").getMethod("get", String.class).invoke(null, PROP);
        } catch (Throwable e) {
            return "";
        }
    }

    /** App 啟動時呼叫；沒有設系統屬性就什麼都不做。 */
    public static void maybeStart() {
        String value = prop();
        if (TextUtils.isEmpty(value)) return;
        Thread thread = new Thread(() -> {
            try {
                run(value.split("\\|"));
            } catch (Throwable e) {
                e.printStackTrace();
                write("error", "driver", object("msg", android.util.Log.getStackTraceString(e)));
            }
        }, "StressTest");
        thread.start();
        watchMain();
    }

    private static void run(String[] args) throws Exception {
        File dir = App.get().getExternalFilesDir(null);
        log = new File(dir, "stress.jsonl");
        File done = new File(dir, "stress.done");
        if (done.exists()) return;
        String last = readProgress();
        if ("kill".equals(last)) SearchStress.recover();
        if (!"CollectActivity".equals(top())) waitActivity("HomeActivity", 60_000);
        SystemClock.sleep(5000);
        if ("S".equals(args[0]) || "O".equals(args[0])) {
            if ("O".equals(args[0])) OperationStress.run(args, dir);
            else SearchStress.run(args, dir);
            write("done", "", new JsonObject());
            Files.write(done.toPath(), new byte[0]);
            return;
        }
        List<String[]> depots = depots(Integer.parseInt(args[0]), Integer.parseInt(args[1]));
        int perDepot = Integer.parseInt(args[2]);
        for (String[] depot : depots) depot(depot, perDepot, 0);
        if (args.length > 4 && Integer.parseInt(args[3]) >= 0) {
            // 總倉口：每台模擬器各分到一段，合起來就是全部站點
            String other = depots.isEmpty() ? SourceManager.MERGED_URL : depots.get(0)[0];
            depot(new String[]{SourceManager.MERGED_URL, SourceManager.MERGED_NAME}, Integer.parseInt(args[4]), Integer.parseInt(args[3]));
            rapid(other);
        }
        write("done", "", new JsonObject());
        Files.write(done.toPath(), new byte[0]);
    }

    private static List<String[]> depots(int from, int count) {
        List<String[]> items = new ArrayList<>();
        JsonArray urls = JsonParser.parseString(OkHttp.string(LIST)).getAsJsonObject().getAsJsonArray("urls");
        for (int i = from; i < Math.min(urls.size(), from + count); i++) {
            JsonObject item = urls.get(i).getAsJsonObject();
            items.add(new String[]{item.get("url").getAsString(), item.has("name") ? item.get("name").getAsString() : ""});
        }
        return items;
    }

    // ---- 一個倉口 -------------------------------------------------------------------------------

    private static void depot(String[] depot, int count, int offset) throws Exception {
        // 接著跑時，前面的步驟都跳過，但倉口要真的載回來
        String url = depot[0];
        scope = url + "@" + offset;
        // 載入這個倉口時程式就被關掉過、或重載太多次：整個倉口略過
        String key = scope + "|depot|" + url;
        if (begun.contains(key) && !ended.contains(key) || reloads.getOrDefault(scope, 0) > 8) return;
        if (ended.contains(scope + "|live|")) return;
        boolean loaded = step("depot", url, () -> {
            JsonObject out = new JsonObject();
            String error = load(url, depot[1]);
            out.addProperty("ok", error == null);
            if (error != null) out.addProperty("msg", error);
            out.addProperty("sites", VodConfig.get().getSites().size());
            return out;
        });
        if (!loaded) {
            write("reload", scope, new JsonObject());
            if (load(url, depot[1]) != null) return;
        }
        List<Site> sites = pick(VodConfig.get().getSites(), count, offset);
        for (Site site : sites) {
            AtomicReference<Vod> vod = new AtomicReference<>();
            step("home", site.getKey() + " " + site.getName(), () -> home(site, vod));
            Vod item = vod.get();
            if (item != null) step("play", site.getKey() + " " + item.getName(), () -> play(site, item));
        }
        String word = WORDS[Math.floorMod(url.hashCode(), WORDS.length)];
        step("search", word, () -> search(word));
        step("live", "", StressTest::live);
    }

    /** 平均挑幾個站點（offset 用在總倉口分段）。 */
    private static List<Site> pick(List<Site> all, int count, int offset) {
        List<Site> items = new ArrayList<>();
        if (offset > 0 || all.size() <= count) {
            for (int i = offset; i < Math.min(all.size(), offset + count); i++) items.add(all.get(i));
            return items;
        }
        for (int i = 0; i < count; i++) items.add(all.get((int) ((long) i * all.size() / count)));
        return items;
    }

    static String load(String url, String name) throws Exception {
        CountDownLatch latch = new CountDownLatch(1);
        AtomicReference<String> error = new AtomicReference<>("timeout");
        App.post(() -> VodConfig.load(Config.find(url, name, 0), new Callback() {
            @Override
            public void success() {
                error.set(null);
                latch.countDown();
            }

            @Override
            public void error(String msg) {
                error.set("error: " + msg);
                latch.countDown();
            }
        }));
        if (!latch.await(120, TimeUnit.SECONDS)) {
            StringBuilder stacks = new StringBuilder();
            for (java.util.Map.Entry<Thread, StackTraceElement[]> e : Thread.getAllStackTraces().entrySet()) {
                if (!e.getKey().getName().startsWith("pool-") || stacks.length() > 12_000) continue;
                stacks.append("## ").append(e.getKey().getName()).append('\n');
                for (int i = 0; i < Math.min(14, e.getValue().length); i++) stacks.append(e.getValue()[i]).append('\n');
            }
            write("threads", url, object("stack", stacks.toString()));
        }
        SystemClock.sleep(1500);
        return error.get();
    }

    /** 換到這個站點，等首頁真的畫出內容，再自己讀一次拿片子去播。 */
    private static JsonObject home(Site site, AtomicReference<Vod> vod) throws Exception {
        JsonObject out = new JsonObject();
        backHome();
        long start = SystemClock.elapsedRealtime();
        App.post(() -> VodConfig.get().setHome(site));
        FutureTask<Result> task = new FutureTask<>(() -> {
            Result result = com.fongmi.android.tv.api.remote.SpiderRemote.inBackground(() -> com.fongmi.android.tv.api.SiteApi.homeContent(site));
            if (result.getList().isEmpty() && !result.getTypes().isEmpty()) {
                Result page = com.fongmi.android.tv.api.remote.SpiderRemote.inBackground(() -> com.fongmi.android.tv.api.SiteApi.categoryContent(site.getKey(), result.getTypes().get(0).getTypeId(), "1", false, new java.util.HashMap<>()));
                result.setList(page.getList());
            }
            return result;
        });
        new Thread(task, "StressHome").start();
        try {
            Result result = task.get(HOME_WAIT, TimeUnit.MILLISECONDS);
            out.addProperty("ms", SystemClock.elapsedRealtime() - start);
            out.addProperty("types", result.getTypes().size());
            out.addProperty("items", result.getList().size());
            if (result.hasMsg()) out.addProperty("msg", result.getMsg());
            for (Vod item : result.getList()) {
                if (TextUtils.isEmpty(item.getId()) || item.isFolder() || item.isAction()) continue;
                vod.set(item);
                break;
            }
        } catch (java.util.concurrent.TimeoutException e) {
            task.cancel(true);
            out.addProperty("msg", "timeout");
        } catch (java.util.concurrent.ExecutionException e) {
            out.addProperty("msg", String.valueOf(e.getCause()));
        }
        // 畫面自己也在載入同一個首頁：等轉圈結束
        long limit = start + HOME_WAIT;
        while (SystemClock.elapsedRealtime() < limit && spinning()) SystemClock.sleep(500);
        out.addProperty("uiMs", SystemClock.elapsedRealtime() - start);
        out.addProperty("spinning", spinning());
        // 首頁上下左右按幾下（跟使用者看首頁一樣）
        for (int key : new int[]{20, 20, 22, 22, 20, 19, 21}) key(key);
        return out;
    }

    /** 目前畫面有沒有看得到的轉圈。 */
    static boolean spinning() throws Exception {
        return Boolean.TRUE.equals(onMain(() -> {
            Activity activity = App.activity();
            return activity != null && hasProgress(activity.getWindow().getDecorView());
        }));
    }

    private static boolean hasProgress(android.view.View view) {
        if (!view.isShown()) return false;
        String name = view.getClass().getSimpleName();
        if (view instanceof android.widget.ProgressBar bar && bar.isIndeterminate() || name.contains("CircularProgress")) return true;
        if (view instanceof android.view.ViewGroup group) for (int i = 0; i < group.getChildCount(); i++) if (hasProgress(group.getChildAt(i))) return true;
        return false;
    }

    private static JsonObject play(Site site, Vod item) throws Exception {
        JsonObject out = new JsonObject();
        long start = SystemClock.elapsedRealtime();
        Intent intent = intent("VideoActivity");
        intent.putExtra("key", site.getKey());
        intent.putExtra("id", item.getId());
        intent.putExtra("name", item.getName());
        open(intent);
        out.addProperty("opened", waitActivity("VideoActivity", 10_000));
        long limit = start + PLAY_WAIT;
        boolean playing = false;
        while (SystemClock.elapsedRealtime() < limit && !playing) {
            SystemClock.sleep(500);
            playing = Boolean.TRUE.equals(onMain(() -> {
                PlaybackService service = Server.get().getService();
                PlayerManager player = service == null ? null : service.player();
                return player != null && player.isPlaying() && player.getPosition() > 0;
            }));
            if (!"VideoActivity".equals(top())) break;
        }
        out.addProperty("playing", playing);
        out.addProperty("ms", SystemClock.elapsedRealtime() - start);
        out.addProperty("top", top());
        // 播放中會按的鍵：確定、下、右、右、返回鍵由 backHome 處理
        for (int key : new int[]{23, 23, 20, 22, 21, 19}) key(key);
        SystemClock.sleep(2000);
        backHome();
        out.addProperty("back", top());
        return out;
    }

    private static JsonObject search(String word) throws Exception {
        JsonObject out = new JsonObject();
        long start = SystemClock.elapsedRealtime();
        Intent intent = intent("CollectActivity");
        intent.putExtra("keyword", word);
        open(intent);
        out.addProperty("opened", waitActivity("CollectActivity", 10_000));
        String last = "";
        long limit = start + SEARCH_WAIT;
        while (SystemClock.elapsedRealtime() < limit) {
            SystemClock.sleep(1000);
            String text = onMain(StressTest::searchText);
            if (text != null && !text.isEmpty()) last = text;
            if (!"CollectActivity".equals(top())) break;
            if (last.contains("已搜尋完畢")) break;
        }
        out.addProperty("result", last);
        out.addProperty("ms", SystemClock.elapsedRealtime() - start);
        out.addProperty("top", top());
        for (int key : new int[]{20, 20, 22, 20, 19}) key(key);
        backHome();
        out.addProperty("back", top());
        return out;
    }

    static String searchText() {
        Activity activity = App.activity();
        if (activity == null) return "";
        int id = activity.getResources().getIdentifier("result", "id", activity.getPackageName());
        android.view.View view = activity.findViewById(id);
        return view instanceof android.widget.TextView text ? text.getText().toString() : "";
    }

    private static JsonObject live() throws Exception {
        JsonObject out = new JsonObject();
        out.addProperty("lives", LiveConfig.get().getLives().size());
        if (LiveConfig.get().getLives().isEmpty()) return out;
        long start = SystemClock.elapsedRealtime();
        open(intent("LiveActivity"));
        out.addProperty("opened", waitActivity("LiveActivity", 10_000));
        boolean playing = false;
        while (SystemClock.elapsedRealtime() - start < 45_000 && !playing) {
            SystemClock.sleep(500);
            playing = Boolean.TRUE.equals(onMain(() -> {
                PlaybackService service = Server.get().getService();
                return service != null && service.player().isPlaying();
            }));
        }
        out.addProperty("playing", playing);
        out.addProperty("ms", SystemClock.elapsedRealtime() - start);
        // 連續換台
        for (int i = 0; i < 6; i++) {
            key(20);
            SystemClock.sleep(700);
        }
        SystemClock.sleep(3000);
        out.addProperty("top", top());
        backHome();
        out.addProperty("back", top());
        return out;
    }

    // ---- 快速連續操作 ---------------------------------------------------------------------------

    private static void rapid(String other) throws Exception {
        List<Site> sites = VodConfig.get().getSites();
        step("rapid-site", "30", () -> {
            for (int i = 0; i < 30 && !sites.isEmpty(); i++) {
                Site site = sites.get(i * 7 % sites.size());
                App.post(() -> VodConfig.get().setHome(site));
                SystemClock.sleep(250);
            }
            SystemClock.sleep(8000);
            return new JsonObject();
        });
        step("rapid-refresh", "20", () -> {
            for (int i = 0; i < 20; i++) {
                App.post(RefreshEvent::home);
                SystemClock.sleep(200);
            }
            SystemClock.sleep(5000);
            return new JsonObject();
        });
        step("rapid-search", "8", () -> {
            for (int i = 0; i < 8; i++) {
                Intent intent = intent("CollectActivity");
                intent.putExtra("keyword", WORDS[i % WORDS.length]);
                open(intent);
                SystemClock.sleep(3000);
                backHome();
            }
            return new JsonObject();
        });
        step("rapid-play", "12", () -> {
            Site site = VodConfig.get().getHome();
            for (int i = 0; i < 12; i++) {
                Intent intent = intent("VideoActivity");
                intent.putExtra("key", site.getKey());
                intent.putExtra("id", "stress-" + i);
                intent.putExtra("name", WORDS[i % WORDS.length]);
                open(intent);
                SystemClock.sleep(1000 + 400L * (i % 4));
                backHome();
            }
            return new JsonObject();
        });
        step("rapid-page", "all", () -> {
            for (String page : new String[]{"SettingActivity", "HistoryActivity", "KeepActivity", "SearchActivity", "CloudAccountActivity", "GuideActivity", "SettingPlayerActivity", "SettingDecodeActivity", "SettingDanmakuActivity", "SettingPreloadActivity", "PushActivity", "SiteManageActivity", "ElderSettingsActivity", "ElderLockActivity"}) {
                for (int i = 0; i < 3; i++) {
                    open(intent(page));
                    SystemClock.sleep(900);
                    for (int key : new int[]{20, 20, 22, 19}) key(key);
                    backHome();
                }
            }
            return new JsonObject();
        });
        step("rapid-depot", "6", () -> {
            String[] urls = {SourceManager.MERGED_URL, other, SourceManager.MERGED_URL};
            for (int i = 0; i < 6; i++) {
                String url = urls[i % urls.length];
                App.post(() -> VodConfig.load(Config.find(url, "", 0), new Callback() {
                }));
                SystemClock.sleep(700);
            }
            SystemClock.sleep(20_000);
            JsonObject out = new JsonObject();
            out.addProperty("sites", VodConfig.get().getSites().size());
            out.addProperty("url", VodConfig.getUrl());
            return out;
        });
    }

    // ---- 工具 -----------------------------------------------------------------------------------

    static Intent intent(String name) {
        Intent intent = new Intent();
        intent.setComponent(new ComponentName(App.get(), UI + name));
        return intent;
    }

    static void open(Intent intent) {
        App.post(() -> {
            try {
                Activity activity = App.activity();
                if (activity != null) activity.startActivity(intent);
                else App.get().startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            } catch (android.content.ActivityNotFoundException ignored) {
                // 手機版沒有這一頁
            }
        });
        SystemClock.sleep(300);
    }

    /** 按返回鍵回到首頁；按 8 次還回不去就記下來並直接打開首頁。 */
    static void backHome() throws Exception {
        for (int i = 0; i < 8; i++) {
            // 換頁中途沒有任何頁面在最前面：等它換完，不然這一下返回鍵會按到首頁而離開程式
            for (int j = 0; j < 25 && top().isEmpty(); j++) SystemClock.sleep(200);
            if ("HomeActivity".equals(top())) return;
            key(4);
            SystemClock.sleep(700);
        }
        if ("HomeActivity".equals(top())) return;
        JsonObject info = object("step", now);
        info.addProperty("windows", onMain(com.fongmi.android.tv.utils.CloudLoginWatcher::describe));
        // 直接呼叫返回處理：這樣就離得開 = 按鍵沒送到返回處理；還是離不開 = 頁面自己攔住了
        String before = top();
        onMain(() -> {
            if (App.activity() instanceof androidx.activity.ComponentActivity activity) activity.getOnBackPressedDispatcher().onBackPressed();
            return null;
        });
        SystemClock.sleep(1200);
        info.addProperty("direct", top());
        write("stuck", before, info);
        if ("HomeActivity".equals(top())) return;
        open(intent("HomeActivity").addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP));
        waitActivity("HomeActivity", 10_000);
    }

    private static final android.app.Instrumentation input = new android.app.Instrumentation();

    /** 送一個遙控器按鍵：和真的遙控器一樣送到目前有焦點的視窗（含對話框）；焦點不在自己身上時系統會拒絕，略過。 */
    static void key(int code) {
        send(code);
        SystemClock.sleep(250);
    }

    /** 最近按過的鍵，發生事情時一起記下來。 */
    private static final java.util.Deque<Integer> keys = new java.util.concurrent.ConcurrentLinkedDeque<>();

    /** 測試時記下一件值得注意的事（平常什麼都不做）。 */
    public static void event(String name) {
        if (log == null) return;
        JsonObject out = object("step", now);
        out.addProperty("keys", keys.toString());
        write("event", name, out);
    }

    static void send(int code) {
        keys.addLast(code);
        if (keys.size() > 15) keys.pollFirst();
        try {
            input.sendKeyDownUpSync(code);
        } catch (Throwable ignored) {
        }
    }

    /** 按住不放：和遙控器一樣，先送一次按下，再連續送重複的按下，最後放開。 */
    static void hold(int code, long ms) {
        keys.addLast(-code);
        if (keys.size() > 15) keys.pollFirst();
        long down = SystemClock.uptimeMillis();
        try {
            for (int repeat = 0; repeat == 0 || SystemClock.uptimeMillis() - down < ms; repeat++) {
                int flags = repeat == 1 ? android.view.KeyEvent.FLAG_LONG_PRESS : 0;
                input.sendKeySync(new android.view.KeyEvent(down, SystemClock.uptimeMillis(), android.view.KeyEvent.ACTION_DOWN, code, repeat, 0, -1, 0, flags));
                SystemClock.sleep(repeat == 0 ? 400 : 50);
            }
            input.sendKeySync(new android.view.KeyEvent(down, SystemClock.uptimeMillis(), android.view.KeyEvent.ACTION_UP, code, 0));
        } catch (Throwable ignored) {
        }
    }

    /** 手指點一下或滑一下（起點與終點相同就是點）；目前最上面不是自己的視窗時系統會拒絕，略過。 */
    static void touch(float x1, float y1, float x2, float y2) {
        long down = SystemClock.uptimeMillis();
        try {
            motion(down, android.view.MotionEvent.ACTION_DOWN, x1, y1);
            if (x1 != x2 || y1 != y2) for (int i = 1; i <= 8; i++) {
                motion(down, android.view.MotionEvent.ACTION_MOVE, x1 + (x2 - x1) * i / 8, y1 + (y2 - y1) * i / 8);
                SystemClock.sleep(12);
            }
            motion(down, android.view.MotionEvent.ACTION_UP, x2, y2);
        } catch (Throwable ignored) {
        }
    }

    private static void motion(long down, int action, float x, float y) {
        android.view.MotionEvent event = android.view.MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, y, 0);
        event.setSource(android.view.InputDevice.SOURCE_TOUCHSCREEN);
        input.sendPointerSync(event);
        event.recycle();
    }

    /** 測試時記下畫面跳過的提示（換線路、換站點的原因）；平常不記。 */
    private static StringBuffer notes;

    public static void note(String text) {
        StringBuffer out = notes;
        if (out != null && text != null && out.length() < 1500) out.append(text.replace('\n', ' ')).append(" | ");
    }

    static String takeNotes() {
        StringBuffer old = notes;
        notes = new StringBuffer();
        return old == null ? "" : old.toString();
    }

    static void setScope(String value) {
        scope = value;
    }

    static String top() {
        Activity activity = App.activity();
        return activity == null ? "" : activity.getClass().getSimpleName();
    }

    static boolean waitActivity(String name, long wait) {
        long end = SystemClock.elapsedRealtime() + wait;
        while (SystemClock.elapsedRealtime() < end) {
            if (name.equals(top())) return true;
            SystemClock.sleep(200);
        }
        return false;
    }

    static <T> T onMain(Callable<T> callable) throws Exception {
        FutureTask<T> task = new FutureTask<>(callable);
        App.post(task);
        try {
            return task.get(20, TimeUnit.SECONDS);
        } catch (java.util.concurrent.TimeoutException e) {
            return null;
        }
    }

    // ---- 卡頓偵測：主執行緒超過 1.5 秒沒回應就記下它當時在做什麼 ----------------------------------

    private static void watchMain() {
        Thread thread = new Thread(() -> {
            while (true) {
                CountDownLatch latch = new CountDownLatch(1);
                long start = SystemClock.uptimeMillis();
                App.post(latch::countDown);
                try {
                    if (!latch.await(1500, TimeUnit.MILLISECONDS)) {
                        StringBuilder stack = new StringBuilder();
                        for (StackTraceElement e : Looper.getMainLooper().getThread().getStackTrace()) {
                            stack.append(e).append('\n');
                            if (stack.length() > 3000) break;
                        }
                        latch.await();
                        JsonObject out = object("step", now);
                        out.addProperty("ms", SystemClock.uptimeMillis() - start);
                        out.addProperty("stack", stack.toString());
                        write("stall", top(), out);
                    }
                    Thread.sleep(300);
                } catch (InterruptedException e) {
                    return;
                }
            }
        }, "StressWatch");
        thread.setPriority(Thread.MAX_PRIORITY);
        thread.setDaemon(true);
        thread.start();
    }

    // ---- 進度檔 ---------------------------------------------------------------------------------

    /** @return true = 這一步這次真的跑了；false = 之前跑過，跳過 */
    static boolean step(String kind, String name, Callable<JsonObject> body) {
        String key = scope + "|" + kind + "|" + name;
        if (begun.contains(key)) return false;
        now = kind + " " + name;
        write("begin", name, tag(kind));
        JsonObject out;
        long start = SystemClock.elapsedRealtime();
        try {
            out = body.call();
        } catch (Throwable e) {
            out = new JsonObject();
            out.addProperty("exception", android.util.Log.getStackTraceString(e));
        }
        out.addProperty("kind", kind);
        out.addProperty("scope", scope);
        out.addProperty("took", SystemClock.elapsedRealtime() - start);
        out.addProperty("pss", Debug.getPss() / 1024);
        out.addProperty("native", Debug.getNativeHeapAllocatedSize() >> 20);
        Runtime runtime = Runtime.getRuntime();
        out.addProperty("java", (runtime.totalMemory() - runtime.freeMemory()) >> 20);
        out.addProperty("threads", ThreadWatch.count());
        int[] counts = BaseLoader.get().counts();
        out.addProperty("spiders", counts[0] + "/" + counts[1] + "/" + counts[2]);
        write("end", name, out);
        return true;
    }

    /** @return 最後一筆紀錄的種類 */
    private static String readProgress() {
        String last = "";
        try {
            if (!log.exists()) return last;
            for (String line : Files.readAllLines(log.toPath())) {
                try {
                    JsonObject item = JsonParser.parseString(line).getAsJsonObject();
                    String ev = item.get("ev").getAsString();
                    last = ev;
                    if (ev.equals("reload")) reloads.merge(item.get("name").getAsString(), 1, Integer::sum);
                    if (!ev.equals("begin") && !ev.equals("end")) continue;
                    String key = item.get("scope").getAsString() + "|" + item.get("kind").getAsString() + "|" + item.get("name").getAsString();
                    (ev.equals("begin") ? begun : ended).add(key);
                } catch (Throwable ignored) {
                }
            }
            write("restart", "", object("after", String.valueOf(begun.size())));
        } catch (Throwable e) {
            e.printStackTrace();
        }
        return last;
    }

    static JsonObject object(String key, String value) {
        JsonObject object = new JsonObject();
        object.addProperty(key, value);
        return object;
    }

    private static JsonObject tag(String kind) {
        JsonObject object = object("kind", kind);
        object.addProperty("scope", scope);
        return object;
    }

    static synchronized void write(String event, String name, JsonObject body) {
        if (log == null) return;
        body.addProperty("ev", event);
        body.addProperty("name", name);
        body.addProperty("t", System.currentTimeMillis());
        try (FileOutputStream out = new FileOutputStream(log, true)) {
            out.write((body + "\n").getBytes(StandardCharsets.UTF_8));
            out.getFD().sync();
        } catch (Throwable e) {
            e.printStackTrace();
        }
    }
}
