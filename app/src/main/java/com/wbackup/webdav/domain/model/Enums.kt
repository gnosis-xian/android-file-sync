package com.wbackup.webdav.domain.model

/**
 * 一次备份任务（或某个文件夹）的最终结果状态。
 *
 * - [NEVER]      从未备份过
 * - [SUCCESS]    全部文件上传/跳过成功，无失败
 * - [PARTIAL]    部分成功，存在失败文件
 * - [FAILED]     整体失败（例如连不上服务器、目录无法创建）
 * - [CANCELLED]  被用户主动取消
 */
enum class BackupResultStatus {
    NEVER, SUCCESS, PARTIAL, FAILED, CANCELLED;

    companion object {
        fun fromName(value: String?): BackupResultStatus =
            entries.firstOrNull { it.name == value } ?: NEVER
    }
}

/** 备份任务的触发来源。 */
enum class BackupTrigger {
    /** 用户在主界面点击「立即备份」 */
    MANUAL,

    /** WorkManager 定时任务触发 */
    AUTO;

    companion object {
        fun fromName(value: String?): BackupTrigger =
            entries.firstOrNull { it.name == value } ?: MANUAL
    }
}

/** 备份进度页中单个文件夹卡片的实时状态。 */
enum class FolderRunStatus {
    /** 等待中 */
    WAITING,

    /** 正在扫描本地文件与远端清单 */
    SCANNING,

    /** 上传中 */
    UPLOADING,

    /** 已完成（可能含失败文件，用 failedCount 区分） */
    COMPLETED,

    /** 整体失败 */
    FAILED,

    /** 已取消 */
    CANCELLED
}

/** 整个备份会话所处的阶段。 */
enum class SessionPhase {
    /** 空闲，没有正在执行的备份 */
    IDLE,

    /** 正在做前置准备（连接校验 + 扫描文件清单） */
    PREPARING,

    /** 正在逐个文件夹上传 */
    RUNNING,

    /** 已结束（成功 / 部分成功 / 失败 / 取消），可查看汇总报告 */
    FINISHED
}

/** 实时日志的条目级别，对应需求中的 成功 ✓ / 失败 ✗ / 跳过 ↷。 */
enum class LogLevel {
    INFO, SUCCESS, FAILED, SKIPPED
}

/** 自动备份的可选间隔。 */
enum class BackupInterval(val hours: Long, val label: String) {
    H6(6, "每 6 小时"),
    H12(12, "每 12 小时"),
    H24(24, "每 24 小时");

    companion object {
        val DEFAULT = H12
        fun fromHours(hours: Long?): BackupInterval =
            entries.firstOrNull { it.hours == hours } ?: DEFAULT
    }
}
