package com.wbackup.webdav

import com.wbackup.webdav.backup.SpeedMeter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 总速度计量器测试。
 *
 * 这里锁定的是进度页「速度」的口径：并发上传时必须反映各文件速率之和，
 * 空闲时必须衰减到 0，而不是残留旧值。
 */
class SpeedMeterTest {

    @Test
    fun `并发上传时速度是各文件之和而非单个文件`() {
        val meter = SpeedMeter()
        // 100ms 内 3 个文件各传 256KB = 768KB，聚合速率约 7.5MB/s
        val speed = meter.onSample(768L * 1024, nowMs = 100L)
        // 首次采样按默认节拍估算再平滑（0.4 权重），应落在 3MB/s 上下而不是单文件的 2.5MB/s
        assertTrue("期望 3MB/s 量级，实际 $speed", speed in 2_900_000..3_300_000)
    }

    @Test
    fun `持续采样会收敛到真实聚合速率`() {
        val meter = SpeedMeter()
        var now = 0L
        var last = 0L
        // 每 100ms 传 1MB，即 10MB/s，重复多拍
        repeat(12) {
            now += 100
            last = meter.onSample(1024L * 1024, now)
        }
        assertTrue("应收敛到 10MB/s 附近，实际 $last", last in 9_500_000..10_500_000)
    }

    @Test
    fun `短暂间隙后速度衰减而不是立刻归零`() {
        val meter = SpeedMeter()
        meter.onSample(1024L * 1024, nowMs = 100L)
        val before = meter.value()
        val decayed = meter.onIdle(idleMs = 200L)
        assertTrue("应小于满速 $before，实际 $decayed", decayed < before)
        assertTrue("短暂间隙不应直接归零", decayed > 0L)
    }

    @Test
    fun `长时间无数据时速度归零`() {
        val meter = SpeedMeter()
        meter.onSample(1024L * 1024, nowMs = 100L)
        assertEquals(0L, meter.onIdle(idleMs = 2_000L))
    }

    @Test
    fun `长时间空闲后恢复上传速度不被空闲时长摊薄`() {
        val meter = SpeedMeter()
        // 先正常采样到 10MB/s 量级
        repeat(6) { meter.onSample(1024L * 1024, (it + 1) * 100L) }
        // 空闲 30 秒，每拍推进采样基准（含最后一拍把基准推到 30_100）
        var now = 600L
        repeat(300) {
            now += 100
            meter.onIdle(idleMs = now - 100L, nowMs = now)
        }
        assertEquals(0L, meter.value())
        // 恢复后 100ms 传 1MB：应接近 10MB/s * 0.4 = 4MB/s，而不是被 30 秒分母压成几十 KB/s
        val resumed = meter.onSample(1024L * 1024, now + 100L)
        assertTrue("空闲恢复后速度不应被摊薄，实际 $resumed", resumed in 3_800_000..4_500_000)
    }

    @Test
    fun `复位后不再沿用上一场的残留速度`() {
        val meter = SpeedMeter()
        meter.onSample(5 * 1024L * 1024, nowMs = 100L)
        assertTrue(meter.value() > 0L)
        meter.reset()
        assertEquals(0L, meter.value())
        // 复位后首拍仍按默认节拍估算，避免出现除零或异常大值
        val afterReset = meter.onSample(1024L * 1024, nowMs = 500L)
        assertTrue("复位后首拍应回到 4MB/s 量级，实际 $afterReset", afterReset in 4_000_000..4_400_000)
    }
}
