package com.fongmi.gradle

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction

import java.nio.ByteBuffer
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * 肥山米看電影（2026-12-30，issue 13）：MPV 播放器套件只有編譯好的檔案，主執行緒讀 MPV 屬性時會等核心，
 * 核心忙的時候超過 5 秒就變成「沒有回應」。這裡在編譯時把 MpvClient 裡的
 * {@code MPVLib.getPropertyXxx(...)} 改成呼叫 {@code com.fongmi.android.tv.player.mpv.MpvReads}，其他完全不動。
 *
 * <p>作法：在 class 檔的常數表後面加上 MpvReads 這個類別名稱，再把五個 getProperty 方法參照指到它。
 * 不多不少剛好要改到五個，否則編譯失敗（換了新版套件時要重新確認）。</p>
 */
@CacheableTask
abstract class PatchMpvAarTask extends DefaultTask {

    static final String TARGET = 'androidx/media3/mpvplayer/nativebridge/MpvClient.class'
    static final String FROM = 'is/xyz/mpv/MPVLib'
    static final String TO = 'com/fongmi/android/tv/player/mpv/MpvReads'
    static final int EXPECTED = 5

    @InputFile
    @PathSensitive(PathSensitivity.NONE)
    abstract RegularFileProperty getInputAar()

    @OutputFile
    abstract RegularFileProperty getOutputAar()

    @TaskAction
    void patch() {
        int count = 0
        def output = outputAar.get().asFile
        output.parentFile.mkdirs()
        output.withOutputStream { out ->
            inputAar.get().asFile.withInputStream { input ->
                rewrite(input, out) { String name, byte[] data ->
                    if (name != 'classes.jar') return data
                    def jar = new ByteArrayOutputStream()
                    rewrite(new ByteArrayInputStream(data), jar) { String entry, byte[] bytes ->
                        if (entry != TARGET) return bytes
                        def patched = new ByteArrayOutputStream()
                        count = patchClass(bytes, patched)
                        return patched.toByteArray()
                    }
                    return jar.toByteArray()
                }
            }
        }
        if (count != EXPECTED) {
            output.delete()
            throw new GradleException("MPV 套件只改到 ${count} 個屬性讀取（應為 ${EXPECTED}），請重新確認 ${TARGET}")
        }
    }

    static void rewrite(InputStream input, OutputStream output, Closure<byte[]> transform) {
        def zip = new ZipOutputStream(output)
        def source = new ZipInputStream(input)
        ZipEntry entry
        while ((entry = source.nextEntry) != null) {
            def copy = new ZipEntry(entry.name)
            copy.time = 0L
            zip.putNextEntry(copy)
            if (!entry.directory) zip.write(transform.call(entry.name, source.readAllBytes()))
            zip.closeEntry()
        }
        zip.finish()
    }

    /** @return 改到的方法參照數 */
    static int patchClass(byte[] bytes, OutputStream output) {
        def data = ByteBuffer.wrap(bytes)
        int count = data.getShort(8) & 0xffff
        int[] offsets = new int[count]
        int pos = 10
        for (int i = 1; i < count; i++) {
            offsets[i] = pos
            int tag = bytes[pos]
            switch (tag) {
                case 1: pos += 3 + (data.getShort(pos + 1) & 0xffff); break
                case 3: case 4: case 9: case 10: case 11: case 12: case 17: case 18: pos += 5; break
                case 5: case 6: pos += 9; i++; break
                case 7: case 8: case 16: case 19: case 20: pos += 3; break
                case 15: pos += 4; break
                default: throw new GradleException("看不懂的 class 常數 ${tag}")
            }
        }
        def index = { int at -> data.getShort(at) & 0xffff }
        def utf8 = { int i -> new String(bytes, offsets[i] + 3, index(offsets[i] + 1), 'UTF-8') }
        int changed = 0
        for (int i = 1; i < count; i++) {
            if (offsets[i] == 0 || bytes[offsets[i]] != 10) continue
            int owner = index(offsets[i] + 1)
            int nameAndType = index(offsets[i] + 3)
            if (utf8(index(offsets[owner] + 1)) != FROM) continue
            if (!utf8(index(offsets[nameAndType] + 1)).startsWith('getProperty')) continue
            data.putShort(offsets[i] + 1, (short) (count + 1))
            changed++
        }
        // 新增兩個常數：count = 類別名稱（Utf8）、count + 1 = 類別
        byte[] name = TO.getBytes('UTF-8')
        data.putShort(8, (short) (count + 2))
        output.write(bytes, 0, pos)
        output.write(1)
        output.write(name.length >> 8)
        output.write(name.length & 0xff)
        output.write(name)
        output.write(7)
        output.write(count >> 8)
        output.write(count & 0xff)
        output.write(bytes, pos, bytes.length - pos)
        return changed
    }
}
