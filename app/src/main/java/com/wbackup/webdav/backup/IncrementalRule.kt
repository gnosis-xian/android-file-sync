package com.wbackup.webdav.backup

import com.wbackup.webdav.webdav.WebDavResource

/**
 * 增量备份判定规则（需求「五、增量备份」第 2 条：判断依据为文件大小 + 最后修改时间）。
 *
 * 独立成纯函数对象而不是塞在 [BackupEngine] 里，是为了让这段最容易出错、
 * 一旦判错就会「漏传」或「重复全量传」的逻辑能被单元测试直接覆盖，
 * 不必依赖 Android Context 或真实 SAF 文件。
 */
object IncrementalRule {

    /**
     * 修改时间容差。
     *
     * WebDAV 的 `getlastmodified` 只精确到秒（RFC 1123 格式），而本地 SAF 给出的是毫秒，
     * 直接比较会因为亚秒级差异导致同一个文件每次备份都被判为「已修改」而重复上传。
     * 留 2 秒余量，同时也能吸收部分服务端的时钟漂移。
     */
    const val MTIME_TOLERANCE_MS = 2000L

    /**
     * 判断本地文件是否可以跳过上传。
     *
     * 跳过的充分条件：远端存在同名**文件**、字节数完全一致、且远端修改时间不早于本地
     * （允许 [MTIME_TOLERANCE_MS] 误差）。
     *
     * 设计倾向：**宁可多传，不可漏传**。因此以下情况一律重传——
     * - 远端不存在，或同名的是目录
     * - 远端未返回 `getcontentlength`（-1）或大小对不上
     * - 远端未返回可解析的修改时间（0）
     *
     * 唯一的例外是「本地时间未知但大小一致」：部分 SAF Provider（如某些网盘、
     * MTP 挂载点）不返回 `last_modified`，此时若还坚持重传，用户每次备份都会
     * 全量重来一遍，代价过大，故视为已备份。
     *
     * @param localSize 本地文件字节数
     * @param localMtime 本地最后修改时间（毫秒），未知为 0
     * @param remote 远端同名条目，不存在为 null
     */
    fun shouldSkip(localSize: Long, localMtime: Long, remote: WebDavResource?): Boolean {
        if (remote == null || remote.isDirectory) return false
        if (remote.contentLength < 0 || remote.contentLength != localSize) return false
        if (remote.lastModified <= 0L) return false
        if (localMtime <= 0L) return true
        return remote.lastModified + MTIME_TOLERANCE_MS >= localMtime
    }
}
