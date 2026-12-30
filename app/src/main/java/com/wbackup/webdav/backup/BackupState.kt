package com.wbackup.webdav.backup

import com.wbackup.webdav.domain.model.BackupResultStatus
import com.wbackup.webdav.domain.model.BackupTrigger
import com.wbackup.webdav.domain.model.FolderRunStatus
import com.wbackup.webdav.domain.model.LogLevel
import com.wbackup.webdav.domain.model.SessionPhase
import com.wbackup.webdav.domain.model.TransferChannel

/** 实时日志条目，对应需求「三、3 实时日志」 */
data class LogEntry(
    val id: Long,
    val time: Long,
    val level: LogLevel,
    val folderName: String,
    val path: String,
    val message: String = "",
    /** 该日志对应的传输通道；选通道前的日志为 null */
    val channel: TransferChannel? = null
)

/** 单个文件夹的实时进度，对应需求「三、2 文件夹级别进度」 */
data class FolderProgress(
    val folderId: Long,
    val name: String,
    val remotePath: String,
    val status: FolderRunStatus = FolderRunStatus.WAITING,
    val totalFiles: Int = 0,
    val processedFiles: Int = 0,
    val successCount: Int = 0,
    val failedCount: Int = 0,
    val skippedCount: Int = 0,
    val totalBytes: Long = 0L,
    val uploadedBytes: Long = 0L,
    val startTime: Long? = null,
    val endTime: Long? = null,
    val currentFile: String? = null,
    val error: String? = null
) {
    /** 0f..1f，文件数为 0 时按已结束处理 */
    val fraction: Float
        get() = when {
            totalFiles <= 0 -> if (status == FolderRunStatus.COMPLETED) 1f else 0f
            else -> (processedFiles.toFloat() / totalFiles).coerceIn(0f, 1f)
        }

    val durationMs: Long
        get() {
            val start = startTime ?: return 0L
            return ((endTime ?: System.currentTimeMillis()) - start).coerceAtLeast(0L)
        }

    val isFinished: Boolean
        get() = status == FolderRunStatus.COMPLETED ||
            status == FolderRunStatus.FAILED ||
            status == FolderRunStatus.CANCELLED
}

/** 失败文件明细 */
data class FailureItem(
    val folderName: String,
    val relativePath: String,
    val fileSize: Long,
    val error: String
)

/** 单个文件的传输状态，用于进度页「文件传输总览」按状态分组排序展示 */
enum class FileTransferStatus {
    /** 排队中，尚未开始上传（含未轮到并发槽位的文件） */
    PENDING,
    /** 正在上传 */
    UPLOADING,
    /** 上传失败 */
    FAILED,
    /** 上传成功 */
    UPLOADED,
    /** 增量一致，已跳过 */
    SKIPPED
}

/** 单个文件的实时传输状态，对应需求「上传中/待上传/已上传/上传失败 总览」 */
data class FileTransferProgress(
    /** 唯一键：文件夹 id + 相对路径，避免同名文件冲突 */
    val key: String,
    val folderName: String,
    val fileName: String,
    val totalBytes: Long,
    val uploadedBytes: Long,
    val speedBytesPerSec: Long,
    /** 传输状态：决定分组与排序 */
    val status: FileTransferStatus = FileTransferStatus.UPLOADING,
    /** 失败时的错误描述，仅 FAILED 状态有意义 */
    val error: String? = null
) {
    /** 0f..1f；空文件按已完成处理 */
    val fraction: Float
        get() = if (totalBytes <= 0L) 1f else (uploadedBytes.toFloat() / totalBytes).coerceIn(0f, 1f)
}

/** 备份完成后的汇总报告，对应需求「三、4 备份完成后」 */
data class BackupSummary(
    val recordId: Long,
    val status: BackupResultStatus,
    val folderCount: Int,
    val totalFiles: Int,
    val successCount: Int,
    val failedCount: Int,
    val skippedCount: Int,
    val uploadedBytes: Long,
    val durationMs: Long,
    val failures: List<FailureItem>,
    val errorMessage: String? = null
)

/**
 * 一次备份会话的完整可观察状态。
 * UI 层只 collect 这一个 StateFlow 即可渲染整个进度页。
 */
data class BackupSessionState(
    val phase: SessionPhase = SessionPhase.IDLE,
    val trigger: BackupTrigger = BackupTrigger.MANUAL,

    val startTime: Long = 0L,
    val endTime: Long? = null,

    val totalFiles: Int = 0,
    val processedFiles: Int = 0,

    /** 待处理文件的字节总量（扫描阶段统计得出） */
    val totalBytes: Long = 0L,

    /**
     * 已处理字节：**所有已处理完的文件**的字节数之和（含跳过与失败的文件），
     * 与 [processedFiles] 同口径，用于整体进度与剩余时间——否则增量备份（大量跳过）
     * 或存在失败文件时，进度条会永远走不到 100%。
     * 真正通过网络成功传输的字节数见 [uploadedBytes]。
     */
    val processedBytes: Long = 0L,

    /** 真正通过网络传输的字节数 */
    val uploadedBytes: Long = 0L,

    val currentFolderName: String? = null,
    val currentFileName: String? = null,

    /** 扫描阶段已发现的文件数，用于 PREPARING 阶段的即时反馈 */
    val scannedFiles: Int = 0,

    val folders: List<FolderProgress> = emptyList(),
    val logs: List<LogEntry> = emptyList(),

    val summary: BackupSummary? = null,
    val fatalError: String? = null,

    /** 用户已点击取消，正在收尾 */
    val cancelling: Boolean = false,

    /** 本次备份实际使用的传输通道（内网/外网），选通道前为 null */
    val activeChannel: TransferChannel? = null,

    /** 正在上传的文件列表（小体量，按节拍刷新）：用于进度页给「上传中」行叠加实时进度与速度 */
    val activeTransfers: List<FileTransferProgress> = emptyList(),

    /** 全量文件传输台账（含待上传/上传中/已上传/失败/跳过），按状态分组排序，供进度页分页展示 */
    val fileLedger: List<FileTransferProgress> = emptyList(),

    /**
     * 台账各状态的数量。由引擎在重建台账时顺带算出（O(n) 只在重建节拍发生一次），
     * 免得界面每次重组都对着几万条台账做一遍分组统计。
     */
    val ledgerCounts: Map<FileTransferStatus, Int> = emptyMap(),

    /**
     * 台账是否被截断：待备份文件数超过引擎的跟踪上限时，
     * 「文件传输总览」只列出前 N 个（上传与统计仍然覆盖全部文件）。
     */
    val ledgerTruncated: Boolean = false,

    /** 当前总上传速度（字节/秒），用于进度页顶部汇总展示 */
    val totalSpeedBytesPerSec: Long = 0L
) {

    val isActive: Boolean
        get() = phase == SessionPhase.PREPARING || phase == SessionPhase.RUNNING

    /** 整体进度 0f..1f。按字节加权，比纯文件数更贴近真实体感 */
    val overallFraction: Float
        get() = when {
            totalBytes > 0L -> (processedBytes.toFloat() / totalBytes).coerceIn(0f, 1f)
            totalFiles > 0 -> (processedFiles.toFloat() / totalFiles).coerceIn(0f, 1f)
            phase == SessionPhase.FINISHED -> 1f
            else -> 0f
        }

    val elapsedMs: Long
        get() {
            if (startTime <= 0L) return 0L
            return ((endTime ?: System.currentTimeMillis()) - startTime).coerceAtLeast(0L)
        }

    /**
     * 预估剩余时间（毫秒），无法估算时返回 null。
     *
     * 采用「按已完成工作量线性外推」而不是「剩余字节 / 平均网速」：
     * 增量备份中大量文件会被跳过（几乎不耗时），后者会把剩余时间估得离谱。
     */
    val etaMillis: Long?
        get() {
            if (phase != SessionPhase.RUNNING) return null
            val elapsed = elapsedMs
            if (elapsed < MIN_ELAPSED_FOR_ETA) return null
            return when {
                totalBytes > 0L && processedBytes > 0L -> {
                    val remaining = (totalBytes - processedBytes).coerceAtLeast(0L)
                    (elapsed.toDouble() * remaining / processedBytes).toLong()
                }

                totalFiles > 0 && processedFiles > 0 -> {
                    val remaining = (totalFiles - processedFiles).coerceAtLeast(0)
                    (elapsed.toDouble() * remaining / processedFiles).toLong()
                }

                else -> null
            }
        }

    /** 平均上传速度（字节/秒），用于进度页展示 */
    val speedBytesPerSec: Long
        get() {
            val elapsedSec = elapsedMs / 1000.0
            if (elapsedSec < 1.0 || uploadedBytes <= 0L) return 0L
            return (uploadedBytes / elapsedSec).toLong()
        }

    private companion object {
        const val MIN_ELAPSED_FOR_ETA = 3000L
    }
}
