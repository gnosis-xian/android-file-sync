package com.wbackup.webdav.work

import android.content.Context
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import com.wbackup.webdav.data.prefs.AutoBackupSettings
import java.util.concurrent.TimeUnit

/**
 * 自动备份的调度封装，对应需求「六、1~4、6」。
 */
object BackupScheduler {

    private const val WORK_NAME = "webdav_auto_backup"

    /**
     * 按当前设置重新排期。关闭时直接取消。
     *
     * 使用 [ExistingPeriodicWorkPolicy.UPDATE]：修改间隔或约束时原地更新，
     * 不会因为重建任务而重置已经等待的周期。
     */
    fun apply(context: Context, settings: AutoBackupSettings) {
        val workManager = WorkManager.getInstance(context.applicationContext)
        if (!settings.enabled) {
            workManager.cancelUniqueWork(WORK_NAME)
            return
        }

        val constraints = Constraints.Builder()
            // 仅 Wi-Fi = 不计流量网络；否则只要有网即可
            .setRequiredNetworkType(
                if (settings.wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED
            )
            .setRequiresCharging(settings.chargingOnly)
            // 低电量时不执行，避免耗尽电池
            .setRequiresBatteryNotLow(true)
            .build()

        val request = PeriodicWorkRequestBuilder<AutoBackupWorker>(
            settings.interval.hours, TimeUnit.HOURS
        )
            .setConstraints(constraints)
            .setBackoffCriteria(
                androidx.work.BackoffPolicy.EXPONENTIAL,
                30, TimeUnit.MINUTES
            )
            // 首次不要立刻触发，给用户留出配置完成的时间
            .setInitialDelay(settings.interval.hours, TimeUnit.HOURS)
            .addTag(WORK_NAME)
            .build()

        workManager.enqueueUniquePeriodicWork(
            WORK_NAME,
            ExistingPeriodicWorkPolicy.UPDATE,
            request
        )
    }

    fun cancel(context: Context) {
        WorkManager.getInstance(context.applicationContext).cancelUniqueWork(WORK_NAME)
    }
}
