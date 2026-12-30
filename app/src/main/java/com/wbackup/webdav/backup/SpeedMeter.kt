package com.wbackup.webdav.backup

/**
 * 总上传速度计量器（纯逻辑，无 Android 依赖，可在 JVM 单测中直接验证）。
 *
 * 口径统一为：**每个刷新节拍内聚合到的上传字节数 ÷ 该节拍的真实耗时**，再做指数平滑。
 *
 * 相比旧实现「把单个文件分块回调的瞬时速率融合进全局值」，这样做有两个好处：
 * 1. 并发上传时得到的是各文件速率**之和**（例如 4 个文件各 1MB/s 应显示约 4MB/s，
 *    而不是只反映其中一个文件的 1MB/s）；
 * 2. 分母是稳定的节拍真实耗时，不会因为分块回调疏密不均而剧烈跳动。
 *
 * 没有新字节时调用 [onIdle]：先按 [SMOOTH_FACTOR] 快速衰减，持续空闲超过
 * [ZERO_AFTER_MS] 直接归零，避免「传输已经停了界面还挂着旧速度」。
 */
internal class SpeedMeter(private val smoothFactor: Double = SMOOTH_FACTOR) {

    private var smoothed = 0.0
    private var lastSampleTime = 0L

    /**
     * 本拍有 [bytes] 字节上传完成（[nowMs] 为当前时间戳），返回平滑后的速度（字节/秒）。
     * 首次采样按 [DEFAULT_SAMPLE_MS] 作为节拍时长估算，保证曲线平滑起步。
     */
    fun onSample(bytes: Long, nowMs: Long): Long {
        val elapsedMs = if (lastSampleTime <= 0L) DEFAULT_SAMPLE_MS else nowMs - lastSampleTime
        lastSampleTime = nowMs
        if (bytes <= 0L || elapsedMs <= 0L) return value()
        val instant = bytes * 1000.0 / elapsedMs
        smoothed = smoothed * (1 - smoothFactor) + instant * smoothFactor
        return value()
    }

    /** 本拍没有新字节，[idleMs] 为距最近一次上传的时间间隔，返回衰减后的速度（字节/秒） */
    fun onIdle(idleMs: Long): Long {
        smoothed = if (idleMs >= ZERO_AFTER_MS) 0.0 else smoothed * (1 - smoothFactor)
        return value()
    }

    /**
     * 带当前时刻的空闲调用：把采样基准推进到本拍，避免空闲很久后恢复上传时，
     * 下一次 [onSample] 把「整个空闲时长」当作分母导致速度被严重低估。
     */
    fun onIdle(idleMs: Long, nowMs: Long): Long {
        lastSampleTime = nowMs
        return onIdle(idleMs)
    }

    /** 当前速度（字节/秒） */
    fun value(): Long = if (smoothed < 1.0) 0L else smoothed.toLong()

    /** 会话开始时复位，避免上一场的残留速度被沿用 */
    fun reset() {
        smoothed = 0.0
        lastSampleTime = 0L
    }

    private companion object {
        /** 指数平滑系数：新样本占 40%，兼顾跟手与稳定 */
        const val SMOOTH_FACTOR = 0.4

        /** 首次采样的默认节拍时长（毫秒），与 [BackupEngine.TRANSFER_FLUSH_MS] 保持一致 */
        const val DEFAULT_SAMPLE_MS = 100L

        /** 超过该空闲时长直接归零（毫秒） */
        const val ZERO_AFTER_MS = 800L
    }
}
