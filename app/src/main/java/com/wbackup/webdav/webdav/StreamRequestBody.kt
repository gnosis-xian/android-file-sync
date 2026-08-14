package com.wbackup.webdav.webdav

import okhttp3.MediaType
import okhttp3.RequestBody
import okio.BufferedSink
import java.io.IOException
import java.io.InputStream

/** 按需打开输入流的提供者，让 webdav 层不直接依赖 SAF / ContentResolver。 */
fun interface StreamProvider {
    @Throws(IOException::class)
    fun open(): InputStream
}

/**
 * 流式上传请求体，边读边写并回调进度。
 *
 * 进度回调的第 1 个参数为「自上次回调以来的增量(delta)」而非累计字节数：
 * 这样上层在并发上传时可以把多个文件的 delta 直接原子累加到总进度，不会互相覆盖。
 *
 * 注意：这里刻意 **不** 声明为 one-shot。因为 Digest 认证首次握手可能触发重发，
 * one-shot body 在重发时会直接抛异常。重发时 [writeTo] 会被再次调用，
 * 此时通过 `written = 0` 重置本次尝试的进度基线，UI 上表现为该文件重新开始。
 */
class StreamRequestBody(
    private val provider: StreamProvider,
    private val length: Long,
    private val mediaType: MediaType?,
    private val onProgress: (bytesWritten: Long, total: Long) -> Unit
) : RequestBody() {

    override fun contentType(): MediaType? = mediaType

    override fun contentLength(): Long = length

    override fun writeTo(sink: BufferedSink) {
        val buffer = ByteArray(BUFFER_SIZE)
        var written = 0L
        var lastNotified = 0L
        provider.open().use { input ->
            while (true) {
                val read = input.read(buffer)
                if (read == -1) break
                sink.write(buffer, 0, read)
                written += read
                // 限流回调，避免小文件高频刷新拖慢 UI。
                // 上报「自上次回调以来的增量(delta)」而非累计值：
                // 这样 BackupEngine 在并发上传时可直接把 delta 原子累加到总进度，
                // 多个协程不会互相覆盖（详见 BackupEngine.processOneFile）。
                if (written - lastNotified >= NOTIFY_STEP || written == length) {
                    val delta = written - lastNotified
                    lastNotified = written
                    onProgress(delta, length)
                }
            }
        }
        if (lastNotified != written) onProgress(written - lastNotified, length)
    }

    private companion object {
        const val BUFFER_SIZE = 256 * 1024
        const val NOTIFY_STEP = 256 * 1024L
    }
}
