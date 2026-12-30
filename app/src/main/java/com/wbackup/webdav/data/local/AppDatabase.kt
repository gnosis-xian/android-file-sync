package com.wbackup.webdav.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverters
import com.wbackup.webdav.data.local.dao.BackupFolderDao
import com.wbackup.webdav.data.local.dao.BackupRecordDao
import com.wbackup.webdav.data.local.entity.BackupFailedFileEntity
import com.wbackup.webdav.data.local.entity.BackupFolderEntity
import com.wbackup.webdav.data.local.entity.BackupFolderResultEntity
import com.wbackup.webdav.data.local.entity.BackupRecordEntity

@Database(
    entities = [
        BackupFolderEntity::class,
        BackupRecordEntity::class,
        BackupFolderResultEntity::class,
        BackupFailedFileEntity::class
    ],
    version = 1,
    exportSchema = true
)
@TypeConverters(Converters::class)
abstract class AppDatabase : RoomDatabase() {

    abstract fun folderDao(): BackupFolderDao
    abstract fun recordDao(): BackupRecordDao

    companion object {
        private const val DB_NAME = "webdav_backup.db"

        @Volatile
        private var instance: AppDatabase? = null

        fun getInstance(context: Context): AppDatabase =
            instance ?: synchronized(this) {
                instance ?: build(context.applicationContext).also { instance = it }
            }

        private fun build(context: Context): AppDatabase =
            Room.databaseBuilder(context, AppDatabase::class.java, DB_NAME)
                // Room 在 Android 上已默认执行 PRAGMA foreign_keys=ON，
                // 子表声明的 ON DELETE CASCADE 会随主记录删除自动生效；这里启用 WAL 提升读写并发。
                .setJournalMode(JournalMode.WRITE_AHEAD_LOGGING)
                .fallbackToDestructiveMigration()
                .build()
    }
}
