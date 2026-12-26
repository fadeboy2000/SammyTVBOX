package com.fongmi.android.tv.api.remote;

/**
 * 「:site」程序：使用者正在看的站點（首頁、分類、詳情、取得播放網址、影片代理、直播）。
 * 和搜尋用的「:spider」分開，搜尋時別的站點崩潰不會中斷正在看的影片。
 */
public class SiteService extends SpiderService {

    @Override
    boolean marksRecent() {
        return true;
    }
}
