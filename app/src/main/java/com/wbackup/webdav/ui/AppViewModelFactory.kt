package com.wbackup.webdav.ui

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewmodel.CreationExtras
import com.wbackup.webdav.AppContainer
import com.wbackup.webdav.ui.folder.FolderEditViewModel
import com.wbackup.webdav.ui.history.HistoryDetailViewModel
import com.wbackup.webdav.ui.history.HistoryViewModel
import com.wbackup.webdav.ui.main.MainViewModel
import com.wbackup.webdav.ui.progress.ProgressViewModel
import com.wbackup.webdav.ui.server.ServerConfigViewModel
import com.wbackup.webdav.ui.settings.AutoBackupViewModel

/**
 * 手写 ViewModel 工厂。因为依赖来自 [AppContainer]（Service Locator），
 * 这里根据 ViewModel 类型把对应的依赖组装进去。
 *
 * 使用两参 [create] 以从 [CreationExtras] 中取出 [SavedStateHandle]，
 * 供需要导航参数的 [FolderEditViewModel] / [HistoryDetailViewModel] 使用。
 */
class AppViewModelFactory(private val container: AppContainer) : ViewModelProvider.Factory {

    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>, extras: CreationExtras): T {
        val savedStateHandle: SavedStateHandle = extras.createSavedStateHandle()
        return when (modelClass) {
            MainViewModel::class.java -> MainViewModel(container)
            ServerConfigViewModel::class.java -> ServerConfigViewModel(container)
            FolderEditViewModel::class.java -> FolderEditViewModel(container, savedStateHandle)
            ProgressViewModel::class.java -> ProgressViewModel(container)
            HistoryViewModel::class.java -> HistoryViewModel(container)
            HistoryDetailViewModel::class.java -> HistoryDetailViewModel(container, savedStateHandle)
            AutoBackupViewModel::class.java -> AutoBackupViewModel(container)
            else -> throw IllegalArgumentException("未知的 ViewModel 类型：$modelClass")
        } as T
    }
}
