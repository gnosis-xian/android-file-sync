package com.wbackup.webdav.ui.main

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.wbackup.webdav.AppContainer
import com.wbackup.webdav.backup.BackupSessionState
import com.wbackup.webdav.data.local.entity.BackupFolderEntity
import com.wbackup.webdav.data.prefs.ServerConfig
import com.wbackup.webdav.service.BackupForegroundService
import com.wbackup.webdav.util.CrashLog
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * 主界面 ViewModel：文件夹列表、勾选状态、排序、删除、自动备份开关、
 * 以及触发手动备份（启动前台服务）。
 */
class MainViewModel(container: AppContainer) : ViewModel() {

    private val folderRepo = container.folderRepository
    private val engine = container.backupEngine
    private val appContext = container.appContext

    val folders: Flow<List<BackupFolderEntity>> = folderRepo.observeFolders()
    val engineState: StateFlow<BackupSessionState> = engine.state
    val serverConfig: Flow<ServerConfig> = container.settingsRepository.serverConfig

    /** 最新一份崩溃日志；为 null 表示没有崩溃记录（主界面据此决定是否显示入口） */
    private val _crashLog = MutableStateFlow<String?>(null)
    val crashLog: StateFlow<String?> = _crashLog.asStateFlow()

    init {
        refreshCrashLog()
    }

    fun refreshCrashLog() {
        _crashLog.value = CrashLog.latest(appContext)
    }

    fun clearCrashLog() {
        CrashLog.clear(appContext)
        _crashLog.value = null
    }

    fun toggleSelected(id: Long, selected: Boolean) = viewModelScope.launch {
        folderRepo.setSelected(id, selected)
    }

    fun setAllSelected(selected: Boolean) = viewModelScope.launch {
        folderRepo.setAllSelected(selected)
    }

    fun move(id: Long, up: Boolean) = viewModelScope.launch {
        folderRepo.move(id, up)
    }

    fun deleteFolder(folder: BackupFolderEntity) = viewModelScope.launch {
        folderRepo.deleteFolder(folder)
    }

    fun toggleAuto(id: Long, enabled: Boolean) = viewModelScope.launch {
        folderRepo.setAutoBackupEnabled(id, enabled)
    }

    /** 启动手动备份：交给前台服务执行，保证息屏 / 切后台不被杀 */
    fun startBackup(folderIds: List<Long>) {
        BackupForegroundService.start(appContext, folderIds)
    }

    fun clearFinishedSession() = engine.clearFinishedSession()

    val isEngineRunning: Boolean get() = engine.isRunning
}
