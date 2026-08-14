package com.wbackup.webdav.data.repository

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import com.wbackup.webdav.backup.LocalScanner
import com.wbackup.webdav.data.local.dao.BackupFolderDao
import com.wbackup.webdav.data.local.entity.BackupFolderEntity
import com.wbackup.webdav.webdav.RemotePath
import kotlinx.coroutines.flow.Flow

/**
 * 文件夹配置仓库。除了 CRUD，还负责 SAF 持久化授权的申请与释放——
 * 这一步很容易被忽略，漏掉的话重启 App 后就会失去目录访问权。
 */
class FolderRepository(
    private val context: Context,
    private val folderDao: BackupFolderDao
) {

    fun observeFolders(): Flow<List<BackupFolderEntity>> = folderDao.observeAll()

    suspend fun getById(id: Long): BackupFolderEntity? = folderDao.getById(id)

    suspend fun getSelected(): List<BackupFolderEntity> = folderDao.getSelected()

    /** 该 SAF 目录是否已经被添加过 */
    suspend fun isDuplicated(localUri: String): Boolean =
        folderDao.countByLocalUri(localUri) > 0

    /**
     * 接管 SAF 选择结果：申请长期读权限。
     * @return 成功返回 true；失败说明系统拒绝了持久化授权
     */
    fun takePersistablePermission(uri: Uri): Boolean = runCatching {
        context.contentResolver.takePersistableUriPermission(
            uri,
            Intent.FLAG_GRANT_READ_URI_PERMISSION
        )
        true
    }.getOrElse {
        Log.e(TAG, "获取持久化 URI 权限失败：$uri", it)
        false
    }

    private fun releasePersistablePermission(uri: Uri) {
        runCatching {
            context.contentResolver.releasePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
        }.onFailure { Log.w(TAG, "释放 URI 权限失败：$uri", it) }
    }

    /** 校验某个已保存的目录当前是否仍然可读 */
    fun isUriStillAccessible(uriString: String): Boolean = runCatching {
        val uri = Uri.parse(uriString)
        context.contentResolver.persistedUriPermissions.any {
            it.uri == uri && it.isReadPermission
        }
    }.getOrDefault(false)

    suspend fun addFolder(
        localUri: Uri,
        displayName: String,
        remotePath: String,
        autoBackupEnabled: Boolean
    ): Long {
        val entity = BackupFolderEntity(
            displayName = displayName.ifBlank {
                LocalScanner.resolveTreeName(context, localUri) ?: "未命名文件夹"
            },
            localUri = localUri.toString(),
            localPathLabel = LocalScanner.describePath(localUri),
            remotePath = RemotePath.normalizeDir(remotePath),
            autoBackupEnabled = autoBackupEnabled,
            selected = true,
            sortOrder = folderDao.nextSortOrder()
        )
        return folderDao.insert(entity)
    }

    suspend fun updateFolder(
        id: Long,
        localUri: Uri,
        displayName: String,
        remotePath: String,
        autoBackupEnabled: Boolean
    ) {
        val existing = folderDao.getById(id) ?: return
        // 换了本地目录就释放旧目录的授权，避免权限表越积越多
        if (existing.localUri != localUri.toString()) {
            releasePersistablePermission(Uri.parse(existing.localUri))
        }
        folderDao.update(
            existing.copy(
                displayName = displayName.ifBlank { existing.displayName },
                localUri = localUri.toString(),
                localPathLabel = LocalScanner.describePath(localUri),
                remotePath = RemotePath.normalizeDir(remotePath),
                autoBackupEnabled = autoBackupEnabled
            )
        )
    }

    suspend fun deleteFolder(folder: BackupFolderEntity) {
        releasePersistablePermission(Uri.parse(folder.localUri))
        folderDao.delete(folder)
    }

    suspend fun setSelected(id: Long, selected: Boolean) = folderDao.setSelected(id, selected)

    suspend fun setAllSelected(selected: Boolean) = folderDao.setAllSelected(selected)

    suspend fun setAutoBackupEnabled(id: Long, enabled: Boolean) =
        folderDao.setAutoBackupEnabled(id, enabled)

    /** 上移 / 下移，对应需求「二、3 支持排序」 */
    suspend fun move(id: Long, up: Boolean) {
        val all = folderDao.getAll().toMutableList()
        val index = all.indexOfFirst { it.id == id }
        if (index < 0) return
        val target = if (up) index - 1 else index + 1
        if (target !in all.indices) return
        val tmp = all[index]
        all[index] = all[target]
        all[target] = tmp
        folderDao.reorder(all.map { it.id })
    }

    private companion object {
        const val TAG = "FolderRepository"
    }
}
