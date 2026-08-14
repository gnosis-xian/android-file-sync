package com.wbackup.webdav.data.local.dao

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import com.wbackup.webdav.data.local.entity.BackupFolderEntity
import com.wbackup.webdav.domain.model.BackupResultStatus
import kotlinx.coroutines.flow.Flow

@Dao
interface BackupFolderDao {

    @Query("SELECT * FROM backup_folders ORDER BY sortOrder ASC, id ASC")
    fun observeAll(): Flow<List<BackupFolderEntity>>

    @Query("SELECT * FROM backup_folders ORDER BY sortOrder ASC, id ASC")
    suspend fun getAll(): List<BackupFolderEntity>

    @Query("SELECT * FROM backup_folders WHERE id = :id")
    suspend fun getById(id: Long): BackupFolderEntity?

    @Query("SELECT * FROM backup_folders WHERE id IN (:ids) ORDER BY sortOrder ASC, id ASC")
    suspend fun getByIds(ids: List<Long>): List<BackupFolderEntity>

    @Query("SELECT * FROM backup_folders WHERE selected = 1 ORDER BY sortOrder ASC, id ASC")
    suspend fun getSelected(): List<BackupFolderEntity>

    /** 自动备份任务的取数口径：仅取单独开启了自动备份的文件夹 */
    @Query("SELECT * FROM backup_folders WHERE autoBackupEnabled = 1 ORDER BY sortOrder ASC, id ASC")
    suspend fun getAutoBackupEnabled(): List<BackupFolderEntity>

    @Query("SELECT COUNT(*) FROM backup_folders WHERE localUri = :localUri")
    suspend fun countByLocalUri(localUri: String): Int

    @Query("SELECT IFNULL(MAX(sortOrder), -1) + 1 FROM backup_folders")
    suspend fun nextSortOrder(): Int

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(folder: BackupFolderEntity): Long

    @Update
    suspend fun update(folder: BackupFolderEntity)

    @Update
    suspend fun updateAll(folders: List<BackupFolderEntity>)

    @Delete
    suspend fun delete(folder: BackupFolderEntity)

    @Query("DELETE FROM backup_folders WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query("UPDATE backup_folders SET selected = :selected WHERE id = :id")
    suspend fun setSelected(id: Long, selected: Boolean)

    /** 「全选 / 全不选」批量操作 */
    @Query("UPDATE backup_folders SET selected = :selected")
    suspend fun setAllSelected(selected: Boolean)

    @Query("UPDATE backup_folders SET autoBackupEnabled = :enabled WHERE id = :id")
    suspend fun setAutoBackupEnabled(id: Long, enabled: Boolean)

    @Query(
        """
        UPDATE backup_folders
        SET lastBackupTime = :time, lastBackupStatus = :status, lastBackupMessage = :message
        WHERE id = :id
        """
    )
    suspend fun updateLastBackup(
        id: Long,
        time: Long,
        status: BackupResultStatus,
        message: String?
    )

    /**
     * 重排序：按传入的 id 顺序重写 sortOrder，整体放在一个事务里，
     * 避免拖拽过程中出现中间态导致列表跳动。
     */
    @Transaction
    suspend fun reorder(orderedIds: List<Long>) {
        orderedIds.forEachIndexed { index, id -> setSortOrder(id, index) }
    }

    @Query("UPDATE backup_folders SET sortOrder = :sortOrder WHERE id = :id")
    suspend fun setSortOrder(id: Long, sortOrder: Int)
}
