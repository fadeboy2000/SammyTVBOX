package com.fongmi.android.tv.bean;

import android.text.TextUtils;
import android.view.View;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.media3.common.C;
import androidx.room.Entity;
import androidx.room.PrimaryKey;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.Constant;
import com.fongmi.android.tv.R;
import com.fongmi.android.tv.api.config.VodConfig;
import com.fongmi.android.tv.db.AppDatabase;
import com.fongmi.android.tv.impl.Diffable;
import com.fongmi.android.tv.utils.SiteVisibility;
import com.fongmi.android.tv.utils.Task;
import com.google.gson.annotations.SerializedName;
import com.google.gson.reflect.TypeToken;

import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.TimeUnit;

@Entity
public class History implements Diffable<History> {

    @NonNull
    @PrimaryKey
    @SerializedName("key")
    private String key;
    @SerializedName("vodPic")
    private String vodPic;
    @SerializedName("vodName")
    private String vodName;
    @SerializedName("vodFlag")
    private String vodFlag;
    @SerializedName("vodRemarks")
    private String vodRemarks;
    @SerializedName("episodeUrl")
    private String episodeUrl;
    @SerializedName("revSort")
    private boolean revSort;
    @SerializedName("revPlay")
    private boolean revPlay;
    @SerializedName("createTime")
    private long createTime;
    @SerializedName("opening")
    private long opening;
    @SerializedName("ending")
    private long ending;
    @SerializedName("position")
    private long position;
    @SerializedName("duration")
    private long duration;
    @SerializedName("speed")
    private float speed;
    @SerializedName("scale")
    private int scale;
    @SerializedName("cid")
    private int cid;

    private transient long saveTime;

    public History() {
        this.speed = 1;
        this.scale = -1;
        this.ending = C.TIME_UNSET;
        this.opening = C.TIME_UNSET;
        this.position = C.TIME_UNSET;
        this.duration = C.TIME_UNSET;
    }

    public static History objectFrom(String str) {
        return App.gson().fromJson(str, History.class);
    }

    public static List<History> arrayFrom(String str) {
        Type listType = TypeToken.getParameterized(List.class, History.class).getType();
        List<History> items = App.gson().fromJson(str, listType);
        return items == null ? Collections.emptyList() : items;
    }

    /**
     * 觀看紀錄列表：<b>所有倉口</b>的紀錄一起顯示（Mina 2026-12-12：換倉口後紀錄不能不見）。
     *
     * <p>紀錄本來就是按倉口（cid）分開存的，自動換倉口 / 按「換倉口」之後只看得到新倉口的紀錄，
     * 看起來像被清掉。現在列表合併所有倉口，同一部片只留最新一筆，最多 60 筆。
     * 點到其他倉口的紀錄時由 {@code utils.HistoryOpen} 先切回那個倉口再播放。</p>
     *
     * <p>開機自動續播仍用 {@link #getCurrent()}（只看目前倉口），避免一開機就自動切倉口。</p>
     */
    public static List<History> get() {
        try {
            List<History> all = AppDatabase.get().getHistoryDao().findAll(System.currentTimeMillis() - Constant.HISTORY_TIME);
            if (all == null || all.isEmpty()) return getCurrent();
            int cid = VodConfig.getCid();
            java.util.Set<String> disabled = SiteVisibility.disabledSnapshot();
            java.util.Set<String> names = new java.util.HashSet<>();
            List<History> items = new ArrayList<>();
            for (History item : all) {
                if (item.getCid() == cid && disabled.contains(item.getSiteKey())) continue;
                String name = item.getVodName() == null ? "" : item.getVodName().trim();
                if (!name.isEmpty() && !names.add(name)) continue;
                items.add(item);
                if (items.size() >= 60) break;
            }
            return items;
        } catch (Throwable e) {
            e.printStackTrace();
            return getCurrent();
        }
    }

    /** 只取目前倉口的紀錄（舊行為）：開機自動續播、同步、系統瀏覽用。 */
    public static List<History> getCurrent() {
        return get(VodConfig.getCid());
    }

    /**
     * 历史记录：<b>剔除「用户已关掉的站源」的记录</b>。
     *
     * <p>2026-10-27：站源由用户在「选择能看的站」里决定。关掉的源在首页/搜索/换源里都看不到，
     * 历史里却还留着它的记录 —— 点进去只会撞进一个取不到内容的空详情页，等于给老人挖坑。
     * 所以这里一并隐藏。{@code siteKey} 为空的旧记录一律保留（不能因为缺字段就吞掉用户的历史）。</p>
     *
     * <p>副作用（符合预期）：开机自动续播取 {@code get().get(0)}，会自然跳过已关掉源的记录。</p>
     */
    public static List<History> get(int cid) {
        List<History> items = AppDatabase.get().getHistoryDao().find(cid, System.currentTimeMillis() - Constant.HISTORY_TIME);
        if (items == null || items.isEmpty()) return items == null ? Collections.emptyList() : items;
        // ⚠ 用一次性快照：逐条调 isKeyEnabled 会每条解析一次 JSON（100 条历史就是 100 次）。
        java.util.Set<String> disabled = SiteVisibility.disabledSnapshot();
        if (disabled.isEmpty()) return items;
        List<History> visible = new ArrayList<>(items.size());
        for (History item : items) if (!disabled.contains(item.getSiteKey())) visible.add(item);
        return visible;
    }

    public static History find(String key) {
        return AppDatabase.get().getHistoryDao().find(VodConfig.getCid(), key);
    }

    public static List<History> findByName(String name) {
        try {
            return AppDatabase.get().getHistoryDao().findByName(VodConfig.getCid(), name);
        } catch (Exception e) {
            return Collections.emptyList();
        }
    }

    public static void delete(int cid) {
        AppDatabase.get().getHistoryDao().delete(cid);
    }

    public static void clear(int cid) {
        Task.executeSerial(() -> delete(cid));
    }

    /** 清除全部觀看紀錄（所有倉口）。 */
    public static void clearAll() {
        Task.executeSerial(() -> AppDatabase.get().getHistoryDao().delete());
    }

    public static void sync(List<History> targets) {
        targets.forEach(target -> {
            List<History> items = findByName(target.getVodName());
            if (items.isEmpty()) target.cid(VodConfig.getCid()).save();
            else {
                long latestTime = items.stream().mapToLong(History::getCreateTime).max().orElse(0L);
                if (target.getCreateTime() > latestTime) target.cid(VodConfig.getCid()).mergeFrom(items, true).save();
            }
        });
    }

    @NonNull
    public String getKey() {
        return key;
    }

    public void setKey(@NonNull String key) {
        this.key = key;
    }

    public String getVodPic() {
        return vodPic;
    }

    public void setVodPic(String vodPic) {
        this.vodPic = vodPic;
    }

    public String getVodName() {
        return vodName;
    }

    public void setVodName(String vodName) {
        this.vodName = vodName;
    }

    public String getVodFlag() {
        return vodFlag;
    }

    public void setVodFlag(String vodFlag) {
        this.vodFlag = vodFlag;
    }

    public String getVodRemarks() {
        return vodRemarks == null ? "" : vodRemarks;
    }

    public void setVodRemarks(String vodRemarks) {
        this.vodRemarks = vodRemarks;
    }

    public String getEpisodeUrl() {
        return episodeUrl == null ? "" : episodeUrl;
    }

    public void setEpisodeUrl(String episodeUrl) {
        this.episodeUrl = episodeUrl;
    }

    public boolean isRevSort() {
        return revSort;
    }

    public void setRevSort(boolean revSort) {
        this.revSort = revSort;
    }

    public boolean isRevPlay() {
        return revPlay;
    }

    public void setRevPlay(boolean revPlay) {
        this.revPlay = revPlay;
    }

    public long getCreateTime() {
        return createTime;
    }

    public void setCreateTime(long createTime) {
        this.createTime = createTime;
    }

    public void markSaveScheduled() {
        saveTime = System.currentTimeMillis();
    }

    public long getOpening() {
        return opening;
    }

    public void setOpening(long opening) {
        this.opening = opening;
    }

    public long getEnding() {
        return ending;
    }

    public void setEnding(long ending) {
        this.ending = ending;
    }

    public long getPosition() {
        return position;
    }

    public void setPosition(long position) {
        this.position = position;
    }

    public long getDuration() {
        return duration;
    }

    public void setDuration(long duration) {
        this.duration = duration;
    }

    public float getSpeed() {
        return speed;
    }

    public void setSpeed(float speed) {
        this.speed = speed;
    }

    public int getScale() {
        return scale;
    }

    public void setScale(int scale) {
        this.scale = scale;
    }

    public int getCid() {
        return cid;
    }

    public void setCid(int cid) {
        this.cid = cid;
    }

    public History cid(int cid) {
        setKey(getSiteKey().concat(AppDatabase.SYMBOL).concat(getVodId()).concat(AppDatabase.SYMBOL) + cid);
        setCid(cid);
        return this;
    }

    public String getSiteName() {
        return com.fongmi.android.tv.api.source.SiteCategory.cleanName(VodConfig.get().getSite(getSiteKey()));
    }

    public String getSiteKey() {
        return keyPart(0);
    }

    public String getVodId() {
        return keyPart(1);
    }

    /**
     * 取 key 的第 index 段。
     *
     * <p>key 的正常格式是 {@code siteKey@@@vodId@@@cid}。历史遗留或异常数据里 key 可能为空、
     * 也可能不含分隔符，此时原来的 {@code split(...)[1]} 会直接抛 StringIndexOutOfBoundsException；
     * 这里退化成返回整个 key —— 查询大概率找不到内容，但绝不会闪退。</p>
     */
    private String keyPart(int index) {
        String key = getKey();
        if (key == null) return "";
        String[] split = key.split(AppDatabase.SYMBOL);
        return index < split.length ? split[index] : key;
    }

    public Flag getFlag() {
        return Flag.create(getVodFlag());
    }

    public Episode getEpisode() {
        return Episode.create(getVodRemarks(), getEpisodeUrl());
    }

    public int getSiteVisible() {
        return TextUtils.isEmpty(getSiteName()) ? View.GONE : View.VISIBLE;
    }

    public int getRevPlayText() {
        return isRevPlay() ? R.string.play_backward : R.string.play_forward;
    }

    public int getRevPlayHint() {
        return isRevPlay() ? R.string.play_backward_hint : R.string.play_forward_hint;
    }

    private boolean shouldMerge(History item, boolean force) {
        if (!force && getKey().equals(item.getKey())) return false;
        if (getDuration() <= 0 || item.getDuration() <= 0) return false;
        return Math.abs(getDuration() - item.getDuration()) <= TimeUnit.MINUTES.toMillis(10);
    }

    private void copyTo(History item) {
        if (getEnding() != C.TIME_UNSET) item.setEnding(getEnding());
        if (getOpening() != C.TIME_UNSET) item.setOpening(getOpening());
    }

    public boolean canSave() {
        return getPosition() >= 0 && getDuration() > 0;
    }

    public boolean canScheduleSave() {
        return System.currentTimeMillis() - saveTime > TimeUnit.SECONDS.toMillis(5);
    }

    public History copy() {
        History item = new History();
        item.key = key;
        item.vodPic = vodPic;
        item.vodName = vodName;
        item.vodFlag = vodFlag;
        item.vodRemarks = vodRemarks;
        item.episodeUrl = episodeUrl;
        item.revSort = revSort;
        item.revPlay = revPlay;
        item.createTime = createTime;
        item.opening = opening;
        item.ending = ending;
        item.position = position;
        item.duration = duration;
        item.speed = speed;
        item.scale = scale;
        item.cid = cid;
        return item;
    }

    public History merge() {
        return merge(false);
    }

    private History merge(boolean force) {
        return mergeFrom(findByName(getVodName()), force);
    }

    private History mergeFrom(List<History> items, boolean force) {
        List<History> matches = items.stream().filter(item -> item.shouldMerge(this, force)).toList();
        if (matches.isEmpty()) return this;
        matches.get(0).copyTo(this);
        matches.forEach(History::delete);
        return this;
    }

    public void replace(String key) {
        delete();
        setKey(key);
    }

    public History save(int cid) {
        return cid(cid).merge(true).save();
    }

    public History save() {
        saveTime = System.currentTimeMillis();
        AppDatabase.get().getHistoryDao().insertOrUpdate(this);
        return this;
    }

    public History delete() {
        AppDatabase.get().getHistoryDao().delete(getCid(), getKey());
        AppDatabase.get().getTrackDao().delete(getKey());
        return this;
    }

    /** 使用者刪除這筆紀錄：連同其他倉口的同名紀錄一起刪，免得刪掉後又冒出舊倉口那筆。 */
    public History deleteEverywhere() {
        delete();
        String name = getVodName();
        if (name != null && !name.trim().isEmpty()) AppDatabase.get().getHistoryDao().deleteByName(name);
        return this;
    }

    public void findEpisode(List<Flag> flags) {
        if (flags.isEmpty()) return;
        setVodFlag(flags.get(0).getFlag());
        if (!flags.get(0).getEpisodes().isEmpty()) setVodRemarks(flags.get(0).getEpisodes().get(0).getName());
        for (History item : findByName(getVodName())) {
            if (getPosition() >= 0) break;
            for (Flag flag : flags) {
                Episode episode = flag.find(item.getVodRemarks(), true);
                if (episode == null) continue;
                item.copyTo(this);
                setVodFlag(flag.getFlag());
                setPosition(item.getPosition());
                setEpisodeUrl(episode.getUrl());
                setVodRemarks(episode.getName());
                break;
            }
        }
    }

    @Override
    public boolean equals(@Nullable Object obj) {
        if (this == obj) return true;
        if (!(obj instanceof History it)) return false;
        return Objects.equals(getKey(), it.getKey());
    }

    @Override
    public int hashCode() {
        return Objects.hash(getKey());
    }

    @NonNull
    @Override
    public String toString() {
        return App.gson().toJson(this);
    }

    @Override
    public boolean isSameItem(History other) {
        return equals(other);
    }

    @Override
    public boolean isSameContent(History other) {
        // ⚠ 2026-10-16 审计修复（P2）：vodName/vodPic 允许为 null（Room 列、畸形备份导入），
        // 裸 .equals() 会在 DiffUtil 的 areContentsTheSame 里抛 NPE 导致历史列表整体崩溃
        // （同类 Episode.isSameContent 全部走 null 安全 getter，这里对齐）。
        return Objects.equals(getVodName(), other.getVodName()) && Objects.equals(getVodPic(), other.getVodPic()) && getCreateTime() == other.getCreateTime();
    }
}
