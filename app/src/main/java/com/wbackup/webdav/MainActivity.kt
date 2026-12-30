package com.wbackup.webdav

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.navigation.NavType
import androidx.navigation.compose.composable
import androidx.navigation.compose.NavHost
import androidx.navigation.NavHostController
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.wbackup.webdav.ui.AppViewModelFactory
import com.wbackup.webdav.ui.LocalViewModelFactory
import com.wbackup.webdav.ui.folder.FolderEditScreen
import com.wbackup.webdav.ui.history.HistoryDetailScreen
import com.wbackup.webdav.ui.history.HistoryScreen
import com.wbackup.webdav.ui.main.MainScreen
import com.wbackup.webdav.ui.navigation.Routes
import com.wbackup.webdav.ui.progress.ProgressScreen
import com.wbackup.webdav.ui.server.ServerConfigScreen
import com.wbackup.webdav.ui.settings.AutoBackupScreen
import com.wbackup.webdav.ui.theme.WebDAVBackupTheme

/**
 * 唯一入口 Activity。构建依赖容器与 ViewModel 工厂，并通过 Navigation Compose
 * 串联所有页面。
 */
class MainActivity : ComponentActivity() {

    /** Activity 已存在时点击进度通知走 onNewIntent，需要借助它直接切到进度页 */
    private var navController: NavHostController? = null

    companion object {
        const val EXTRA_OPEN_PROGRESS = "open_progress"
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.getBooleanExtra(EXTRA_OPEN_PROGRESS, false) &&
            (application as BackupApp).container.backupEngine.isRunning
        ) {
            navController?.navigate(Routes.PROGRESS) { launchSingleTop = true }
        }
    }

    @OptIn(ExperimentalComposeUiApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val container = (application as BackupApp).container
        val factory = AppViewModelFactory(container)

        // 从通知点进来且正在备份时，直接打开进度页
        val startAtProgress = intent.getBooleanExtra(EXTRA_OPEN_PROGRESS, false) &&
            container.backupEngine.isRunning

        setContent {
            WebDAVBackupTheme {
                CompositionLocalProvider(LocalViewModelFactory provides factory) {
                    val controller = rememberNavController()
                    navController = controller
                    NavHost(
                        navController = controller,
                        startDestination = if (startAtProgress) Routes.PROGRESS else Routes.MAIN,
                        // 让 Modifier.testTag 以 resource-id 形式暴露给 UI Automator，
                        // 便于自动化测试稳定定位控件；不影响正式功能与无障碍语义。
                        modifier = Modifier
                            .fillMaxSize()
                            .semantics { testTagsAsResourceId = true }
                    ) {
                        composable(Routes.MAIN) {
                            MainScreen(onNavigate = { route -> controller.navigate(route) })
                        }
                        composable(Routes.SERVER_CONFIG) {
                            ServerConfigScreen(onBack = { controller.popBackStack() })
                        }
                        composable(
                            route = Routes.FOLDER_EDIT,
                            arguments = listOf(
                                navArgument("folderId") {
                                    type = NavType.LongType
                                    defaultValue = -1L
                                }
                            )
                        ) {
                            val folderId = it.arguments?.getLong("folderId") ?: -1L
                            FolderEditScreen(
                                folderId = folderId,
                                onBack = { controller.popBackStack() }
                            )
                        }
                        composable(Routes.PROGRESS) {
                            ProgressScreen(
                                onBack = { if (!controller.popBackStack()) finish() },
                                onNavigate = { route -> controller.navigate(route) }
                            )
                        }
                        composable(Routes.HISTORY) {
                            HistoryScreen(
                                onBack = { controller.popBackStack() },
                                onNavigate = { route -> controller.navigate(route) }
                            )
                        }
                        composable(
                            route = Routes.HISTORY_DETAIL,
                            arguments = listOf(
                                navArgument("recordId") {
                                    type = NavType.LongType
                                    defaultValue = 0L
                                }
                            )
                        ) {
                            val recordId = it.arguments?.getLong("recordId") ?: 0L
                            HistoryDetailScreen(
                                recordId = recordId,
                                onBack = { controller.popBackStack() }
                            )
                        }
                        composable(Routes.AUTO_BACKUP) {
                            AutoBackupScreen(onBack = { controller.popBackStack() })
                        }
                    }
                }
            }
        }
    }
}
