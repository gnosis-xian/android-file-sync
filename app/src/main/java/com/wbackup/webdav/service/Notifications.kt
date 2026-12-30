package com.wbackup.webdav.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.wbackup.webdav.MainActivity
import com.wbackup.webdav.R
import com.wbackup.webdav.backup.BackupSessionState
import com.wbackup.webdav.backup.BackupSummary
import com.wbackup.webdav.domain.model.BackupResultStatus
import com.wbackup.webdav.domain.model.SessionPhase
import com.wbackup.webdav.util.Formatter

/**
 * 通知统一出口：进度通知（前台服务用）与结果摘要通知（需求「六、7」）。
 */
object Notifications {

    const val CHANNEL_PROGRESS = "backup_progress"
    const val CHANNEL_RESULT = "backup_result"

    const val NOTIFICATION_ID_PROGRESS = 1001
    const val NOTIFICATION_ID_RESULT = 1002

    /** Application 启动时调用一次 */
    fun createChannels(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return

        val progress = NotificationChannel(
            CHANNEL_PROGRESS,
            context.getString(R.string.channel_progress_name),
            NotificationManager.IMPORTANCE_LOW // 静默，不打扰
        ).apply {
            description = context.getString(R.string.channel_progress_desc)
            setShowBadge(false)
            enableVibration(false)
        }

        val result = NotificationChannel(
            CHANNEL_RESULT,
            context.getString(R.string.channel_result_name),
            NotificationManager.IMPORTANCE_DEFAULT
        ).apply {
            description = context.getString(R.string.channel_result_desc)
        }

        manager.createNotificationChannel(progress)
        manager.createNotificationChannel(result)
    }

    private fun contentIntent(context: Context): PendingIntent {
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(MainActivity.EXTRA_OPEN_PROGRESS, true)
        }
        return PendingIntent.getActivity(
            context, 0, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    /**
     * 进度通知上的「取消备份」按钮。
     * 没有它的话 [BackupForegroundService.ACTION_CANCEL] 分支永远不会被触发，
     * 用户在通知栏无法取消备份（只能回到 App 里操作）。
     */
    private fun cancelIntent(context: Context): PendingIntent {
        val intent = Intent(context, BackupForegroundService::class.java).apply {
            action = BackupForegroundService.ACTION_CANCEL
        }
        return PendingIntent.getService(
            context, 1, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    /** 构建 / 更新进度通知 */
    fun buildProgressNotification(context: Context, state: BackupSessionState): Notification {
        val title = when {
            state.cancelling -> "正在取消备份…"
            state.phase == SessionPhase.PREPARING -> "正在扫描本地文件…"
            else -> "正在备份 ${state.processedFiles}/${state.totalFiles}"
        }
        val text = buildString {
            state.currentFolderName?.let { append(it) }
            state.currentFileName?.let {
                if (isNotEmpty()) append(" · ")
                append(it.substringAfterLast('/'))
            }
            if (isEmpty()) append("准备中…")
        }

        val indeterminate = state.totalFiles <= 0 || state.phase == SessionPhase.PREPARING

        return NotificationCompat.Builder(context, CHANNEL_PROGRESS)
            .setSmallIcon(android.R.drawable.stat_sys_upload)
            .setContentTitle(title)
            .setContentText(text)
            .setSubText(
                if (indeterminate) null
                else "${Formatter.percent(state.overallFraction)} · 剩余 ${Formatter.eta(state.etaMillis)}"
            )
            .setProgress(100, (state.overallFraction * 100).toInt(), indeterminate)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setContentIntent(contentIntent(context))
            .addAction(
                NotificationCompat.Action.Builder(
                    0,
                    "取消备份",
                    cancelIntent(context)
                ).build()
            )
            .build()
    }

    /** 备份结束后的结果摘要通知 */
    fun showResultNotification(context: Context, summary: BackupSummary) {
        val (title, icon) = when (summary.status) {
            BackupResultStatus.SUCCESS -> "备份完成" to android.R.drawable.stat_sys_upload_done
            BackupResultStatus.PARTIAL -> "备份部分成功" to android.R.drawable.stat_notify_error
            BackupResultStatus.CANCELLED -> "备份已取消" to android.R.drawable.stat_notify_error
            else -> "备份失败" to android.R.drawable.stat_notify_error
        }

        val text = if (summary.status == BackupResultStatus.FAILED && summary.errorMessage != null) {
            summary.errorMessage
        } else {
            "文件夹 ${summary.folderCount} 个 · 上传 ${summary.successCount} · " +
                "跳过 ${summary.skippedCount} · 失败 ${summary.failedCount}"
        }

        val detail = buildString {
            append(text)
            append('\n')
            append("传输 ${Formatter.bytes(summary.uploadedBytes)}，耗时 ${Formatter.duration(summary.durationMs)}")
        }

        val notification = NotificationCompat.Builder(context, CHANNEL_RESULT)
            .setSmallIcon(icon)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(detail))
            .setAutoCancel(true)
            .setContentIntent(contentIntent(context))
            .build()

        // 未授予通知权限时 notify 会抛 SecurityException，这里静默吞掉
        runCatching {
            NotificationManagerCompat.from(context)
                .notify(NOTIFICATION_ID_RESULT, notification)
        }
    }

    fun cancelProgress(context: Context) {
        runCatching {
            NotificationManagerCompat.from(context).cancel(NOTIFICATION_ID_PROGRESS)
        }
    }
}
