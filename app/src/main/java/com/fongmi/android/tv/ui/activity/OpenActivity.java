package com.fongmi.android.tv.ui.activity;

import android.os.Bundle;

import androidx.annotation.Nullable;
import androidx.fragment.app.FragmentActivity;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.utils.ExternalOpen;

/**
 * 沒有畫面的轉接頁：首頁已經在的時候，由它接手別的 App 送來的影片，開好播放頁就結束（見 {@link ExternalOpen}）。
 * 本機檔案的讀取權限跟著收到內容的頁面走，所以要等檔案確認好才能結束。
 */
public class OpenActivity extends FragmentActivity {

    private static final long LIMIT = 60_000L;

    private final Runnable close = this::finish;

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (savedInstanceState != null) {
            finish();
            return;
        }
        App.post(close, LIMIT);
        ExternalOpen.handle(this, getIntent(), close);
    }

    @Override
    protected void onDestroy() {
        App.removeCallbacks(close);
        super.onDestroy();
    }
}
