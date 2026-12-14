package com.fongmi.android.tv.receiver;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.SystemClock;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.api.source.SelfTest;
import com.fongmi.android.tv.ui.activity.SelfTestActivity;

/**
 * 自主測試的「看門狗」鬧鐘（Mina 2026-12-14：測到第 9 個倉口被站點關掉，太久沒打開就停了）。
 *
 * <p>測試進行中每存一次進度就把鬧鐘往後推 45 秒。程式正常活著時鬧鐘永遠響不到（響了也只是再推一次）；
 * 程式被站點關掉後鬧鐘照樣會響（系統保管，不跟著程式死），這時把程式叫起來、接著測。
 * 測完或手動停止時取消。</p>
 */
public class SelfTestWatchdog extends BroadcastReceiver {

    private static final long DELAY = 45 * 1000L;

    private static PendingIntent pending(Context context) {
        Intent intent = new Intent(context, SelfTestWatchdog.class);
        return PendingIntent.getBroadcast(context, 7301, intent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    public static void schedule() {
        try {
            Context context = App.get();
            AlarmManager manager = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
            if (manager != null) manager.set(AlarmManager.ELAPSED_REALTIME_WAKEUP, SystemClock.elapsedRealtime() + DELAY, pending(context));
        } catch (Throwable ignored) {
        }
    }

    public static void cancel() {
        try {
            Context context = App.get();
            AlarmManager manager = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
            if (manager != null) manager.cancel(pending(context));
        } catch (Throwable ignored) {
        }
    }

    @Override
    public void onReceive(Context context, Intent intent) {
        try {
            if (SelfTest.isRunning()) {
                schedule();
                return;
            }
            if (SelfTest.shouldResume()) {
                schedule();
                SelfTestActivity.startResume(context.getApplicationContext());
            }
        } catch (Throwable e) {
            e.printStackTrace();
        }
    }
}
