package com.wbackup.webdav.webdav

import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.InputStream
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/**
 * 解析 WebDAV `PROPFIND` 返回的 207 Multi-Status XML。
 *
 * 不同服务端（Nextcloud / Kodbox / 坚果云 / Apache mod_dav）的命名空间前缀写法不一致，
 * 因此这里开启命名空间感知后只比较 local name，避免写死 `d:` / `D:` 前缀。
 */
object PropfindParser {

    /**
     * 用标准 [XmlPullParserFactory] 而非 `android.util.Xml`：两者在 Android 上解析到的
     * 都是同一个 KXmlParser 实现，行为一致，但前者在纯 JVM 单元测试中也能工作。
     */
    private val factory: XmlPullParserFactory by lazy {
        XmlPullParserFactory.newInstance().apply { isNamespaceAware = true }
    }

    fun parse(input: InputStream): List<WebDavResource> {
        val parser = factory.newPullParser().apply {
            setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
            setInput(input, null)
        }

        val results = mutableListOf<WebDavResource>()

        // response 级别的累积值
        var href: String? = null
        var isDirectory = false
        var contentLength = -1L
        var lastModified = 0L

        // 当前 propstat 块的临时值（只有 status 为 2xx 才会提交）
        var inPropstat = false
        var propstatOk = true
        var tmpIsDirectory = false
        var tmpContentLength = -1L
        var tmpLastModified = 0L

        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> when (parser.name.lowercase(Locale.ROOT)) {
                    "response" -> {
                        href = null
                        isDirectory = false
                        contentLength = -1L
                        lastModified = 0L
                    }

                    "propstat" -> {
                        inPropstat = true
                        propstatOk = true
                        tmpIsDirectory = false
                        tmpContentLength = -1L
                        tmpLastModified = 0L
                    }

                    "href" -> href = parser.nextText().trim()

                    "status" -> if (inPropstat) {
                        // 形如 "HTTP/1.1 200 OK"
                        propstatOk = parser.nextText().contains(" 2")
                    }

                    "collection" -> tmpIsDirectory = true

                    "getcontentlength" -> tmpContentLength =
                        parser.nextText().trim().toLongOrNull() ?: -1L

                    "getlastmodified" -> tmpLastModified = parseDate(parser.nextText())
                }

                XmlPullParser.END_TAG -> when (parser.name.lowercase(Locale.ROOT)) {
                    "propstat" -> {
                        if (propstatOk) {
                            if (tmpIsDirectory) isDirectory = true
                            if (tmpContentLength >= 0) contentLength = tmpContentLength
                            if (tmpLastModified > 0) lastModified = tmpLastModified
                        }
                        inPropstat = false
                    }

                    "response" -> {
                        val rawHref = href
                        if (!rawHref.isNullOrEmpty()) {
                            val path = extractPath(rawHref)
                            // 目录 href 带尾斜杠，取名时需要先去掉
                            val trimmed = path.trimEnd('/')
                            val name = trimmed.substringAfterLast('/')
                            results += WebDavResource(
                                path = path,
                                name = name,
                                isDirectory = isDirectory || rawHref.endsWith("/"),
                                contentLength = contentLength,
                                lastModified = lastModified
                            )
                        }
                        href = null
                    }
                }
            }
            event = parser.next()
        }
        return results
    }

    /**
     * href 可能是绝对 URL（http://host/dav/a.jpg）也可能是绝对路径（/dav/a.jpg），
     * 统一抽取出 path 部分并做百分号解码。
     */
    private fun extractPath(href: String): String {
        val pathPart = if (href.startsWith("http://", true) || href.startsWith("https://", true)) {
            val schemeEnd = href.indexOf("://") + 3
            val slash = href.indexOf('/', schemeEnd)
            if (slash < 0) "/" else href.substring(slash)
        } else {
            href
        }
        return percentDecode(pathPart.substringBefore('?'))
    }

    /**
     * 百分号解码。刻意不使用 [java.net.URLDecoder]：它会把 `+` 解释成空格，
     * 而路径中的 `+` 是合法字面量，会导致文件名对不上从而重复上传。
     */
    private fun percentDecode(value: String): String {
        if (!value.contains('%')) return value
        val bytes = java.io.ByteArrayOutputStream(value.length)
        var i = 0
        while (i < value.length) {
            val c = value[i]
            if (c == '%' && i + 2 < value.length) {
                val hex = value.substring(i + 1, i + 3)
                val parsed = hex.toIntOrNull(16)
                if (parsed != null) {
                    bytes.write(parsed)
                    i += 3
                    continue
                }
            }
            // 非 ASCII 字符按 UTF-8 原样写回
            bytes.write(c.toString().toByteArray(Charsets.UTF_8))
            i++
        }
        return String(bytes.toByteArray(), Charsets.UTF_8)
    }

    private val dateFormats: List<SimpleDateFormat> by lazy {
        listOf(
            // RFC 1123，WebDAV getlastmodified 的标准格式
            "EEE, dd MMM yyyy HH:mm:ss zzz",
            "EEE, dd MMM yyyy HH:mm:ss Z",
            // 部分服务端返回 ISO8601
            "yyyy-MM-dd'T'HH:mm:ss'Z'",
            "yyyy-MM-dd'T'HH:mm:ssZ",
            "EEE MMM dd HH:mm:ss zzz yyyy"
        ).map { pattern ->
            SimpleDateFormat(pattern, Locale.US).apply {
                timeZone = TimeZone.getTimeZone("GMT")
                isLenient = true
            }
        }
    }

    private fun parseDate(raw: String?): Long {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty()) return 0L
        for (format in dateFormats) {
            val parsed = synchronized(format) { runCatching { format.parse(text) }.getOrNull() }
            if (parsed != null) return parsed.time
        }
        return 0L
    }
}
