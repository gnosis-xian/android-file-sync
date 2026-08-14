package com.wbackup.webdav

import com.wbackup.webdav.backup.IncrementalRule
import com.wbackup.webdav.data.prefs.ServerConfig
import com.wbackup.webdav.webdav.StreamProvider
import com.wbackup.webdav.webdav.WebDavClient
import com.wbackup.webdav.webdav.TransferChannelSelector
import com.wbackup.webdav.domain.model.TransferChannel
import com.wbackup.webdav.webdav.WebDavException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.FixMethodOrder
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.MethodSorters
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.ByteArrayInputStream
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.max

/**
 * 真机 / 模拟器上的 WebDAV 端到端测试。
 *
 * 依赖宿主机运行 `tools/webdav_test_server.py`（监听 8099，账号 wbuser/wbpass），
 * 模拟器通过 10.0.2.2 访问宿主回环地址。
 *
 * 覆盖需求：
 * - 「一、3」连接测试（成功 / 认证失败 / 地址错误）
 * - 「四、4」保持目录结构（递归 MKCOL）
 * - 「四、1」文件上传与实时进度
 * - 「五」增量判定所依赖的远端属性读取（大小 + 修改时间）
 * - 「七、3」中文与特殊字符路径编码
 */
@RunWith(AndroidJUnit4::class)
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class WebDavClientE2ETest {

    private val base = "http://10.0.2.2:8099"

    private fun client(
        user: String = "wbuser",
        pass: String = "wbpass",
        url: String = base
    ) = WebDavClient(ServerConfig(internalUrl = url, username = user, password = pass))

    private fun bytesOf(size: Int, seed: Int = 0): ByteArray =
        ByteArray(size) { ((it + seed) % 251).toByte() }

    private fun provider(data: ByteArray) = StreamProvider { ByteArrayInputStream(data) }

    // ------------------------------------------------------------------

    @Test
    fun t01_连接成功() = runBlocking {
        client().use { c ->
            val r = c.testConnection()
            assertTrue("连接应成功，实际：${r.message}", r.success)
        }
    }

    @Test
    fun t02_密码错误应识别为认证失败() = runBlocking {
        client(pass = "wrong-password").use { c ->
            val r = c.testConnection()
            assertFalse(r.success)
            assertTrue("应提示认证失败，实际：${r.message}", r.message.contains("认证失败"))
        }
    }

    @Test
    fun t03_地址不可达应给出可读错误() = runBlocking {
        client(url = "http://10.0.2.2:1/").use { c ->
            val r = c.testConnection()
            assertFalse(r.success)
            assertTrue("错误信息不应为空", r.message.isNotBlank())
        }
    }

    @Test
    fun t04_递归创建多级目录() = runBlocking {
        client().use { c ->
            c.ensureDirectory("/e2e/level1/level2/level3/")
            val l2 = c.listDirectory("/e2e/level1/level2/")
            assertTrue("level3 应已创建，实际：${l2.keys}", l2.containsKey("level3"))
        }
    }

    @Test
    fun t05_上传文件并回报进度() = runBlocking {
        val data = bytesOf(512 * 1024) // 512KB，足以产生多次进度回调
        var sum = 0L
        client().use { c ->
            c.ensureDirectory("/e2e/upload/")
            c.upload("/e2e/upload/blob.bin", data.size.toLong(), "application/octet-stream", provider(data)) { delta, total ->
                // 注意：进度回调的第 1 个参数已是「自上次以来的增量(delta)」
                sum += delta
                assertEquals(data.size.toLong(), total)
            }
            val listing = c.listDirectory("/e2e/upload/")
            val remote = listing["blob.bin"]
            assertNotNull("远端应存在 blob.bin，实际：${listing.keys}", remote)
            assertEquals(data.size.toLong(), remote!!.contentLength)
            assertFalse(remote.isDirectory)
            assertTrue("应有修改时间", remote.lastModified > 0)
        }
        assertEquals("增量之和应等于文件总长", data.size.toLong(), sum)
    }

    @Test
    fun t06_中文与空格路径正确编码() = runBlocking {
        val data = "中文内容测试 content".toByteArray(Charsets.UTF_8)
        client().use { c ->
            c.ensureDirectory("/e2e/中文 目录/子目录/")
            c.upload("/e2e/中文 目录/子目录/照片 #1.txt", data.size.toLong(), "text/plain", provider(data)) { _, _ -> }
            val listing = c.listDirectory("/e2e/中文 目录/子目录/")
            assertTrue("中文文件名应可回读，实际：${listing.keys}", listing.containsKey("照片 #1.txt"))
            assertEquals(data.size.toLong(), listing["照片 #1.txt"]!!.contentLength)
        }
    }

    @Test
    fun t07_增量判定_内容未变应跳过() = runBlocking {
        val data = bytesOf(4096, seed = 7)
        client().use { c ->
            c.ensureDirectory("/e2e/incr/")
            c.upload("/e2e/incr/same.bin", data.size.toLong(), null, provider(data)) { _, _ -> }
            val remote = c.listDirectory("/e2e/incr/")["same.bin"]
            assertNotNull(remote)
            // 本地时间取远端时间（服务端写入时刻），模拟「文件未改动」
            val skip = IncrementalRule.shouldSkip(
                localSize = data.size.toLong(),
                localMtime = remote!!.lastModified,
                remote = remote
            )
            assertTrue("大小与时间一致时应跳过", skip)
        }
    }

    @Test
    fun t08_增量判定_内容变化应重传() = runBlocking {
        val first = bytesOf(4096, seed = 1)
        val second = bytesOf(8192, seed = 2)
        client().use { c ->
            c.ensureDirectory("/e2e/incr/")
            c.upload("/e2e/incr/changed.bin", first.size.toLong(), null, provider(first)) { _, _ -> }
            val before = c.listDirectory("/e2e/incr/")["changed.bin"]!!

            val skip = IncrementalRule.shouldSkip(
                localSize = second.size.toLong(),
                localMtime = System.currentTimeMillis(),
                remote = before
            )
            assertFalse("大小不同必须重传", skip)

            // 真正覆盖写，验证远端长度随之更新
            c.upload("/e2e/incr/changed.bin", second.size.toLong(), null, provider(second)) { _, _ -> }
            val after = c.listDirectory("/e2e/incr/")["changed.bin"]!!
            assertEquals(second.size.toLong(), after.contentLength)
        }
    }

    @Test
    fun t09_目录不存在时列目录返回空而非抛异常() = runBlocking {
        client().use { c ->
            val listing = c.listDirectory("/e2e/definitely-not-exists-${System.currentTimeMillis()}/")
            assertTrue("不存在的目录应返回空 Map", listing.isEmpty())
        }
    }

    @Test
    fun t10_零字节文件也能上传() = runBlocking {
        client().use { c ->
            c.ensureDirectory("/e2e/edge/")
            c.upload("/e2e/edge/empty.txt", 0L, "text/plain", provider(ByteArray(0))) { _, _ -> }
            val listing = c.listDirectory("/e2e/edge/")
            assertTrue("空文件应存在，实际：${listing.keys}", listing.containsKey("empty.txt"))
            assertEquals(0L, listing["empty.txt"]!!.contentLength)
        }
    }

    @Test
    fun t11_认证失败时上传抛出可读异常() = runBlocking {
        client(pass = "bad").use { c ->
            val err = runCatching {
                c.upload("/e2e/edge/denied.txt", 3L, "text/plain", provider("abc".toByteArray())) { _, _ -> }
            }.exceptionOrNull()
            assertNotNull("认证失败必须抛异常", err)
            assertTrue("应为 WebDavException，实际 ${err!!::class.java}", err is WebDavException)
            assertTrue("错误信息不应为空", (err as WebDavException).userMessage.isNotBlank())
        }
    }

    @Test
    fun t12_同一会话重复确保目录不重复建() = runBlocking {
        client().use { c ->
            repeat(3) { c.ensureDirectory("/e2e/repeat/a/b/") }
            val listing = c.listDirectory("/e2e/repeat/a/")
            assertTrue(listing.containsKey("b"))
        }
    }

    @Test
    fun t13_并发上传多个文件均成功且字节一致() = runBlocking {
        val files = List(6) { idx -> "conc-$idx.bin" to bytesOf(64 * 1024, seed = idx) }
        client().use { c ->
            c.ensureDirectory("/e2e/concurrent/")
            // 并发发起多个 PUT：验证客户端在并发下不串台、连接池/调度器不耗尽
            files.map { (name, data) ->
                async {
                    c.upload(
                        "/e2e/concurrent/$name", data.size.toLong(),
                        "application/octet-stream", provider(data)
                    ) { _, _ -> }
                }
            }.awaitAll()
            val listing = c.listDirectory("/e2e/concurrent/")
            for ((name, data) in files) {
                val remote = listing[name]
                assertNotNull("远端应存在 $name，实际：${listing.keys}", remote)
                assertEquals(data.size.toLong(), remote!!.contentLength)
            }
        }
    }

    // ------------------------------------------------------------------
    // 双通道（内网优先 / 外网兜底）选择
    // ------------------------------------------------------------------

    @Test
    fun t14_双通道都通时优先选内网() = runBlocking {
        val choice = TransferChannelSelector.select(
            ServerConfig(internalUrl = base, externalUrl = base, username = "wbuser", password = "wbpass")
        )
        assertNotNull("应选出通道", choice)
        assertEquals(TransferChannel.INTERNAL, choice!!.channel)
        assertEquals(base, choice.url)
    }

    @Test
    fun t15_内网不通时回退外网() = runBlocking {
        val choice = TransferChannelSelector.select(
            ServerConfig(
                internalUrl = "http://10.0.2.2:9999",
                externalUrl = base,
                username = "wbuser",
                password = "wbpass"
            )
        )
        assertNotNull("应回退到外网", choice)
        assertEquals(TransferChannel.EXTERNAL, choice!!.channel)
        assertEquals(base, choice.url)
    }

    @Test
    fun t16_仅配置外网时走外网() = runBlocking {
        val choice = TransferChannelSelector.select(
            ServerConfig(internalUrl = "", externalUrl = base, username = "wbuser", password = "wbpass")
        )
        assertNotNull(choice)
        assertEquals(TransferChannel.EXTERNAL, choice!!.channel)
    }

    /**
     * 回归测试：设置项「同时上传文件数」必须真正生效。
     * 客户端 OkHttp Dispatcher 的 maxRequestsPerHost = uploadConcurrency，
     * 因此并发 PUT 的「请求体写入」峰值不应超过该值。这里一次性发起远超上限的文件数，
     * 通过统计同时处于写入状态的请求体数量，验证并发被严格限制（不会失控地全部同时发起）。
     */
    @Test
    fun t17_并发上传数受限于uploadConcurrency() = runBlocking {
        val concurrency = 4
        val totalFiles = 24
        val inflight = AtomicInteger(0)
        val maxObserved = AtomicInteger(0)

        // 在请求体真正开始写入（open）时计数、写入结束时（close）减计，
        // 这样统计的是「真正在传」的并发数，而非协程数量。
        class CountingStream(data: ByteArray, private val onClose: () -> Unit) : ByteArrayInputStream(data) {
            override fun close() {
                onClose()
                super.close()
            }
        }

        fun countingProvider(data: ByteArray) = StreamProvider {
            val cur = inflight.incrementAndGet()
            maxObserved.updateAndGet { max(it, cur) }
            CountingStream(data) { inflight.decrementAndGet() }
        }

        val c = WebDavClient(
            ServerConfig(internalUrl = base, username = "wbuser", password = "wbpass"),
            uploadConcurrency = concurrency
        )
        val files = List(totalFiles) { idx -> "cap-$idx.bin" to bytesOf(256 * 1024, seed = idx) }
        c.use { cli ->
            cli.ensureDirectory("/e2e/cap/")
            files.map { (name, data) ->
                async {
                    cli.upload(
                        "/e2e/cap/$name", data.size.toLong(),
                        "application/octet-stream", countingProvider(data)
                    ) { _, _ -> }
                }
            }.awaitAll()
            val listing = cli.listDirectory("/e2e/cap/")
            for ((name, data) in files) {
                assertEquals("远端应存在 $name", data.size.toLong(), listing[name]?.contentLength ?: -1L)
            }
            val peak = maxObserved.get()
            assertTrue(
                "同时上传数应被 uploadConcurrency($concurrency) 限制，实测峰值=$peak 远超上限（并发失控）",
                peak <= concurrency + 2
            )
        }
    }
}
