package com.fongmi.android.tv.utils.problem;

import java.util.HashMap;
import java.util.Map;

/**
 * 錯誤代碼表（2026-12-20，Mina：出問題就上傳有幫助的記錄，但不能影響效能，用查表方式建立錯誤代碼，
 * 必要時才放更多記錄）。
 *
 * <p>平常只記「代碼 + 幾個欄位」，不寫一般的流水記錄。代碼的意思、要看哪裡，都在這張表與
 * docs/錯誤代碼表.md 裡查，不用每次把說明寫進記錄。</p>
 *
 * <ul>
 *   <li>{@link #SEVERE}：程式被關掉、閃退這類嚴重問題，每次（同類 6 小時內只算一次）各自成一份記錄上傳，
 *       並附上系統記錄（logcat，只取警告以上的最後幾百行；在下次開啟時才讀，不拖慢出事當下）。</li>
 *   <li>{@link #MINOR}：播放失敗、設定載入失敗這類常見問題，只在記憶體裡計數，每天彙總成一份上傳。</li>
 * </ul>
 *
 * <p>新增代碼時：同步更新 docs/錯誤代碼表.md；已用過的代碼不要改意思（舊版的記錄還會用到）。</p>
 */
public final class ErrorCode {

    public static final int SEVERE = 2;
    public static final int MINOR = 1;

    // ---- E0xx 報到 -----------------------------------------------------------------------------
    /** 新版本第一次開啟時傳一份報到（確認上傳正常、知道哪台裝了哪一版）。不是問題。 */
    public static final String HELLO = "E000";

    /** 實機壓力測試的報告（使用者自己在設定裡跑的）。不是問題。 */
    public static final String DEVICE_STRESS = "E002";

    // ---- E1xx 程式被關掉／閃退 -----------------------------------------------------------------
    /** 前景閃退（Java 錯誤，有出現錯誤畫面）。 */
    public static final String APP_CRASH = "E101";
    /** 待機或背景時閃退（沒有畫面，程式直接不見）。 */
    public static final String APP_CRASH_BACKGROUND = "E102";
    /** 前景時被系統以「記憶體不足」關掉（Android 11 以上系統確認）。 */
    public static final String KILLED_MEMORY = "E103";
    /** 前景時程式突然不見：原生崩潰、站點自己結束程式、訊號，或原因不明。 */
    public static final String KILLED_FOREGROUND = "E104";
    /** 待機中被系統關掉。 */
    public static final String KILLED_STANDBY = "E105";
    /** 程式沒有回應（ANR）被系統關掉。 */
    public static final String APP_ANR = "E106";
    /** 執行緒開太多（pthread_create 失敗），已攔下沒閃退。 */
    public static final String THREAD_LIMIT = "E107";
    /** 程式在前景（或剛熄屏）時被強制停止：多半是電視盒待機時的清理（小米盒子），不是使用者在設定裡停的。 */
    public static final String FORCE_STOPPED_FG = "E108";
    /** 熄屏時本程式在前景，醒來 20 秒後程式還活著卻沒回到畫面上（被移到後面或頁面被結束）。附頁面流水帳。 */
    public static final String WAKE_NOT_FRONT = "E109";

    // ---- E2xx 站點程式 ---------------------------------------------------------------------------
    /** 站點在自己的背景執行緒出錯，已攔下（App 沒關掉）。 */
    public static final String SPIDER_ERROR = "E201";
    /** 站點讓程式被關掉，已記點（累積兩次會暫停使用 7 天）。 */
    public static final String SPIDER_STRIKE = "E202";
    /** 搜尋用的站點程序（:spider）被站點弄掛（主程式沒事，已記點）。 */
    public static final String SPIDER_PROCESS_DIED = "E203";

    // ---- E3xx 播放 -------------------------------------------------------------------------------
    /** 點播：換線路、換站點、換倉口都試過還是播不了。 */
    public static final String VOD_ALL_FAILED = "E301";
    /** 點播：播放中程式被關掉（已調低該站點）。 */
    public static final String VOD_KILLED_PLAYING = "E302";
    /** 直播播放失敗。 */
    public static final String LIVE_FAILED = "E303";

    // ---- E4xx 倉口／設定 -------------------------------------------------------------------------
    /** 倉口（點播或直播設定）下載或解析失敗。 */
    public static final String CONFIG_FAILED = "E401";

    // ---- E5xx 更新 -------------------------------------------------------------------------------
    /** 檢查更新或下載安裝包失敗。 */
    public static final String UPDATE_FAILED = "E501";

    private static final Map<String, Entry> TABLE = new HashMap<>();

    static {
        add(HELLO, SEVERE, "新版本第一次開啟（報到，不是問題）");
        add(DEVICE_STRESS, SEVERE, "實機壓力測試報告（不是問題）");
        add(APP_CRASH, SEVERE, "前景閃退");
        add(APP_CRASH_BACKGROUND, SEVERE, "待機或背景閃退");
        add(KILLED_MEMORY, SEVERE, "前景記憶體不足被關");
        add(KILLED_FOREGROUND, SEVERE, "前景突然被關（原生崩潰／站點結束程式／不明）");
        add(KILLED_STANDBY, SEVERE, "待機中被關");
        add(APP_ANR, SEVERE, "程式沒有回應被關");
        add(THREAD_LIMIT, SEVERE, "執行緒太多（已攔下）");
        add(FORCE_STOPPED_FG, SEVERE, "前景時被強制停止（電視盒待機清理）");
        add(WAKE_NOT_FRONT, SEVERE, "待機醒來後沒回到本程式");
        add(SPIDER_ERROR, MINOR, "站點背景錯誤（已攔下）");
        add(SPIDER_STRIKE, MINOR, "站點讓程式被關，已記點");
        add(SPIDER_PROCESS_DIED, MINOR, "站點程序被站點弄掛（主程式沒事）");
        add(VOD_ALL_FAILED, MINOR, "點播全部線路都失敗");
        add(VOD_KILLED_PLAYING, MINOR, "播放中程式被關");
        add(LIVE_FAILED, MINOR, "直播播放失敗");
        add(CONFIG_FAILED, MINOR, "倉口設定載入失敗");
        add(UPDATE_FAILED, MINOR, "更新失敗");
    }

    private ErrorCode() {
    }

    private static void add(String code, int level, String name) {
        TABLE.put(code, new Entry(code, level, name));
    }

    /** 查表；不在表裡的代碼當成輕微問題。 */
    public static Entry get(String code) {
        Entry entry = TABLE.get(code);
        return entry != null ? entry : new Entry(code, MINOR, "未登錄代碼");
    }

    public static final class Entry {

        public final String code;
        public final int level;
        public final String name;

        Entry(String code, int level, String name) {
            this.code = code;
            this.level = level;
            this.name = name;
        }

        public boolean isSevere() {
            return level >= SEVERE;
        }
    }
}
