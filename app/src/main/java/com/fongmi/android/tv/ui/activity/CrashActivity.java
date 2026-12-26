package com.fongmi.android.tv.ui.activity;

import android.content.Intent;
import android.os.Bundle;
import android.text.TextUtils;

import androidx.appcompat.app.AlertDialog;
import androidx.viewbinding.ViewBinding;

import com.fongmi.android.tv.R;
import com.fongmi.android.tv.databinding.ActivityCrashBinding;
import com.fongmi.android.tv.ui.base.BaseActivity;
import com.fongmi.android.tv.utils.Util;
import com.github.catvod.utils.Prefers;

import cat.ereza.customactivityoncrash.CustomActivityOnCrash;
import cat.ereza.customactivityoncrash.config.CaocConfig;

public class CrashActivity extends BaseActivity {

    private ActivityCrashBinding mBinding;

    @Override
    protected boolean customWall() {
        return false;
    }

    @Override
    protected ViewBinding getBinding() {
        return mBinding = ActivityCrashBinding.inflate(getLayoutInflater());
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setCrash();
    }

    @Override
    protected void initEvent() {
        mBinding.details.setOnClickListener(v -> showError());
        // ⚠ 崩溃页自己不能再崩：intent 里没有 CAOC 配置时（被直接拉起 / 边缘时序），
        // requireNonNull 会再抛一次 NPE，而 CAOC 不拦截 error activity 内的崩溃 ⇒ 退到系统崩溃框。
        mBinding.restart.setOnClickListener(v -> {
            CaocConfig config = CustomActivityOnCrash.getConfigFromIntent(getIntent());
            // 沒有記到要重開哪一頁（例如閃退發生在首頁建立之前）時，套件會拿空的類別去開而再閃退一次
            if (config == null || config.getRestartActivityClass() == null) {
                Intent launch = getPackageManager().getLaunchIntentForPackage(getPackageName());
                if (launch != null && launch.getComponent() != null) {
                    startActivity(Intent.makeRestartActivityTask(launch.getComponent()));
                }
                Runtime.getRuntime().exit(0);
            } else {
                CustomActivityOnCrash.restartApplication(this, config);
            }
        });
    }

    private void setCrash() {
        String log = CustomActivityOnCrash.getActivityLogFromIntent(getIntent());
        if (TextUtils.isEmpty(log)) return;
        String[] lines = log.split("\n");
        for (int i = lines.length - 1; i >= 0; i--) {
            if (lines[i].isEmpty()) continue;
            if (lines[i].contains(HomeActivity.class.getSimpleName())) {
                Prefers.put("crash", true);
                break;
            }
        }
    }

    private void showError() {
        String threads = com.fongmi.android.tv.utils.ThreadWatch.recent();
        String detail = CustomActivityOnCrash.getAllErrorDetailsFromIntent(this, getIntent()) + (TextUtils.isEmpty(threads) ? "" : "\n\n" + threads);
        // 2026-11-06（R115）：原来只有一个「关闭」按钮 —— 老人 / 用户想把报错内容发出来求助时
        // 根本拿不到文本（电视上尤其没法手动选中长文本）。这里加「复制」：
        // Util.copy 内部已带「已复制」提示，不需要额外 Toast。
        new AlertDialog.Builder(this)
                .setTitle(R.string.crash_details_title)
                .setMessage(detail)
                .setPositiveButton(R.string.crash_details_copy, (dialog, which) -> Util.copy(detail))
                .setNegativeButton(R.string.crash_details_close, null)
                .show();
    }
}
