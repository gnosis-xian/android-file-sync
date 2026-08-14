package com.wbackup.webdav.ui.folder

import android.net.Uri
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.wbackup.webdav.AppContainer
import com.wbackup.webdav.backup.LocalScanner
import com.wbackup.webdav.data.local.entity.BackupFolderEntity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * 文件夹添加 / 编辑 ViewModel。
 *
 * - 添加模式 folderId = -1：先选 SAF 目录（申请持久化授权），再填远端路径；
 * - 编辑模式：预填已有配置，可改目录 / 远端路径 / 名称 / 自动备份开关 / 删除。
 */
class FolderEditViewModel(
    container: AppContainer,
    savedStateHandle: SavedStateHandle
) : ViewModel() {

    private val folderRepo = container.folderRepository
    private val folderDao = container.folderDao
    private val appContext = container.appContext

    val folderId: Long = savedStateHandle.get<Long>("folderId") ?: -1L
    val isEdit: Boolean get() = folderId >= 0

    private val _displayName = MutableStateFlow("")
    private val _remotePath = MutableStateFlow("")
    private val _localUri = MutableStateFlow<String?>(null)
    private val _localPathLabel = MutableStateFlow("")
    private val _autoBackup = MutableStateFlow(true)
    private val _isDuplicate = MutableStateFlow(false)

    val displayName: StateFlow<String> = _displayName.asStateFlow()
    val remotePath: StateFlow<String> = _remotePath.asStateFlow()
    val localUri: StateFlow<String?> = _localUri.asStateFlow()
    val localPathLabel: StateFlow<String> = _localPathLabel.asStateFlow()
    val autoBackup: StateFlow<Boolean> = _autoBackup.asStateFlow()
    val isDuplicate: StateFlow<Boolean> = _isDuplicate.asStateFlow()

    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error.asStateFlow()

    /** 保存 / 删除完成后置 true，屏幕据此返回上一页 */
    private val _finished = MutableStateFlow(false)
    val finished: StateFlow<Boolean> = _finished.asStateFlow()

    init {
        if (isEdit) {
            viewModelScope.launch {
                folderDao.getById(folderId)?.let { folder ->
                    _displayName.value = folder.displayName
                    _remotePath.value = folder.remotePath
                    _localUri.value = folder.localUri
                    _localPathLabel.value = folder.localPathLabel
                    _autoBackup.value = folder.autoBackupEnabled
                }
            }
        }
    }

    fun onDisplayNameChange(v: String) { _displayName.value = v }
    fun onRemotePathChange(v: String) { _remotePath.value = v }
    fun onAutoBackupChange(v: Boolean) { _autoBackup.value = v }

    /** SAF 选择回调：申请持久化读授权，并反推展示名与本地路径描述 */
    fun onFolderPicked(uri: Uri) {
        val ok = folderRepo.takePersistablePermission(uri)
        if (!ok) {
            _error.value = "无法获取该文件夹的访问授权，请重试"
            return
        }
        _localUri.value = uri.toString()
        _localPathLabel.value = LocalScanner.describePath(uri)
        if (_displayName.value.isBlank()) {
            _displayName.value = LocalScanner.resolveTreeName(appContext, uri) ?: "未命名文件夹"
        }
        viewModelScope.launch {
            _isDuplicate.value = folderRepo.isDuplicated(uri.toString())
        }
    }

    fun save() = viewModelScope.launch {
        val uriStr = _localUri.value
        if (uriStr == null) {
            _error.value = "请先选择要备份的本地文件夹"
            return@launch
        }
        val remote = _remotePath.value.trim()
        if (remote.isBlank()) {
            _error.value = "请填写远端备份目录，例如 /backup/photos/"
            return@launch
        }
        val uri = Uri.parse(uriStr)
        if (isEdit) {
            folderRepo.updateFolder(folderId, uri, _displayName.value, remote, _autoBackup.value)
        } else {
            folderRepo.addFolder(uri, _displayName.value, remote, _autoBackup.value)
        }
        _error.value = null
        _finished.value = true
    }

    fun delete() = viewModelScope.launch {
        if (isEdit) {
            folderDao.getById(folderId)?.let { folder: BackupFolderEntity ->
                folderRepo.deleteFolder(folder)
            }
        }
        _finished.value = true
    }

    fun consumeError() { _error.value = null }
}
