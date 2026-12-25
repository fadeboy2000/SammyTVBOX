package com.fongmi.android.tv.api.remote;

import android.os.Parcel;
import android.os.ParcelFileDescriptor;
import android.os.Parcelable;

import com.google.gson.JsonObject;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Field;
import java.util.Map;

import fi.iki.elonen.NanoHTTPD.Response;

/**
 * 站點代理的回應從站點程序傳回主程式：狀態與標頭用文字，內容走管線（影片可能好幾 GB，不能整份讀進來）。
 */
final class SpiderStream {

    private final JsonObject head;
    private final InputStream body;
    private final ParcelFileDescriptor reader;
    private final ParcelFileDescriptor writer;

    private SpiderStream(JsonObject head, InputStream body) throws IOException {
        this.head = head;
        this.body = body;
        // 可靠管線：這個程序中途掛掉時，主程式那端讀到的是錯誤而不是「正常結束」
        ParcelFileDescriptor[] pipe = ParcelFileDescriptor.createReliablePipe();
        this.reader = pipe[0];
        this.writer = pipe[1];
    }

    /** @param rs 站點 proxy() 的回傳：{狀態碼, 類型, 內容, 標頭} 或 {NanoHTTPD 的 Response} */
    @SuppressWarnings("unchecked")
    static SpiderStream of(Object[] rs) throws Exception {
        if (rs == null || rs.length == 0) return null;
        JsonObject head = new JsonObject();
        JsonObject headers = new JsonObject();
        head.add("headers", headers);
        if (rs[0] instanceof Response response) {
            head.addProperty("code", response.getStatus().getRequestStatus());
            head.addProperty("description", response.getStatus().getDescription());
            if (response.getMimeType() != null) head.addProperty("mime", response.getMimeType());
            boolean chunked = (boolean) read(response, "chunkedTransfer");
            if (!chunked) head.addProperty("length", (long) read(response, "contentLength"));
            put(headers, (Map<String, String>) read(response, "header"));
            return new SpiderStream(head, response.getData());
        }
        if (rs.length < 3) return null;
        head.addProperty("code", (Integer) rs[0]);
        if (rs[1] != null) head.addProperty("mime", (String) rs[1]);
        if (rs.length > 3 && rs[3] != null) put(headers, (Map<String, String>) rs[3]);
        return new SpiderStream(head, (InputStream) rs[2]);
    }

    private static Object read(Response response, String name) throws Exception {
        Field field = Response.class.getDeclaredField(name);
        field.setAccessible(true);
        return field.get(response);
    }

    private static void put(JsonObject out, Map<String, String> headers) {
        if (headers != null) for (Map.Entry<String, String> e : headers.entrySet()) if (e.getKey() != null && e.getValue() != null) out.addProperty(e.getKey(), e.getValue());
    }

    String head() {
        return head.toString();
    }

    /**
     * 把讀取端交給主程式。這裡不能用 close() 關掉自己手上的讀取端：可靠管線會把那次關閉當成「對方先走了」，
     * 內容送完時就不再回報「正常結束」，主程式讀到最後會得到 Remote side is dead，整份回應作廢。
     * PARCELABLE_WRITE_RETURN_VALUE 會在寫入後不留記錄地關掉它。
     */
    void handOver(Parcel data) {
        reader.writeToParcel(data, Parcelable.PARCELABLE_WRITE_RETURN_VALUE);
    }

    /** 把內容寫進管線直到寫完，或播放器那端關掉。佔用目前這條執行緒。 */
    void pump() {
        try {
            if (body != null) {
                OutputStream out = new java.io.FileOutputStream(writer.getFileDescriptor());
                byte[] buffer = new byte[64 * 1024];
                int n;
                while ((n = body.read(buffer)) != -1) out.write(buffer, 0, n);
            }
            writer.close();
        } catch (Throwable e) {
            try {
                writer.closeWithError(String.valueOf(e.getMessage()));
            } catch (Throwable ignored) {
            }
        } finally {
            quiet(body);
        }
    }

    void close() {
        quiet(reader);
        quiet(writer);
        quiet(body);
    }

    private static void quiet(java.io.Closeable closeable) {
        try {
            if (closeable != null) closeable.close();
        } catch (Throwable ignored) {
        }
    }
}
