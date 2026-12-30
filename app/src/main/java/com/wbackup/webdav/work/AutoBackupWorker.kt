package com.wbackup.webdav.work

import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import com.wbackup.webdav.BackupApp
import com.wbackup.webdav.backup.BackupSessionState
import com.wbackup.webdav.domain.model.BackupTrigger
import com.wbackup.webdav.domain.model.SessionPhase
import com.wbackup.webdav.service.Notifications
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * 定时自动备份任务，对应需求「六、自动定时备份」。
 *
 * - 由 WorkManager 调度，App 进程被杀后仍会按约束执行
 * - 只处理「单独开启了自动备份」的文件夹（需求 六、5）
 * - 声明为长任务（setForeground），避免 10 分钟执行上限把大备份掐断
 * - 结束后发送结果摘要通知（需求 六、7）
 */
class AutoBackupWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    private val container get() = (applicationContext as BackupApp).container

    override suspend fun doWork(): Result {
        val settings = container.settingsRepository.currentAutoBackupSettings()
        if (!settings.enabled) {
            Log.i(TAG, "自动备份已关闭，跳过本次调度")
            return Result.success()
        }

        val serverConfig = container.settingsRepository.currentServerConfig()
        if (!serverConfig.isConfigured) {
            Log.w(TAG, "未配置服务器，跳过自动备份")
            return Result.success()
        }

        val folders = container.folderDao.getAutoBackupEnabled()
        if (folders.isEmpty()) {
            Log.i(TAG, "没有开启自动备份的文件夹")
            return Result.success()
        }

        if (container.backupEngine.isRunning) {
            Log.i(TAG, "已有备份在执行，本次自动备份顺延到下个周期")
            return Result.retry()
        }

        return try {
            // 提升为长时间前台任务，避免被 WorkManager 的执行时长限制打断
            runCatching { setForeground(buildForegroundInfo()) }
                .onFailure { Log.w(TAG, "无法进入前台执行模式，继续以普通后台任务运行", it) }

            // 自动备份也要刷新进度通知：手动备份有前台服务负责同步，自动备份没有，
            // 不刷的话通知栏会从头到尾停在 0%/「正在扫描本地文件…」。
            // 注意 CoroutineWorker 只是持有 coroutineContext、并非 CoroutineScope，
            // 所以这里自建一个子作用域，doWork 收尾时一并取消，避免协程泄漏。
            val notifierScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            notifierScope.launch {
                while (isActive) {
                    delay(NOTIFICATION_REFRESH_MS)
                    val state = container.backupEngine.state.value
                    if (state.phase == SessionPhase.IDLE || state.phase == SessionPhase.FINISHED) continue
                    runCatching { setForeground(buildForegroundInfo()) }
                }
            }

            try {
                val summary = container.backupEngine.run(folders.map { it.id }, BackupTrigger.AUTO)
                if (summary != null) {
                    Notifications.showResultNotification(applicationContext, summary)
                }
                Result.success()
            } finally {
                notifierScope.cancel()
            }
        } catch (e: CancellationException) {
            // 系统因约束不满足（断开 Wi-Fi、拔掉充电线）撤销了任务，下个周期再试
            Log.i(TAG, "自动备份被系统中断，等待下次调度")
            throw e
        } catch (t: Throwable) {
            Log.e(TAG, "自动备份执行异常", t)
            Result.retry()
        }
    }

    override suspend fun getForegroundInfo(): ForegroundInfo = buildForegroundInfo()

    private fun buildForegroundInfo(): ForegroundInfo {
        val notification = Notifications.buildProgressNotification(
            applicationContext,
            container.backupEngine.state.value.takeIf { it.isActive } ?: BackupSessionState()
        )
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(
                Notifications.NOTIFICATION_ID_PROGRESS,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } else {
            ForegroundInfo(Notifications.NOTIFICATION_ID_PROGRESS, notification)
        }
    }

    companion object {
        private const val TAG = "AutoBackupWorker"

        /** 进度通知的刷新节拍（毫秒），与手动备份的前台服务保持一致 */
        private const val NOTIFICATION_REFRESH_MS = 1000L
    }
}
