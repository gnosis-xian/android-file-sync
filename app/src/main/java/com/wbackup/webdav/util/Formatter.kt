package com.wbackup.webdav.util

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * 统一的展示格式化工具。集中在一处，避免各页面各写一套导致口径不一致。
 */
object Formatter {

    private val dateTimeFormat = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.CHINA)
    private val timeFormat = SimpleDateFormat("HH:mm:ss", Locale.CHINA)
    private val shortDateTimeFormat = SimpleDateFormat("MM-dd HH:mm", Locale.CHINA)

    /** 字节数 -> 1.23 MB */
    fun bytes(value: Long): String {
        if (value < 0) return "-"
        if (value < 1024) return "$value B"
        val units = arrayOf("KB", "MB", "GB", "TB")
        var size = value.toDouble() / 1024
        var index = 0
        while (size >= 1024 && index < units.size - 1) {
            size /= 1024
            index++
        }
        return String.format(Locale.CHINA, "%.2f %s", size, units[index])
    }

    /** 速度 -> 1.23 MB/s */
    fun speed(bytesPerSec: Long): String =
        if (bytesPerSec <= 0) "--" else "${bytes(bytesPerSec)}/s"

    /** 毫秒时长 -> 1小时02分03秒 / 2分03秒 / 3.4秒 */
    fun duration(millis: Long): String {
        if (millis < 0) return "-"
        if (millis < 1000) return "${millis}ms"
        val totalSec = millis / 1000
        val hours = TimeUnit.SECONDS.toHours(totalSec)
        val minutes = TimeUnit.SECONDS.toMinutes(totalSec) % 60
        val seconds = totalSec % 60
        return when {
            hours > 0 -> String.format(Locale.CHINA, "%d小时%02d分%02d秒", hours, minutes, seconds)
            minutes > 0 -> String.format(Locale.CHINA, "%d分%02d秒", minutes, seconds)
            else -> String.format(Locale.CHINA, "%.1f秒", millis / 1000.0)
        }
    }

    /** 预估剩余时间的简短表述 */
    fun eta(millis: Long?): String {
        if (millis == null || millis <= 0) return "计算中…"
        if (millis < 1000) return "即将完成"
        val totalSec = millis / 1000
        val hours = totalSec / 3600
        val minutes = (totalSec % 3600) / 60
        val seconds = totalSec % 60
        // 补零口径与 duration() 保持一致，避免同一页面出现「2分03秒」和「2分3秒」两种写法
        return when {
            hours > 0 -> String.format(Locale.CHINA, "约 %d小时%02d分", hours, minutes)
            minutes > 0 -> String.format(Locale.CHINA, "约 %d分%02d秒", minutes, seconds)
            else -> "约 ${seconds}秒"
        }
    }

    /** 绝对时间 yyyy-MM-dd HH:mm:ss */
    fun dateTime(millis: Long?): String {
        if (millis == null || millis <= 0) return "从未"
        return synchronized(dateTimeFormat) { dateTimeFormat.format(Date(millis)) }
    }

    fun shortDateTime(millis: Long?): String {
        if (millis == null || millis <= 0) return "从未"
        return synchronized(shortDateTimeFormat) { shortDateTimeFormat.format(Date(millis)) }
    }

    fun clock(millis: Long): String =
        synchronized(timeFormat) { timeFormat.format(Date(millis)) }

    /** 相对时间：刚刚 / 5 分钟前 / 昨天 14:30 */
    fun relative(millis: Long?): String {
        if (millis == null || millis <= 0) return "从未备份"
        val diff = System.currentTimeMillis() - millis
        if (diff < 60_000) return "刚刚" // 含设备时钟回拨造成的「未来时间」，不能显示成负数分钟前
        val minutes = diff / 60_000
        if (minutes < 60) return "${minutes} 分钟前"
        val hours = minutes / 60
        if (hours < 24) return "${hours} 小时前"
        val days = hours / 24
        if (days < 7) return "${days} 天前"
        return shortDateTime(millis)
    }

    /** 百分比 0f..1f -> "45%" */
    fun percent(fraction: Float): String =
        "${(fraction.coerceIn(0f, 1f) * 100).toInt()}%"
}
