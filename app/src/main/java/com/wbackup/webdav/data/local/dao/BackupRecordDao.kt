package com.wbackup.webdav.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import com.wbackup.webdav.data.local.entity.BackupFailedFileEntity
import com.wbackup.webdav.data.local.entity.BackupFolderResultEntity
import com.wbackup.webdav.data.local.entity.BackupRecordEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface BackupRecordDao {

    @Query("SELECT * FROM backup_records ORDER BY startTime DESC LIMIT :limit")
    fun observeRecent(limit: Int = 100): Flow<List<BackupRecordEntity>>

    @Query("SELECT * FROM backup_records WHERE id = :id")
    suspend fun getRecord(id: Long): BackupRecordEntity?

    @Query("SELECT * FROM backup_records WHERE id = :id")
    fun observeRecord(id: Long): Flow<BackupRecordEntity?>

    @Query("SELECT * FROM backup_folder_results WHERE recordId = :recordId ORDER BY id ASC")
    fun observeFolderResults(recordId: Long): Flow<List<BackupFolderResultEntity>>

    @Query("SELECT * FROM backup_failed_files WHERE recordId = :recordId ORDER BY id ASC")
    fun observeFailedFiles(recordId: Long): Flow<List<BackupFailedFileEntity>>

    @Query("SELECT * FROM backup_failed_files WHERE recordId = :recordId ORDER BY id ASC")
    suspend fun getFailedFiles(recordId: Long): List<BackupFailedFileEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertRecord(record: BackupRecordEntity): Long

    @Update
    suspend fun updateRecord(record: BackupRecordEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertFolderResult(result: BackupFolderResultEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertFolderResults(results: List<BackupFolderResultEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertFailedFiles(files: List<BackupFailedFileEntity>)

    @Query("DELETE FROM backup_records WHERE id = :id")
    suspend fun deleteRecord(id: Long)

    @Query("DELETE FROM backup_records")
    suspend fun clearAll()

    /**
     * 只保留最近 [keep] 条记录，避免历史无限增长。
     * 级联删除会自动清理明细表。
     */
    @Query(
        """
        DELETE FROM backup_records
        WHERE id NOT IN (SELECT id FROM backup_records ORDER BY startTime DESC LIMIT :keep)
        """
    )
    suspend fun trimTo(keep: Int)
}
