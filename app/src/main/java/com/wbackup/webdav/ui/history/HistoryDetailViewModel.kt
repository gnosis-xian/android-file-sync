package com.wbackup.webdav.ui.history

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.wbackup.webdav.AppContainer
import com.wbackup.webdav.data.local.entity.BackupFailedFileEntity
import com.wbackup.webdav.data.local.entity.BackupFolderResultEntity
import com.wbackup.webdav.data.local.entity.BackupRecordEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch

/**
 * 单次备份详情 ViewModel：记录概览 + 各文件夹结果 + 失败文件列表。
 */
class HistoryDetailViewModel(
    container: AppContainer,
    savedStateHandle: SavedStateHandle
) : ViewModel() {

    private val recordDao = container.recordDao

    val recordId: Long = savedStateHandle.get<Long>("recordId") ?: 0L

    val record: Flow<BackupRecordEntity?> = recordDao.observeRecord(recordId)
    val folderResults: Flow<List<BackupFolderResultEntity>> =
        recordDao.observeFolderResults(recordId)
    val failedFiles: Flow<List<BackupFailedFileEntity>> =
        recordDao.observeFailedFiles(recordId)

    fun delete() = viewModelScope.launch {
        recordDao.deleteRecord(recordId)
    }
}
