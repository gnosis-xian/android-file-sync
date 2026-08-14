package com.wbackup.webdav.backup

import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.provider.DocumentsContract
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.util.ArrayDeque
import kotlin.coroutines.coroutineContext

/** 扫描到的单个本地文件 */
data class LocalFileItem(
    /** 相对于所选根目录的路径，使用 / 分隔，如 `2024/03/a.jpg` */
    val relativePath: String,
    val displayName: String,
    val uri: Uri,
    val size: Long,
    val lastModified: Long,
    val mimeType: String?
) {
    /** 相对路径中的父目录部分，根目录下的文件为空串 */
    val parentRelativeDir: String
        get() = relativePath.substringBeforeLast('/', "")
}

/** 一个文件夹的扫描结果 */
data class ScanResult(
    val files: List<LocalFileItem>,
    val totalBytes: Long,
    /** 扫描过程中无法读取的子目录数量，用于提示用户权限异常 */
    val unreadableDirs: Int = 0
)

/**
 * SAF 目录树扫描器。
 *
 * 实现要点：直接走 [DocumentsContract] 的 children 查询而不是
 * `DocumentFile.listFiles()`。后者每个文件都会触发一次 ContentProvider 查询，
 * 上万文件的目录会慢到不可用；这里一次查询取回整目录的全部列信息，
 * 实测在大目录下有数量级的差距。
 */
object LocalScanner {

    private const val TAG = "LocalScanner"

    private val PROJECTION = arrayOf(
        DocumentsContract.Document.COLUMN_DOCUMENT_ID,
        DocumentsContract.Document.COLUMN_DISPLAY_NAME,
        DocumentsContract.Document.COLUMN_MIME_TYPE,
        DocumentsContract.Document.COLUMN_SIZE,
        DocumentsContract.Document.COLUMN_LAST_MODIFIED
    )

    /**
     * 递归扫描 [treeUri] 下的所有文件，保持目录层级信息。
     *
     * @param onProgress 每发现一个文件回调一次，用于「正在扫描…已发现 N 个文件」的即时反馈
     * @throws SecurityException 当 SAF 授权已失效时抛出，由调用方转成用户可读提示
     */
    suspend fun scan(
        context: Context,
        treeUri: Uri,
        onProgress: ((discovered: Int) -> Unit)? = null
    ): ScanResult = withContext(Dispatchers.IO) {
        val resolver = context.contentResolver
        val files = ArrayList<LocalFileItem>()
        var totalBytes = 0L
        var unreadableDirs = 0

        val rootDocId = DocumentsContract.getTreeDocumentId(treeUri)
        // (documentId, 相对路径前缀)
        val queue = ArrayDeque<Pair<String, String>>()
        queue.add(rootDocId to "")
        // 防御性去重，避免 provider 返回环形结构时死循环
        val visited = HashSet<String>()
        visited.add(rootDocId)

        while (queue.isNotEmpty()) {
            coroutineContext.ensureActive()
            val (docId, prefix) = queue.poll() ?: break
            val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, docId)

            var cursor: Cursor? = null
            try {
                cursor = resolver.query(childrenUri, PROJECTION, null, null, null)
            } catch (t: Throwable) {
                unreadableDirs++
                Log.w(TAG, "目录不可读：$docId", t)
            }

            cursor?.use { c ->
                val idxId = c.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                val idxName = c.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                val idxMime = c.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
                val idxSize = c.getColumnIndex(DocumentsContract.Document.COLUMN_SIZE)
                val idxModified = c.getColumnIndex(DocumentsContract.Document.COLUMN_LAST_MODIFIED)

                while (c.moveToNext()) {
                    coroutineContext.ensureActive()

                    val childId = (if (idxId >= 0) c.getString(idxId) else null) ?: continue
                    val name = (if (idxName >= 0) c.getString(idxName) else null)
                        ?: childId.substringAfterLast('/')
                    val mime = if (idxMime >= 0) c.getString(idxMime) else null

                    if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                        if (visited.add(childId)) {
                            val childPrefix = if (prefix.isEmpty()) name else "$prefix/$name"
                            queue.add(childId to childPrefix)
                        }
                        continue
                    }

                    val size = if (idxSize >= 0 && !c.isNull(idxSize)) c.getLong(idxSize) else 0L
                    val modified =
                        if (idxModified >= 0 && !c.isNull(idxModified)) c.getLong(idxModified) else 0L

                    val relativePath = if (prefix.isEmpty()) name else "$prefix/$name"
                    files += LocalFileItem(
                        relativePath = relativePath,
                        displayName = name,
                        uri = DocumentsContract.buildDocumentUriUsingTree(treeUri, childId),
                        size = size,
                        lastModified = modified,
                        mimeType = mime
                    )
                    totalBytes += size
                    onProgress?.invoke(files.size)
                }
            }
        }

        // 排序让上传顺序稳定可预期：先按目录，再按文件名
        files.sortWith(compareBy({ it.parentRelativeDir }, { it.displayName }))
        ScanResult(files, totalBytes, unreadableDirs)
    }

    /** 读取 SAF 目录树的显示名，用于默认的文件夹名称 */
    fun resolveTreeName(context: Context, treeUri: Uri): String? = runCatching {
        val docUri = DocumentsContract.buildDocumentUriUsingTree(
            treeUri,
            DocumentsContract.getTreeDocumentId(treeUri)
        )
        context.contentResolver.query(
            docUri,
            arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME),
            null, null, null
        )?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
    }.getOrNull()

    /**
     * 把 tree Uri 转换成便于展示的路径文案。
     * 形如 `content://com.android.externalstorage.documents/tree/primary%3ADCIM`
     * 会被还原成 `内部存储/DCIM`。
     */
    fun describePath(treeUri: Uri): String {
        val docId = runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrNull()
            ?: return treeUri.toString()
        val parts = docId.split(':', limit = 2)
        if (parts.size != 2) return docId
        val (volume, path) = parts
        val volumeLabel = if (volume.equals("primary", true)) "内部存储" else volume
        return if (path.isBlank()) volumeLabel else "$volumeLabel/$path"
    }
}
