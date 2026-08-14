package com.wbackup.webdav

import com.wbackup.webdav.backup.IncrementalRule
import com.wbackup.webdav.webdav.WebDavResource
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 增量判定规则测试（需求「五、增量备份」）。
 *
 * 这段逻辑判错的代价是不对称的：
 * - 误判为「跳过」-> 文件永远传不上去，用户以为备份了其实没有，属于数据事故；
 * - 误判为「上传」-> 只是多花流量，可接受。
 * 所以用例重点覆盖各种「拿不到元数据」的边界，确认它们都倒向重传。
 */
class IncrementalRuleTest {

    private fun remote(size: Long, mtime: Long, isDir: Boolean = false) = WebDavResource(
        path = "/backup/a.jpg",
        name = "a.jpg",
        isDirectory = isDir,
        contentLength = size,
        lastModified = mtime
    )

    private val base = 1_700_000_000_000L

    // ---------- 应当跳过 ----------

    @Test
    fun `大小一致且远端更新时跳过`() {
        assertTrue(IncrementalRule.shouldSkip(1024, base, remote(1024, base + 5_000)))
    }

    @Test
    fun `大小一致且时间完全相同时跳过`() {
        assertTrue(IncrementalRule.shouldSkip(1024, base, remote(1024, base)))
    }

    @Test
    fun `远端比本地旧但在两秒容差内时跳过`() {
        // 服务端 getlastmodified 只到秒，亚秒差异不应触发重传
        assertTrue(IncrementalRule.shouldSkip(1024, base, remote(1024, base - 1_999)))
    }

    @Test
    fun `本地修改时间未知但大小一致时视为已备份`() {
        // 某些 SAF Provider 不返回 last_modified，若坚持重传会导致每次全量
        assertTrue(IncrementalRule.shouldSkip(1024, 0L, remote(1024, base)))
    }

    @Test
    fun `空文件大小同为零时跳过`() {
        assertTrue(IncrementalRule.shouldSkip(0, base, remote(0, base)))
    }

    // ---------- 应当上传 ----------

    @Test
    fun `远端不存在时上传`() {
        assertFalse(IncrementalRule.shouldSkip(1024, base, null))
    }

    @Test
    fun `大小不一致时上传`() {
        assertFalse(IncrementalRule.shouldSkip(2048, base, remote(1024, base + 10_000)))
    }

    @Test
    fun `本地被修改且超出容差时上传`() {
        assertFalse(IncrementalRule.shouldSkip(1024, base, remote(1024, base - 2_001)))
    }

    @Test
    fun `远端同名的是目录时上传`() {
        assertFalse(IncrementalRule.shouldSkip(1024, base, remote(1024, base, isDir = true)))
    }

    @Test
    fun `远端未返回文件大小时保守上传`() {
        assertFalse(IncrementalRule.shouldSkip(1024, base, remote(-1, base)))
    }

    @Test
    fun `远端修改时间无法解析时保守上传`() {
        assertFalse(IncrementalRule.shouldSkip(1024, base, remote(1024, 0L)))
    }

    @Test
    fun `本地文件被截断变小时上传`() {
        assertFalse(IncrementalRule.shouldSkip(512, base, remote(1024, base + 10_000)))
    }
}
