package com.wbackup.webdav

import android.app.Application
import android.util.Log
import androidx.work.Configuration
import com.tencent.bugly.crashreport.CrashReport
import com.wbackup.webdav.service.Notifications
import com.wbackup.webdav.util.CrashLog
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
        // 初始化顺序有讲究：先 Bugly（它会装上自己的未捕获异常处理器），再装本地崩溃日志，
        // 这样 CrashLog 会把 Bugly 的处理器链在后面——云端上报一份、手机本地再留一份，
        // 两边都能拿到堆栈（线上排查 + 现场复制，互补）。
        initBugly()
        CrashLog.install(this)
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
     * 初始化 Bugly 崩溃上报（Java + native + ANR）。
     *
     * - AppID 是端上公开信息（会打进 APK），直接内置；
     *   若 Bugly 后台登记的 AppID 与此不同，改这里的 [BUGLY_APP_ID] 即可。
     * - 渠道区分 debug / release，便于在后台按构建类型筛选。
     * - 打开 ANR 监控：本项目的「文件多、卡顿」场景下 ANR 与闪退同样重要，
     *   且 ANR 常常正是「看起来像闪退」的真凶。
     * - 整体包在 runCatching 里：上报 SDK 初始化失败绝不应影响 App 启动。
     */
    private fun initBugly() {
        runCatching {
            val debug = isDebuggable()
            val strategy = CrashReport.UserStrategy(this).apply {
                appChannel = if (debug) "debug" else "release"
                // 版本号由 Bugly 自行从 PackageManager 读取，无需手工设置
                // 崩溃后立即上报，不必等下一次启动
                isUploadProcess = true
                isEnableANRCrashMonitor = true
                isEnableCatchAnrTrace = true
                isEnableNativeCrashMonitor = true
            }
            // Bugly 4.x 的入口方法名是 initCrashReport（3.x 时代叫 initSDK）
            CrashReport.initCrashReport(this, BUGLY_APP_ID, debug, strategy)
        }.onFailure { Log.e(TAG, "Bugly 初始化失败（不影响其它功能）", it) }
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

        /** Bugly 后台登记的 AppID（端上公开信息，不是密钥）。若后台不一致，改这一处即可。 */
        const val BUGLY_APP_ID = "defc6d5a2a"
    }
}
