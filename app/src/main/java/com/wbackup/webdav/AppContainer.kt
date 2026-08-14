package com.wbackup.webdav

import android.content.Context
import com.wbackup.webdav.backup.BackupEngine
import com.wbackup.webdav.data.local.AppDatabase
import com.wbackup.webdav.data.local.dao.BackupFolderDao
import com.wbackup.webdav.data.local.dao.BackupRecordDao
import com.wbackup.webdav.data.prefs.SecureStore
import com.wbackup.webdav.data.prefs.SettingsRepository
import com.wbackup.webdav.data.repository.FolderRepository

/**
 * 手写依赖容器（Service Locator）。
 *
 * 这个规模的 App 引入 Hilt 属于杀鸡用牛刀：多一个注解处理器、多一层构建复杂度，
 * 换来的收益有限。这里用一个持有全部单例的容器，配合 ViewModel 工厂即可，
 * 依赖关系一目了然，也方便在测试中替换实现。
 */
class AppContainer(context: Context) {

    val appContext: Context = context.applicationContext

    private val database: AppDatabase by lazy { AppDatabase.getInstance(appContext) }

    val folderDao: BackupFolderDao by lazy { database.folderDao() }
    val recordDao: BackupRecordDao by lazy { database.recordDao() }

    private val secureStore: SecureStore by lazy { SecureStore(appContext) }

    val settingsRepository: SettingsRepository by lazy {
        SettingsRepository(appContext, secureStore)
    }

    val folderRepository: FolderRepository by lazy {
        FolderRepository(appContext, folderDao)
    }

    /**
     * 备份引擎全局单例。进度页、前台服务、定时 Worker 共享同一个实例，
     * 保证任意入口看到的都是同一份进度。
     */
    val backupEngine: BackupEngine by lazy {
        BackupEngine(appContext, folderDao, recordDao, settingsRepository)
    }
}
