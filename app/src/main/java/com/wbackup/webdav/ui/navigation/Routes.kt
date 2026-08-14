package com.wbackup.webdav.ui.navigation

/**
 * 导航路由常量。带有参数的路由使用 `/{arg}` 形式，
 * 取参时通过 [androidx.lifecycle.SavedStateHandle] 读取同名 key。
 */
object Routes {
    const val MAIN = "main"
    const val SERVER_CONFIG = "server_config"
    const val FOLDER_EDIT = "folder_edit/{folderId}"
    const val PROGRESS = "progress"
    const val HISTORY = "history"
    const val HISTORY_DETAIL = "history_detail/{recordId}"
    const val AUTO_BACKUP = "auto_backup"

    fun folderEdit(folderId: Long): String = "folder_edit/$folderId"
    fun historyDetail(recordId: Long): String = "history_detail/$recordId"
}
