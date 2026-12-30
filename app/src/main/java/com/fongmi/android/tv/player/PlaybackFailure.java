package com.fongmi.android.tv.player;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.media3.common.PlaybackException;
import androidx.media3.datasource.HttpDataSource;

import java.text.ParseException;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;

/**
 * 這次播放為什麼失敗：是不是「過一下可能就好」的問題（斷線、逾時、伺服器忙），伺服器有沒有說要等多久。
 * issue 13：起播時斷線或伺服器回 503，恢復後沒有任何一次會自己重新要求。
 *
 * @param recoverable  值得等一下再試；格式不支援、檔案不存在、沒有權限不算
 * @param retryAfterMs 伺服器要求的等待時間（Retry-After），沒有就是 0
 * @param positionMs   應該接著播的位置；播放器自己的位置還能用時是 0
 */
public record PlaybackFailure(boolean recoverable, long retryAfterMs, long positionMs) {

    public static final PlaybackFailure TEMPORARY = new PlaybackFailure(true, 0, 0);

    /** 播放器跳過一大段沒下載到的內容（見 MpvReads）：要回到跳過之前的位置。 */
    static PlaybackFailure lostAt(long positionMs) {
        return new PlaybackFailure(true, 0, positionMs);
    }

    @NonNull
    static PlaybackFailure from(PlaybackException error) {
        for (Throwable e = error; e != null; e = e.getCause() == e ? null : e.getCause()) {
            if (e instanceof HttpDataSource.InvalidResponseCodeException http) return fromHttp(http.responseCode, http.headerFields);
        }
        return new PlaybackFailure(switch (error.errorCode) {
            case PlaybackException.ERROR_CODE_IO_UNSPECIFIED, PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED, PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT, PlaybackException.ERROR_CODE_TIMEOUT -> true;
            default -> false;
        }, 0, 0);
    }

    static PlaybackFailure fromHttp(int code, @Nullable Map<String, List<String>> headers) {
        boolean recoverable = code == 408 || code == 425 || code == 429 || code >= 500;
        return new PlaybackFailure(recoverable, recoverable ? retryAfter(headers) : 0, 0);
    }

    private static long retryAfter(@Nullable Map<String, List<String>> headers) {
        if (headers == null) return 0;
        for (Map.Entry<String, List<String>> entry : headers.entrySet()) {
            if (!"Retry-After".equalsIgnoreCase(entry.getKey()) || entry.getValue() == null || entry.getValue().isEmpty()) continue;
            return parseRetryAfter(entry.getValue().get(0));
        }
        return 0;
    }

    /** 秒數或日期兩種寫法都可能出現；看不懂就當沒有。 */
    private static long parseRetryAfter(@Nullable String value) {
        if (value == null) return 0;
        try {
            return Math.max(0, Long.parseLong(value.trim())) * 1000;
        } catch (NumberFormatException e) {
            try {
                SimpleDateFormat format = new SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss zzz", Locale.US);
                format.setTimeZone(TimeZone.getTimeZone("GMT"));
                Date date = format.parse(value.trim());
                return date == null ? 0 : Math.max(0, date.getTime() - System.currentTimeMillis());
            } catch (ParseException ignored) {
                return 0;
            }
        }
    }
}
