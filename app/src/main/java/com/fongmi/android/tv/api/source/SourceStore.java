package com.fongmi.android.tv.api.source;

import com.fongmi.android.tv.App;
import com.github.catvod.utils.Path;
import com.google.gson.reflect.TypeToken;

import java.io.File;
import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 倉口檢測結果的持久化儲存（App 私有目錄下的 JSON 檔）。
 */
public class SourceStore {

    private static final String FILE = "source_health.json";
    private static final int MAX_ITEMS = 300;

    private final Map<String, SourceHealth> items = new LinkedHashMap<>();
    private boolean loaded;

    public static SourceStore get() {
        return Loader.INSTANCE;
    }

    private File file() {
        return Path.files(FILE);
    }

    private void ensureLoaded() {
        if (loaded) return;
        loaded = true;
        try {
            File file = file();
            if (!Path.exists(file)) return;
            Type type = TypeToken.getParameterized(List.class, SourceHealth.class).getType();
            List<SourceHealth> list = App.gson().fromJson(Path.read(file), type);
            if (list != null) for (SourceHealth item : list) if (!item.getUrl().isEmpty()) items.put(item.getUrl(), item);
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    public synchronized SourceHealth find(String url) {
        ensureLoaded();
        return items.get(url);
    }

    public synchronized SourceHealth obtain(String url, String name, String origin) {
        ensureLoaded();
        SourceHealth item = items.get(url);
        if (item == null) items.put(url, item = SourceHealth.create(url, name, origin));
        else {
            item.setName(name);
            item.setOrigin(origin);
        }
        return item;
    }

    public synchronized void remove(String url) {
        ensureLoaded();
        items.remove(url);
        save();
    }

    public synchronized List<SourceHealth> getAll() {
        ensureLoaded();
        return new ArrayList<>(items.values());
    }

    /**
     * 依分數由高到低排序；分數相同時延遲低者優先，未檢測過的排最後。
     */
    public synchronized List<SourceHealth> getRanked() {
        List<SourceHealth> list = getAll();
        // 總倉口能用就排第一（站點最完整，不用一直換倉口）
        list.sort(Comparator.comparing((SourceHealth h) -> SourceManager.MERGED_URL.equals(h.getUrl()) && h.isOk() && h.getScore() >= SourceManager.MIN_SCORE).reversed().thenComparing(SourceHealth::isChecked, Comparator.reverseOrder()).thenComparing(SourceHealth::getScore, Comparator.reverseOrder()).thenComparingLong(SourceHealth::getLatency));
        return list;
    }

    public synchronized void save() {
        ensureLoaded();
        try {
            List<SourceHealth> list = new ArrayList<>(items.values());
            if (list.size() > MAX_ITEMS) {
                list.sort(Comparator.comparingLong(SourceHealth::getTime).reversed());
                list = new ArrayList<>(list.subList(0, MAX_ITEMS));
                items.clear();
                for (SourceHealth item : list) items.put(item.getUrl(), item);
            }
            Path.write(file(), App.gson().toJson(list).getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    private static class Loader {
        static volatile SourceStore INSTANCE = new SourceStore();
    }
}
