package com.fongmi.android.tv.api.source;

import android.text.TextUtils;

import com.github.catvod.utils.Crypto;
import com.github.catvod.utils.Path;

import java.io.File;
import java.nio.charset.StandardCharsets;

/**
 * 離線備份：每次配置載入成功就保存一份 JSON，下載失敗時改用上次成功的版本。
 */
public class ConfigCache {

    private static final String DIR = "config_cache";

    private static File file(String url) {
        return new File(Path.files(DIR), Crypto.md5(url) + ".json");
    }

    public static void save(String url, String json) {
        if (TextUtils.isEmpty(url) || TextUtils.isEmpty(json)) return;
        try {
            Path.writeAtomically(file(url), json.getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    public static String read(String url) {
        if (TextUtils.isEmpty(url)) return "";
        File file = file(url);
        return Path.exists(file) ? Path.read(file) : "";
    }

    public static void delete(String url) {
        if (TextUtils.isEmpty(url)) return;
        try {
            Path.deleteIfExists(file(url));
        } catch (Exception ignored) {
        }
    }
}
