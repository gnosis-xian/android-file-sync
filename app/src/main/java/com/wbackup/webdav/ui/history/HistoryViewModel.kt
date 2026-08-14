package com.wbackup.webdav.ui.history

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.wbackup.webdav.AppContainer
import com.wbackup.webdav.data.local.entity.BackupRecordEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch

/**
 * 历史记录列表 ViewModel。
 */
class HistoryViewModel(container: AppContainer) : ViewModel() {

    private val recordDao = container.recordDao

    val records: Flow<List<BackupRecordEntity>> = recordDao.observeRecent(100)

    fun deleteRecord(id: Long) = viewModelScope.launch {
        recordDao.deleteRecord(id)
    }

    fun clearAll() = viewModelScope.launch {
        recordDao.clearAll()
    }
}
