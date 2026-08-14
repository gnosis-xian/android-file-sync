package com.wbackup.webdav

import android.app.Application
import android.util.Log
import androidx.work.Configuration
import com.wbackup.webdav.service.Notifications
import com.wbackup.webdav.work.BackupScheduler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * 应用入口。负责构建依赖容器、创建通知渠道，并在启动时校准一次自动备份排期
 * （用户可能在 App 未运行期间被系统清掉了 Work，重新对齐更稳妥）。
 */
class BackupApp : Application(), Configuration.Provider {

    lateinit var container: AppContainer
        private set

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        Notifications.createChannels(this)

        appScope.launch {
            runCatching {
                val settings = container.settingsRepository.currentAutoBackupSettings()
                BackupScheduler.apply(this@BackupApp, settings)
            }.onFailure { Log.e(TAG, "初始化自动备份排期失败", it) }
        }
    }

    /**
     * 按需初始化 WorkManager（Manifest 中已移除默认初始化器）。
     * 这样可以避免 App 冷启动时无谓地拉起 WorkManager 的数据库。
     */
    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder()
            .setMinimumLoggingLevel(if (isDebuggable()) Log.DEBUG else Log.INFO)
            .build()

    /** 不依赖 BuildConfig（已在 Gradle 中关闭生成），直接读 ApplicationInfo 标志位 */
    private fun isDebuggable(): Boolean =
        (applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0

    private companion object {
        const val TAG = "BackupApp"
    }
}
