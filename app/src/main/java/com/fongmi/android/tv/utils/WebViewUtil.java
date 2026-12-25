package com.fongmi.android.tv.utils;

import android.content.pm.PackageManager;
import android.os.Build;
import android.webkit.WebView;

import com.fongmi.android.tv.App;

public class WebViewUtil {

    public static boolean support() {
        try {
            // 只查有沒有裝，不能叫 CookieManager：那會把整個網頁元件載進主程式（60MB 以上，之後都不會還）
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && WebView.getCurrentWebViewPackage() == null) return false;
            return App.get().getPackageManager().hasSystemFeature(PackageManager.FEATURE_WEBVIEW);
        } catch (Throwable e) {
            return false;
        }
    }
}
