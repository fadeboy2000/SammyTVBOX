package com.fongmi.android.tv.utils;

import androidx.fragment.app.FragmentActivity;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.R;
import com.fongmi.android.tv.db.AppDatabase;
import com.fongmi.android.tv.event.RefreshEvent;
import com.fongmi.android.tv.setting.Setting;
import com.fongmi.android.tv.ui.dialog.ConfirmDialog;

/**
 * 一鍵清除搜尋紀錄／觀看紀錄（搜尋頁、紀錄頁、設定都用這裡），按下去前一定先跳確認。
 * 觀看紀錄清的是所有倉口的；收藏不受影響。
 */
public class ClearRecords {

    public static void search(FragmentActivity activity, Runnable done) {
        ConfirmDialog.create().message(R.string.clear_search_confirm).callback(() -> {
            Setting.putKeyword("");
            Notify.show(R.string.clear_search_done);
            if (done != null) done.run();
        }).show(activity);
    }

    public static void history(FragmentActivity activity, Runnable done) {
        ConfirmDialog.create().message(R.string.clear_history_confirm).callback(() -> Task.executeSerial(() -> {
            AppDatabase.get().getHistoryDao().delete();
            App.post(() -> {
                RefreshEvent.history();
                Notify.show(R.string.clear_history_done);
                if (done != null) done.run();
            });
        })).show(activity);
    }
}
