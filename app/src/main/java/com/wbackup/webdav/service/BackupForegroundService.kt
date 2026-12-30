package com.wbackup.webdav.service

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import androidx.core.app.ServiceCompat
import com.wbackup.webdav.BackupApp
import com.wbackup.webdav.backup.BackupSessionState
import com.wbackup.webdav.domain.model.BackupTrigger
import com.wbackup.webdav.domain.model.SessionPhase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * 手动备份的执行载体。
 *
 * 为什么用前台服务而不是直接在 ViewModel 里跑：
 * - 用户可能在备份中途退出进度页甚至切到后台，viewModelScope 会被回收；
 * - Android 8+ 对后台进程有严格限制，长时间网络传输必须有前台服务兜底；
 * - 前台通知同时充当进度展示，符合需求「备份过程中保持唤醒」。
 */
class BackupForegroundService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var backupJob: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null

    private val container get() = (application as BackupApp).container

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        // 服务一创建就把通知立起来，避免 ANR 式的 startForeground 超时崩溃
        startForegroundCompat(Notifications.buildProgressNotification(this, BackupSessionState()))
        observeStateForNotification()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_CANCEL -> {
                if (container.backupEngine.isRunning) {
                    container.backupEngine.requestCancel()
                } else {
                    // 没有在跑的任务（例如通知残留、或任务刚结束）：直接收摊。
                    // 否则这次 startService 会把服务拉起来并立起前台通知，却没有任何任务
                    // 走到 invokeOnCompletion 去收尾，通知会永远挂在通知栏上。
                    stopForegroundCompat()
                    stopSelf()
                }
                return START_NOT_STICKY
            }

            ACTION_START -> {
                val ids = intent.getLongArrayExtra(EXTRA_FOLDER_IDS)?.toList().orEmpty()
                startBackup(ids)
            }

            else -> stopSelf()
        }
        // 不使用 START_STICKY：进程被杀后自动重启会带来「莫名其妙又开始备份」的困惑
        return START_NOT_STICKY
    }

    private fun startBackup(folderIds: List<Long>) {
        // 以引擎「是否在运行」为唯一权威守卫：正在跑就忽略重复启动，避免叠加；
        // 已结束（含失败）则允许重新进入，确保「立即备份」必定重新执行。
        if (container.backupEngine.isRunning) {
            Log.w(TAG, "备份任务已在运行，忽略重复启动")
            // 若本服务并未承担该任务（例如自动备份 Worker 正在执行），onCreate 已立起前台通知，
            // 这里没有 backupJob 会走到 invokeOnCompletion 收尾，必须主动撤掉通知并停止服务，
            // 否则通知栏会永久残留一条「正在备份」。
            if (backupJob?.isActive != true) {
                stopForegroundCompat()
                stopSelf()
            }
            return
        }
        if (folderIds.isEmpty()) {
            stopSelf()
            return
        }
        // 清理上一次（可能失败/完成的）会话状态，让本次「立即备份」一进去就看到全新进度，
        // 而不是停留在旧的「备份失败」画面上（修复：失败后再次点击不触发/不刷新）。
        container.backupEngine.clearFinishedSession()

        acquireWakeLock()

        backupJob = scope.launch {
            val summary = container.backupEngine.run(folderIds, BackupTrigger.MANUAL)
            summary?.let { Notifications.showResultNotification(applicationContext, it) }
        }
        backupJob?.invokeOnCompletion {
            // 无论正常结束还是被取消，都要收起前台通知并停止服务
            releaseWakeLock()
            stopForegroundCompat()
            stopSelf()
        }
    }

    /** 把引擎状态同步到通知栏，1 秒采样一次即可，过快刷新反而掉帧 */
    private fun observeStateForNotification() {
        scope.launch {
            while (isActive) {
                delay(NOTIFICATION_REFRESH_MS)
                val state = container.backupEngine.state.value
                if (state.phase == SessionPhase.IDLE || state.phase == SessionPhase.FINISHED) continue
                runCatching {
                    startForegroundCompat(
                        Notifications.buildProgressNotification(this@BackupForegroundService, state)
                    )
                }
            }
        }
    }

    private fun startForegroundCompat(notification: android.app.Notification) {
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        } else {
            0
        }
        ServiceCompat.startForeground(this, Notifications.NOTIFICATION_ID_PROGRESS, notification, type)
    }

    private fun stopForegroundCompat() {
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
    }

    @Suppress("WakelockTimeout")
    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, WAKE_LOCK_TAG).apply {
            setReferenceCounted(false)
            // 设置上限，防止异常路径下永久持有唤醒锁把电池耗干
            acquire(WAKE_LOCK_TIMEOUT_MS)
        }
    }

    private fun releaseWakeLock() {
        runCatching { if (wakeLock?.isHeld == true) wakeLock?.release() }
        wakeLock = null
    }

    override fun onDestroy() {
        releaseWakeLock()
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val TAG = "BackupService"
        private const val WAKE_LOCK_TAG = "WebDAVBackup::UploadWakeLock"
        private const val WAKE_LOCK_TIMEOUT_MS = 3 * 60 * 60 * 1000L // 3 小时
        private const val NOTIFICATION_REFRESH_MS = 1000L

        const val ACTION_START = "com.wbackup.webdav.action.START_BACKUP"
        const val ACTION_CANCEL = "com.wbackup.webdav.action.CANCEL_BACKUP"
        const val EXTRA_FOLDER_IDS = "extra_folder_ids"

        /** 启动一次手动备份 */
        fun start(context: Context, folderIds: List<Long>) {
            val intent = Intent(context, BackupForegroundService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_FOLDER_IDS, folderIds.toLongArray())
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun cancel(context: Context) {
            val intent = Intent(context, BackupForegroundService::class.java).apply {
                action = ACTION_CANCEL
            }
            runCatching { context.startService(intent) }
        }
    }
}
