package com.fongmi.android.tv.utils;

import android.text.Editable;
import android.text.TextWatcher;
import android.view.inputmethod.BaseInputConnection;
import android.widget.EditText;

import com.github.catvod.utils.Trans;

/**
 * 搜尋框輸入自動轉簡體（肥山米看電影）。
 *
 * <p>大陸站點的片名都是簡體，用注音／倉頡打出來的繁體字搜不到。這裡在輸入法
 * 「選字完成」（沒有組字中的底線文字）之後，把搜尋框裡的字直接換成簡體，游標位置不變。
 * 組字中途不動，免得打斷注音選字。電視版的螢幕鍵盤、語音輸入也一樣會轉。</p>
 */
public final class SimplifiedInput implements TextWatcher {

    /** Trans 表裡沒有、台灣常用的寫法。 */
    private static final String EXTRA_T = "裡裏臺衆峯羣綫麪麵囘";
    private static final String EXTRA_S = "里里台众峰群线面面回";

    private final EditText view;
    private boolean busy;

    private SimplifiedInput(EditText view) {
        this.view = view;
    }

    public static void attach(EditText view) {
        if (view != null) view.addTextChangedListener(new SimplifiedInput(view));
    }

    public static String convert(String text) {
        if (text == null || text.isEmpty()) return text;
        String value = Trans.t2s(false, text);
        StringBuilder sb = null;
        for (int i = 0; i < value.length(); i++) {
            int index = EXTRA_T.indexOf(value.charAt(i));
            if (index < 0) continue;
            if (sb == null) sb = new StringBuilder(value);
            sb.setCharAt(i, EXTRA_S.charAt(index));
        }
        return sb == null ? value : sb.toString();
    }

    @Override
    public void beforeTextChanged(CharSequence s, int start, int count, int after) {
    }

    @Override
    public void onTextChanged(CharSequence s, int start, int before, int count) {
    }

    @Override
    public void afterTextChanged(Editable s) {
        if (busy || s.length() == 0) return;
        // 注音選字中（有組字底線）先不轉，等選字完成再轉
        if (BaseInputConnection.getComposingSpanStart(s) >= 0) return;
        String text = s.toString();
        String simple = convert(text);
        if (simple.equals(text)) return;
        busy = true;
        try {
            // 逐字替換（長度相同），游標與選取範圍都保留
            for (int i = 0; i < text.length(); i++) {
                char c = simple.charAt(i);
                if (text.charAt(i) != c) s.replace(i, i + 1, String.valueOf(c));
            }
        } finally {
            busy = false;
        }
    }
}
