package com.wbackup.webdav.webdav

/**
 * PROPFIND 返回的一个远端资源条目。
 *
 * @param path       解码后的绝对路径（含服务器 context path），如 /dav/backup/a.jpg
 * @param name       资源名称（最后一段）
 * @param isDirectory 是否为集合（目录）
 * @param contentLength 文件字节数，目录为 -1
 * @param lastModified 最后修改时间（毫秒），解析失败为 0
 */
data class WebDavResource(
    val path: String,
    val name: String,
    val isDirectory: Boolean,
    val contentLength: Long,
    val lastModified: Long
)
