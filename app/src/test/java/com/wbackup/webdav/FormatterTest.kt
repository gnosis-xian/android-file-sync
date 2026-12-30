package com.wbackup.webdav

import com.wbackup.webdav.util.Formatter
import org.junit.Assert.assertEquals
import org.junit.Test

/** 展示层格式化测试，覆盖进度页最常出现的边界值。 */
class FormatterTest {

    @Test
    fun `字节数按单位换算`() {
        assertEquals("0 B", Formatter.bytes(0))
        assertEquals("1023 B", Formatter.bytes(1023))
        assertEquals("1.00 KB", Formatter.bytes(1024))
        assertEquals("1.00 MB", Formatter.bytes(1024L * 1024))
        assertEquals("1.50 GB", Formatter.bytes(1024L * 1024 * 1536))
        assertEquals("-", Formatter.bytes(-1))
    }

    @Test
    fun `速度为零时不显示误导性数字`() {
        assertEquals("--", Formatter.speed(0))
        assertEquals("1.00 MB/s", Formatter.speed(1024L * 1024))
    }

    @Test
    fun `时长分档展示`() {
        assertEquals("500ms", Formatter.duration(500))
        assertEquals("3.5秒", Formatter.duration(3_500))
        assertEquals("2分03秒", Formatter.duration(123_000))
        assertEquals("1小时02分03秒", Formatter.duration(3_723_000))
    }

    @Test
    fun `剩余时间未知时提示计算中`() {
        assertEquals("计算中…", Formatter.eta(null))
        assertEquals("计算中…", Formatter.eta(0))
        assertEquals("即将完成", Formatter.eta(500))
        assertEquals("约 30秒", Formatter.eta(30_000))
        assertEquals("约 2分03秒", Formatter.eta(123_000))
    }

    @Test
    fun `百分比自动裁剪到合法区间`() {
        assertEquals("0%", Formatter.percent(-0.5f))
        assertEquals("45%", Formatter.percent(0.456f))
        assertEquals("100%", Formatter.percent(1.8f))
    }

    @Test
    fun `无备份时间时显示从未而不是 1970`() {
        assertEquals("从未", Formatter.dateTime(null))
        assertEquals("从未", Formatter.dateTime(0))
        assertEquals("从未备份", Formatter.relative(null))
    }

    @Test
    fun `未来时间不显示负数分钟前`() {
        // 设备时钟回拨或备份记录时间异常偏未来时，应显示「刚刚」而非「-5 分钟前」
        assertEquals("刚刚", Formatter.relative(System.currentTimeMillis() + 5 * 60_000))
    }
}
