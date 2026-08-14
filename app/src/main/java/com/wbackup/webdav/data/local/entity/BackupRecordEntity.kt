package com.wbackup.webdav.data.local.entity

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import com.wbackup.webdav.domain.model.BackupResultStatus
import com.wbackup.webdav.domain.model.BackupTrigger

/**
 * 一次完整备份任务的汇总记录，对应需求「七、备份记录」。
 */
@Entity(tableName = "backup_records")
data class BackupRecordEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,

    val startTime: Long,
    val endTime: Long? = null,

    val trigger: BackupTrigger = BackupTrigger.MANUAL,
    val status: BackupResultStatus = BackupResultStatus.NEVER,

    val folderCount: Int = 0,
    val totalFiles: Int = 0,
    val successCount: Int = 0,
    val failedCount: Int = 0,
    val skippedCount: Int = 0,

    /** 实际上传的字节数（不含跳过的文件） */
    val uploadedBytes: Long = 0L,

    /** 总耗时（毫秒） */
    val durationMs: Long = 0L,

    /** 整体失败时的错误描述 */
    val errorMessage: String? = null
)

/**
 * 某次备份中，单个文件夹的执行结果明细。
 */
@Entity(
    tableName = "backup_folder_results",
    foreignKeys = [
        ForeignKey(
            entity = BackupRecordEntity::class,
            parentColumns = ["id"],
            childColumns = ["recordId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index("recordId")]
)
data class BackupFolderResultEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,

    val recordId: Long,

    /** 关联的文件夹配置 id；配置被删除后仍保留历史，故不设外键 */
    val folderId: Long,
    val folderName: String,
    val remotePath: String,

    val status: BackupResultStatus = BackupResultStatus.NEVER,
    val totalFiles: Int = 0,
    val successCount: Int = 0,
    val failedCount: Int = 0,
    val skippedCount: Int = 0,
    val uploadedBytes: Long = 0L,
    val durationMs: Long = 0L,
    val errorMessage: String? = null
)

/**
 * 失败文件明细，用于「查看详情」中展示失败列表及原因。
 */
@Entity(
    tableName = "backup_failed_files",
    foreignKeys = [
        ForeignKey(
            entity = BackupRecordEntity::class,
            parentColumns = ["id"],
            childColumns = ["recordId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index("recordId")]
)
data class BackupFailedFileEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,

    val recordId: Long,
    val folderName: String,

    /** 相对文件夹根目录的路径，如 sub/dir/photo.jpg */
    val relativePath: String,

    val fileSize: Long = 0L,
    val errorMessage: String,
    val timestamp: Long = System.currentTimeMillis()
)
