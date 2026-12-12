package com.fongmi.android.tv.api.source;

import android.text.TextUtils;

import com.google.gson.annotations.SerializedName;

import java.util.ArrayList;
import java.util.List;

/**
 * 單一倉口的檢測結果與歷史紀錄。
 */
public class SourceHealth {

    public static final int HISTORY_SIZE = 10;

    @SerializedName("url")
    private String url;
    @SerializedName("name")
    private String name;
    @SerializedName("origin")
    private String origin;
    @SerializedName("ok")
    private boolean ok;
    @SerializedName("latency")
    private long latency;
    @SerializedName("sites")
    private int sites;
    @SerializedName("spider")
    private int spider;
    @SerializedName("lives")
    private int lives;
    @SerializedName("samplePass")
    private int samplePass;
    @SerializedName("sampleTotal")
    private int sampleTotal;
    @SerializedName("score")
    private int score;
    @SerializedName("error")
    private String error;
    @SerializedName("time")
    private long time;
    @SerializedName("history")
    private List<Boolean> history;
    @SerializedName("failStreak")
    private int failStreak;

    public static SourceHealth create(String url, String name, String origin) {
        SourceHealth item = new SourceHealth();
        item.url = url;
        item.name = name;
        item.origin = origin;
        return item;
    }

    public String getUrl() {
        return TextUtils.isEmpty(url) ? "" : url;
    }

    public String getName() {
        return TextUtils.isEmpty(name) ? getUrl() : name;
    }

    public void setName(String name) {
        if (!TextUtils.isEmpty(name)) this.name = name;
    }

    public String getOrigin() {
        return TextUtils.isEmpty(origin) ? "" : origin;
    }

    public void setOrigin(String origin) {
        this.origin = origin;
    }

    public boolean isOk() {
        return ok;
    }

    public long getLatency() {
        return latency;
    }

    public int getSites() {
        return sites;
    }

    /** 倉口設定裡的直播條目數（0 = 這個倉口沒有直播）。 */
    public int getLives() {
        return lives;
    }

    /**
     * 1 = 爬蟲 JAR 可下載，0 = 下載失敗，-1 = 無法或不需檢查。
     */
    public int getSpider() {
        return spider;
    }

    public int getSamplePass() {
        return samplePass;
    }

    public int getSampleTotal() {
        return sampleTotal;
    }

    public int getScore() {
        return score;
    }

    public String getError() {
        return TextUtils.isEmpty(error) ? "" : error;
    }

    public long getTime() {
        return time;
    }

    public int getFailStreak() {
        return failStreak;
    }

    public boolean isChecked() {
        return time > 0;
    }

    public List<Boolean> getHistory() {
        if (history == null) history = new ArrayList<>();
        return history;
    }

    public float getSuccessRate() {
        List<Boolean> items = getHistory();
        if (items.isEmpty()) return ok ? 1f : 0f;
        int pass = 0;
        for (Boolean item : items) if (Boolean.TRUE.equals(item)) pass++;
        return pass / (float) items.size();
    }

    /**
     * 把這次的檢測結果寫進來，保留歷史並重新計分。
     */
    public void apply(Result result) {
        this.ok = result.ok;
        this.latency = result.latency;
        this.sites = result.sites;
        this.lives = result.lives;
        this.spider = result.spider;
        this.samplePass = result.samplePass;
        this.sampleTotal = result.sampleTotal;
        this.error = result.error;
        this.time = System.currentTimeMillis();
        this.failStreak = result.ok ? 0 : failStreak + 1;
        List<Boolean> items = getHistory();
        items.add(result.ok);
        while (items.size() > HISTORY_SIZE) items.remove(0);
        this.score = computeScore();
    }

    /**
     * 評分（0–100）：
     * 必要條件：配置可下載解析且至少 1 個站點，否則 0 分。
     * 爬蟲 JAR 20%、站點抽檢 30%、回應速度 20%、歷史穩定度 30%。
     * 無法檢查的項目不計入分母。
     */
    int computeScore() {
        if (!ok) return 0;
        float total = 0;
        float weight = 0;
        if (spider >= 0) {
            total += 20f * spider;
            weight += 20f;
        }
        if (sampleTotal > 0) {
            total += 30f * samplePass / sampleTotal;
            weight += 30f;
        }
        float speed = latency <= 1000 ? 1f : latency >= 10000 ? 0f : 1f - (latency - 1000) / 9000f;
        total += 20f * speed;
        weight += 20f;
        total += 30f * getSuccessRate();
        weight += 30f;
        return Math.round(total / weight * 100f);
    }

    public static class Result {

        public boolean ok;
        public long latency;
        public int sites;
        public int lives;
        public int spider = -1;
        public int samplePass;
        public int sampleTotal;
        public String error;

        public static Result fail(long latency, String error) {
            Result result = new Result();
            result.ok = false;
            result.latency = latency;
            result.error = error;
            return result;
        }
    }
}
