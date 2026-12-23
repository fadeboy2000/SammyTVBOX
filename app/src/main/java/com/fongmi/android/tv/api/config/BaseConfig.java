package com.fongmi.android.tv.api.config;

import android.text.TextUtils;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.R;
import com.fongmi.android.tv.bean.Config;
import com.fongmi.android.tv.event.ConfigEvent;
import com.fongmi.android.tv.impl.Callback;
import com.fongmi.android.tv.server.Server;
import com.fongmi.android.tv.utils.Notify;
import com.fongmi.android.tv.utils.Task;
import com.fongmi.android.tv.utils.UrlUtil;
import com.github.catvod.bean.Header;
import com.github.catvod.bean.Proxy;
import com.github.catvod.net.OkHttp;
import com.github.catvod.utils.Json;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.io.InterruptedIOException;
import java.util.List;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

abstract class BaseConfig {

    public static final int VOD = 0;
    public static final int LIVE = 1;
    public static final int WALL = 2;

    private final AtomicInteger taskId = new AtomicInteger(0);

    protected boolean sync;
    protected volatile Config config;
    private volatile Future<?> future;

    protected abstract String getTag();

    protected abstract Config defaultConfig();

    protected abstract void load(Config config) throws Throwable;

    protected abstract boolean isLoaded();

    public synchronized void ensureLoaded() {
        try {
            if (isLoaded()) return;
            if (config == null) config = defaultConfig();
            Server.get().start();
            load(config);
        } catch (Throwable e) {
            e.printStackTrace();
        }
    }

    protected void postEvent() {
        ConfigEvent.common();
    }

    public boolean needSync(String url) {
        return sync || config == null || TextUtils.isEmpty(config.getUrl()) || url.equals(config.getUrl());
    }

    public Config getConfig() {
        return config == null ? defaultConfig() : config;
    }

    protected void setHeaders(List<Header> headers) {
        OkHttp.responseInterceptor().addAll(headers);
    }

    protected void setProxy(List<Proxy> proxy) {
        OkHttp.selector().addAll(proxy);
    }

    protected void setHosts(List<String> hosts) {
        OkHttp.dns().addAll(hosts);
    }

    /** 是否有一輪配置下載正在進行。 */
    public boolean isLoading() {
        return future != null && !future.isDone();
    }

    /** 這條執行緒正在跑哪一輪載入；不是由 {@link #loadConfig} 進來的（例如讀快取）沒有值。 */
    private final ThreadLocal<Integer> round = new ThreadLocal<>();

    /** 這條執行緒跑的載入已經被新一輪取代。 */
    protected boolean isStale() {
        Integer id = round.get();
        return id != null && id != taskId.get();
    }

    /**
     * 套用任何結果之前呼叫：已被新一輪取代就中止。
     * 只靠執行緒中斷不夠——下載 jar 的程式庫或站點可能把中斷吃掉，舊的一輪繼續跑完，
     * 連續換倉口時就會把舊倉的站點蓋到新倉上（網址是新的、站點是舊的）。
     */
    protected void checkRound() throws InterruptedIOException {
        if (isStale()) throw new InterruptedIOException("Canceled");
    }

    /** 作廢目前這一輪（馬上要載入另一份配置）。 */
    protected void invalidateRound() {
        taskId.incrementAndGet();
        Future<?> current = future;
        if (current != null && !current.isDone()) current.cancel(true);
    }

    public void load(Callback callback) {
        int id = taskId.incrementAndGet();
        if (future != null && !future.isDone()) future.cancel(true);
        future = Task.submitConfig(() -> loadConfig(id, config, callback));
        callback.start();
    }

    protected void loadConfig(int id, Config config, Callback callback) {
        try {
            round.set(id);
            if (isStale()) return;
            Server.get().start();
            OkHttp.cancel(getTag());
            if (skipWhenEmpty() && TextUtils.isEmpty(config.getUrl())) {
                // 沒有網址就不送請求（以前會在 OkHttp 丟 NullPointerException 再被外層接住）；結果與之前相同：回報空錯誤 + 發完成事件
                if (taskId.get() == id) App.post(() -> callback.error(""));
                return;
            }
            com.fongmi.android.tv.utils.problem.ProblemLog.event("config load " + getClass().getSimpleName() + " " + config.getUrl());
            load(config);
            if (taskId.get() != id) return;
            if (config.equals(this.config)) config.update();
            App.post(() -> Notify.showThird(config.getNotice()));
            App.post(callback::success);
        } catch (Throwable e) {
            e.printStackTrace();
            if (isCanceled(e)) return;
            if (taskId.get() != id) return;
            if (TextUtils.isEmpty(config.getUrl())) App.post(() -> callback.error(""));
            else {
                com.fongmi.android.tv.utils.problem.ProblemLog.report(com.fongmi.android.tv.utils.problem.ErrorCode.CONFIG_FAILED, null,
                        "kind", getClass().getSimpleName(), "url", config.getUrl(), "error", e.getClass().getSimpleName() + ": " + e.getMessage());
                App.post(() -> callback.error(Notify.getError(R.string.error_config_get, e)));
            }
        } finally {
            round.remove();
            if (taskId.get() == id) postEvent();
        }
    }

    /** 網址為空時直接略過、不發請求（目前只有直播用；點播的空網址另有 failover 判斷）。 */
    protected boolean skipWhenEmpty() {
        return false;
    }

    /**
     * 只有「被取消」才算取消：OkHttp 被 cancel（訊息 Canceled）、執行緒被中斷（換了一輪載入）。
     *
     * <p>網路逾時不算：{@link java.net.SocketTimeoutException} 和 OkHttp 的整體逾時
     * （InterruptedIOException("timeout")）都是 InterruptedIOException 的子類／實例，以前一律被當成取消，
     * 結果主倉逾時時不換備援倉、也不回報錯誤，畫面就停在載入中。</p>
     */
    protected boolean isCanceled(Throwable e) {
        if (Thread.currentThread().isInterrupted()) return true;
        Throwable t = e;
        for (int depth = 0; t != null && depth < 8; depth++, t = t.getCause()) {
            if ("Canceled".equals(t.getMessage())) return true;
            if (t instanceof InterruptedException) return true;
            if (isTimeout(t)) return false;
            if (t instanceof InterruptedIOException) return true;
        }
        return false;
    }

    static boolean isTimeout(Throwable t) {
        if (t instanceof java.net.SocketTimeoutException) return true;
        return t instanceof InterruptedIOException && "timeout".equalsIgnoreCase(String.valueOf(t.getMessage()));
    }

    protected JsonArray fetchArray(JsonObject object, String key) {
        return fetchArray(object, key, true);
    }

    /**
     * 解析 {@code headers / proxy / rules / doh} 这类「可以写成内联数组、也可以写成一个 URL」的字段。
     *
     * @param allowNetwork <b>false = 离线重建</b>（{@code VodConfig#loadFromCache}）：
     *                     只取内联数组，URL 形式的项直接跳过 —— 否则 {@link #fetch} 会在
     *                     <b>调用线程上同步下载</b>，而 loadFromCache 的调用链顶端是 Activity 主线程，
     *                     四项串行最坏 4×30s，表现就是「开机后画面一直不动」。
     *                     跳过不会丢规则：后台 {@code load()} 完成时会用 allowNetwork=true 重建一次，
     *                     URL 形式的规则那时补齐。
     */
    protected JsonArray fetchArray(JsonObject object, String key, boolean allowNetwork) {
        if (!object.has(key)) return new JsonArray();
        JsonElement element = object.get(key);
        if (element.isJsonObject()) return new JsonArray();
        if (element.isJsonPrimitive()) {
            // 整个字段就是一个 URL —— 离线态直接放弃
            if (!allowNetwork) return new JsonArray();
            element = fetch(element.getAsString());
        }
        JsonArray result = new JsonArray();
        for (JsonElement item : element.getAsJsonArray()) {
            if (item.isJsonPrimitive()) {
                // 数组里的每一项也是 URL
                if (!allowNetwork) continue;
                result.addAll(fetch(item.getAsString()));
            } else if (item.isJsonObject()) {
                result.add(item);
            }
        }
        return result;
    }

    private JsonArray fetch(String url) {
        try {
            JsonElement parsed = Json.parse(OkHttp.string(UrlUtil.convert(url)));
            return parsed.isJsonArray() ? parsed.getAsJsonArray() : new JsonArray();
        } catch (Exception e) {
            return new JsonArray();
        }
    }
}
