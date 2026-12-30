package com.fongmi.android.tv.utils;

import android.view.InputDevice;
import android.view.KeyCharacterMap;
import android.view.KeyEvent;

/** 自動測試進行中，判斷是不是有人真的按了遙控器（站點連線測試、實機壓力測試共用）。 */
public final class RemoteKey {

    private RemoteKey() {
    }

    /** 真的從遙控器／鍵盤來的按鍵：有實體輸入裝置。程式自己 new 出來的按鍵沒有裝置（虛擬鍵盤 -1）。 */
    public static boolean isReal(KeyEvent event) {
        if (event.getDeviceId() == KeyCharacterMap.VIRTUAL_KEYBOARD) return false;
        InputDevice device = event.getDevice();
        return device == null || !device.isVirtual();
    }

    /** 遙控器上真的會按到的鍵；電視或系統自己送來的鍵（喚醒、HDMI 控制等）不算。 */
    public static boolean isRemote(int keyCode) {
        if (keyCode >= KeyEvent.KEYCODE_0 && keyCode <= KeyEvent.KEYCODE_9) return true;
        return switch (keyCode) {
            case KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT,
                 KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER, KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_ESCAPE, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY,
                 KeyEvent.KEYCODE_MEDIA_PAUSE, KeyEvent.KEYCODE_MEDIA_STOP, KeyEvent.KEYCODE_SPACE -> true;
            default -> false;
        };
    }
}
