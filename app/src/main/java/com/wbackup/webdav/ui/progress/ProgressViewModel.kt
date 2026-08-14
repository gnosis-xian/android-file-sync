package com.wbackup.webdav.ui.progress

import androidx.lifecycle.ViewModel
import com.wbackup.webdav.AppContainer
import com.wbackup.webdav.backup.BackupSessionState
import kotlinx.coroutines.flow.StateFlow

/**
 * 进度页 ViewModel：仅作为引擎全局状态的观察者，并转发取消 / 复位操作。
 */
class ProgressViewModel(container: AppContainer) : ViewModel() {

    private val engine = container.backupEngine

    val state: StateFlow<BackupSessionState> = engine.state

    fun requestCancel() = engine.requestCancel()

    /** 用户离开（且已结束）后把状态复位到空闲，避免下次进入时残留旧报告 */
    fun clearFinishedSession() = engine.clearFinishedSession()
}
