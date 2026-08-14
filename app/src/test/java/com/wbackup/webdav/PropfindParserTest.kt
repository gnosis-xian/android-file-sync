package com.wbackup.webdav

import com.wbackup.webdav.webdav.PropfindParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * PROPFIND 207 响应解析测试。
 *
 * 各家服务端的 XML 差异极大（命名空间前缀、href 是否绝对 URL、是否 URL 编码、
 * 日期格式），解析错一处就会导致增量比对全线失效变成每次全量上传，
 * 所以按真实服务端的响应样本逐个覆盖。
 */
class PropfindParserTest {

    private fun parse(xml: String) = PropfindParser.parse(xml.trimIndent().byteInputStream())

    @Test
    fun `解析 Nextcloud 风格的 d 前缀响应`() {
        val list = parse(
            """
            <?xml version="1.0"?>
            <d:multistatus xmlns:d="DAV:">
              <d:response>
                <d:href>/remote.php/dav/files/user/backup/</d:href>
                <d:propstat>
                  <d:prop>
                    <d:resourcetype><d:collection/></d:resourcetype>
                    <d:getlastmodified>Tue, 05 Aug 2025 10:00:00 GMT</d:getlastmodified>
                  </d:prop>
                  <d:status>HTTP/1.1 200 OK</d:status>
                </d:propstat>
              </d:response>
              <d:response>
                <d:href>/remote.php/dav/files/user/backup/a.jpg</d:href>
                <d:propstat>
                  <d:prop>
                    <d:resourcetype/>
                    <d:getcontentlength>2048</d:getcontentlength>
                    <d:getlastmodified>Tue, 05 Aug 2025 10:30:00 GMT</d:getlastmodified>
                  </d:prop>
                  <d:status>HTTP/1.1 200 OK</d:status>
                </d:propstat>
              </d:response>
            </d:multistatus>
            """
        )

        assertEquals(2, list.size)
        assertTrue(list[0].isDirectory)
        val file = list[1]
        assertEquals("a.jpg", file.name)
        assertEquals(2048L, file.contentLength)
        assertTrue(file.lastModified > 0)
        assertEquals(false, file.isDirectory)
    }

    @Test
    fun `解析大写 D 前缀与绝对 URL 的 href`() {
        val list = parse(
            """
            <?xml version="1.0"?>
            <D:multistatus xmlns:D="DAV:">
              <D:response>
                <D:href>http://192.168.1.10:5244/dav/docs/b.txt</D:href>
                <D:propstat>
                  <D:prop>
                    <D:getcontentlength>100</D:getcontentlength>
                    <D:getlastmodified>Wed, 06 Aug 2025 08:00:00 GMT</D:getlastmodified>
                  </D:prop>
                  <D:status>HTTP/1.1 200 OK</D:status>
                </D:propstat>
              </D:response>
            </D:multistatus>
            """
        )

        assertEquals(1, list.size)
        // 绝对 URL 必须被剥成路径，否则和本地相对路径对不上
        assertEquals("/dav/docs/b.txt", list[0].path)
        assertEquals("b.txt", list[0].name)
    }

    @Test
    fun `href 的百分号编码被正确解码`() {
        val list = parse(
            """
            <?xml version="1.0"?>
            <d:multistatus xmlns:d="DAV:">
              <d:response>
                <d:href>/dav/%E7%85%A7%E7%89%87/%E5%B9%B4%E5%BA%A6%20%E6%80%BB%E7%BB%93.txt</d:href>
                <d:propstat>
                  <d:prop><d:getcontentlength>10</d:getcontentlength></d:prop>
                  <d:status>HTTP/1.1 200 OK</d:status>
                </d:propstat>
              </d:response>
            </d:multistatus>
            """
        )

        assertEquals("/dav/照片/年度 总结.txt", list[0].path)
        assertEquals("年度 总结.txt", list[0].name)
    }

    @Test
    fun `文件名中的加号不能被当成空格`() {
        // 这是刻意不用 URLDecoder 的原因：+ 在路径里是字面量
        val list = parse(
            """
            <?xml version="1.0"?>
            <d:multistatus xmlns:d="DAV:">
              <d:response>
                <d:href>/dav/a+b.txt</d:href>
                <d:propstat>
                  <d:prop><d:getcontentlength>1</d:getcontentlength></d:prop>
                  <d:status>HTTP/1.1 200 OK</d:status>
                </d:propstat>
              </d:response>
            </d:multistatus>
            """
        )

        assertEquals("a+b.txt", list[0].name)
    }

    @Test
    fun `404 的 propstat 块不污染有效属性`() {
        // 服务端常把查不到的属性单独放一个 404 propstat，不能把它当成有效值
        val list = parse(
            """
            <?xml version="1.0"?>
            <d:multistatus xmlns:d="DAV:">
              <d:response>
                <d:href>/dav/c.bin</d:href>
                <d:propstat>
                  <d:prop>
                    <d:getcontentlength>512</d:getcontentlength>
                    <d:getlastmodified>Thu, 07 Aug 2025 12:00:00 GMT</d:getlastmodified>
                  </d:prop>
                  <d:status>HTTP/1.1 200 OK</d:status>
                </d:propstat>
                <d:propstat>
                  <d:prop><d:getcontenttype/></d:prop>
                  <d:status>HTTP/1.1 404 Not Found</d:status>
                </d:propstat>
              </d:response>
            </d:multistatus>
            """
        )

        assertEquals(512L, list[0].contentLength)
        assertTrue(list[0].lastModified > 0)
    }

    @Test
    fun `尾斜杠的 href 一律识别为目录`() {
        val list = parse(
            """
            <?xml version="1.0"?>
            <d:multistatus xmlns:d="DAV:">
              <d:response>
                <d:href>/dav/sub/</d:href>
                <d:propstat>
                  <d:prop/>
                  <d:status>HTTP/1.1 200 OK</d:status>
                </d:propstat>
              </d:response>
            </d:multistatus>
            """
        )

        assertTrue(list[0].isDirectory)
        assertEquals("sub", list[0].name)
    }

    @Test
    fun `无命名空间前缀的响应同样可解析`() {
        val list = parse(
            """
            <?xml version="1.0"?>
            <multistatus xmlns="DAV:">
              <response>
                <href>/dav/d.txt</href>
                <propstat>
                  <prop><getcontentlength>7</getcontentlength></prop>
                  <status>HTTP/1.1 200 OK</status>
                </propstat>
              </response>
            </multistatus>
            """
        )

        assertEquals(1, list.size)
        assertEquals(7L, list[0].contentLength)
    }

    @Test
    fun `ISO8601 日期格式可被解析`() {
        val list = parse(
            """
            <?xml version="1.0"?>
            <d:multistatus xmlns:d="DAV:">
              <d:response>
                <d:href>/dav/e.txt</d:href>
                <d:propstat>
                  <d:prop>
                    <d:getcontentlength>1</d:getcontentlength>
                    <d:getlastmodified>2025-08-07T12:00:00Z</d:getlastmodified>
                  </d:prop>
                  <d:status>HTTP/1.1 200 OK</d:status>
                </d:propstat>
              </d:response>
            </d:multistatus>
            """
        )

        assertTrue(list[0].lastModified > 0)
    }

    @Test
    fun `空 multistatus 返回空列表而不是抛异常`() {
        val list = parse(
            """
            <?xml version="1.0"?>
            <d:multistatus xmlns:d="DAV:"></d:multistatus>
            """
        )
        assertNotNull(list)
        assertTrue(list.isEmpty())
    }
}
