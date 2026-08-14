package com.wbackup.webdav.webdav

/**
 * 远端路径规范化工具。
 *
 * 统一约定：
 * - 目录路径：以 `/` 开头、以 `/` 结尾，如 `/backup/photos/`
 * - 文件路径：以 `/` 开头、不以 `/` 结尾，如 `/backup/photos/a.jpg`
 * - 空路径归一为根 `/`
 */
object RemotePath {

    /** 规范化为目录形式 */
    fun normalizeDir(raw: String?): String {
        val cleaned = clean(raw)
        return if (cleaned == "/") "/" else "$cleaned/"
    }

    /** 规范化为文件形式（去掉结尾斜杠） */
    fun normalizeFile(raw: String?): String = clean(raw)

    /** 拆成不含空串的路径段列表，供 OkHttp 逐段编码 */
    fun segments(raw: String?): List<String> =
        clean(raw).split('/').filter { it.isNotEmpty() }

    /**
     * 目录 + 相对路径拼接。相对路径中的 `\` 会被转成 `/`，
     * 并过滤掉 `.`、`..` 等可能造成越权写入的段。
     */
    fun join(dir: String, relative: String): String {
        val base = normalizeDir(dir)
        val relSegments = relative.replace('\\', '/')
            .split('/')
            .filter { it.isNotEmpty() && it != "." && it != ".." }
        if (relSegments.isEmpty()) return base
        return base + relSegments.joinToString("/")
    }

    /** 取父目录（目录形式） */
    fun parentOf(filePath: String): String {
        val cleaned = clean(filePath)
        val idx = cleaned.lastIndexOf('/')
        if (idx <= 0) return "/"
        return cleaned.substring(0, idx + 1)
    }

    /** 取最后一段名称 */
    fun nameOf(path: String): String =
        clean(path).substringAfterLast('/', "")

    /**
     * 逐级展开目录路径，用于递归 MKCOL。
     * `/a/b/c/` -> ["/a/", "/a/b/", "/a/b/c/"]
     */
    fun expandDirs(dirPath: String): List<String> {
        val segs = segments(dirPath)
        if (segs.isEmpty()) return emptyList()
        val result = ArrayList<String>(segs.size)
        val sb = StringBuilder()
        for (seg in segs) {
            sb.append('/').append(seg)
            result.add("$sb/")
        }
        return result
    }

    private fun clean(raw: String?): String {
        if (raw.isNullOrBlank()) return "/"
        var p = raw.trim().replace('\\', '/')
        // 折叠连续斜杠
        while (p.contains("//")) p = p.replace("//", "/")
        if (!p.startsWith("/")) p = "/$p"
        if (p.length > 1 && p.endsWith("/")) p = p.dropLast(1)
        return p
    }
}
