package com.fongmi.android.tv.utils;

import com.fongmi.android.tv.App;
import com.github.catvod.net.OkHttp;
import com.github.catvod.utils.Path;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.util.concurrent.Future;
import java.util.function.Consumer;

import okhttp3.Call;
import okhttp3.Response;
import okhttp3.ResponseBody;

public class Download {

    private static final int BUFFER_SIZE = 16 * 1024;

    private final String url;
    private final File file;

    private volatile Call call;
    private volatile boolean canceled;

    private Callback callback;
    private Future<?> future;
    private int lastProgress;
    private long maxBytes;
    private String tag;

    public static Download create(String url, File file) {
        return new Download(url, file);
    }

    public Download(String url, File file) {
        this.maxBytes = Long.MAX_VALUE;
        this.tag = url;
        this.url = url;
        this.file = file;
    }

    public Download tag(String tag) {
        this.tag = tag;
        return this;
    }

    public Download maxBytes(long maxBytes) {
        this.maxBytes = maxBytes > 0 ? maxBytes : Long.MAX_VALUE;
        return this;
    }

    public File get() {
        doInBackground();
        return file;
    }

    public void start(Callback callback) {
        this.lastProgress = -1;
        this.canceled = false;
        this.callback = callback;
        future = Task.submit(this::doInBackground);
    }

    public Download cancel() {
        canceled = true;
        if (future != null) future.cancel(true);
        Call request = call;
        if (request != null) request.cancel();
        OkHttp.cancel(tag);
        future = null;
        return this;
    }

    private void doInBackground() {
        Call request = null;
        try {
            request = createCall();
            execute(request);
            postCallback(listener -> listener.success(file));
        } catch (Exception error) {
            handleError(error);
        } finally {
            clearCall(request);
        }
    }

    private Call createCall() {
        Call request = OkHttp.newCall(url, tag);
        call = request;
        return request;
    }

    private void execute(Call request) throws IOException {
        checkCanceled();
        try (Response response = request.execute()) {
            checkCanceled();
            validateResponse(response);
            ResponseBody body = response.body();
            write(body.byteStream(), body.contentLength());
        }
    }

    private void validateResponse(Response response) throws IOException {
        if (!response.isSuccessful()) throw new IOException("HTTP " + response.code() + " " + response.message());
    }

    /**
     * 先寫到同目錄的暫存檔，完整下載後才原子替換目的檔。
     *
     * <p>以前直接覆寫目的檔、失敗時再刪掉：節目表、爬蟲 JAR 這類「上一版還能用」的快取，
     * 只要一次下載中斷（斷網、截斷、空間不足）就整個消失。現在失敗只丟暫存檔，舊檔照常可用。</p>
     */
    private void write(InputStream stream, long length) throws IOException {
        checkSize(length);
        File temp = tempFile();
        boolean moved = false;
        try {
            try (BufferedInputStream input = new BufferedInputStream(stream); FileOutputStream output = new FileOutputStream(Path.create(temp))) {
                byte[] buffer = new byte[BUFFER_SIZE];
                int readBytes;
                long totalBytes = 0;
                while ((readBytes = input.read(buffer)) != -1) {
                    checkCanceled();
                    totalBytes += readBytes;
                    checkSize(totalBytes);
                    output.write(buffer, 0, readBytes);
                    updateProgress(totalBytes, length);
                }
                if (totalBytes == 0) throw new IOException("Empty download");
                output.flush();
                output.getFD().sync();
            }
            checkCanceled();
            Path.move(temp, file);
            moved = true;
        } finally {
            if (!moved) temp.delete();
        }
    }

    private File tempFile() throws IOException {
        File parent = file.getAbsoluteFile().getParentFile();
        if (parent == null) throw new IOException("Target has no parent directory");
        if (!parent.isDirectory() && !parent.mkdirs() && !parent.isDirectory()) throw new IOException("Unable to create target directory");
        // 名稱唯一：同一個檔案同時被兩個下載寫入時不會互相踩到暫存檔。
        return File.createTempFile("dl-" + Math.abs(file.getName().hashCode()), ".part", parent);
    }

    private void checkCanceled() throws InterruptedIOException {
        if (Thread.interrupted() || canceled) throw new InterruptedIOException();
    }

    private void checkSize(long size) throws IOException {
        if (size > maxBytes) throw new IOException("Download size limit exceeded");
    }

    private void updateProgress(long totalBytes, long length) {
        if (length <= 0) return;
        int progress = Math.min(100, (int) (totalBytes * 100.0 / length));
        if (progress == lastProgress) return;
        lastProgress = progress;
        postCallback(listener -> listener.progress(progress));
    }

    private void handleError(Exception error) {
        // 失敗時不再刪除目的檔：寫入改成暫存檔 + 原子替換，目的檔要嘛是上一版完整檔，要嘛不存在。
        if (callback == null) {
            // 无回调时把失败抛给调用方（Task 线程里由各自 catch 兜住）。
            // ⚠ 不能抛 RuntimeException(null, e)：message 为 null 会让上层日志/提示全空，排查困难。
            throw new RuntimeException("download failed: " + url, error);
        }
        postCallback(listener -> listener.error(error.getMessage()));
    }

    private void clearCall(Call request) {
        if (call == request) call = null;
    }

    private void postCallback(Consumer<Callback> action) {
        Callback current = callback;
        if (current == null || canceled) return;
        App.post(() -> {
            if (!canceled && callback == current) action.accept(current);
        });
    }

    public interface Callback {

        default void progress(int progress) {
        }

        void error(String msg);

        void success(File file);
    }
}
