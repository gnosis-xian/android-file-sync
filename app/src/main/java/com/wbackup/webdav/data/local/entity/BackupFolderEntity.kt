package com.wbackup.webdav.data.local.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey
import com.wbackup.webdav.domain.model.BackupResultStatus

/**
 * 一个「本地文件夹 -> 远端目录」的备份配置项。
 *
 * 对应需求「二、多文件夹管理」：每个文件夹独立配置本地路径、远端目标、
 * 是否参与自动备份，并各自记录最近一次备份的时间与状态。
 */
@Entity(tableName = "backup_folders")
data class BackupFolderEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,

    /** 展示名称，默认取 SAF 目录名，用户可改 */
    val displayName: String,

    /** SAF 授予的 tree Uri 字符串，已做持久化授权 */
    val localUri: String,

    /** 便于展示的本地路径描述（由 Uri 推导，仅用于 UI） */
    val localPathLabel: String = "",

    /** 远端目标目录，始终以 / 开头且以 / 结尾，如 /backup/photos/ */
    val remotePath: String,

    /** 是否参与自动定时备份 */
    val autoBackupEnabled: Boolean = true,

    /** 主界面复选框的勾选状态，持久化以便下次打开保持 */
    val selected: Boolean = true,

    /** 列表排序序号，越小越靠前 */
    val sortOrder: Int = 0,

    /** 最近一次备份完成时间（毫秒），从未备份为 null */
    val lastBackupTime: Long? = null,

    /** 最近一次备份结果状态 */
    @ColumnInfo(defaultValue = "NEVER")
    val lastBackupStatus: BackupResultStatus = BackupResultStatus.NEVER,

    /** 最近一次备份的简短摘要，如「上传 12，跳过 30」或错误原因 */
    val lastBackupMessage: String? = null,

    val createdAt: Long = System.currentTimeMillis()
)
