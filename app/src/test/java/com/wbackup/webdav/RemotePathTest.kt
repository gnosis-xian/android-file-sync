package com.wbackup.webdav

import com.wbackup.webdav.webdav.RemotePath
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 远端路径规范化测试。
 *
 * 用户手输的远程目录五花八门（少斜杠、多斜杠、反斜杠、首尾空格），
 * 这里必须全部收敛成统一形式，否则会在服务器上建出 `//backup` 这类畸形目录。
 */
class RemotePathTest {

    @Test
    fun `目录规范化统一补齐首尾斜杠`() {
        assertEquals("/backup/", RemotePath.normalizeDir("backup"))
        assertEquals("/backup/", RemotePath.normalizeDir("/backup"))
        assertEquals("/backup/", RemotePath.normalizeDir("/backup/"))
        assertEquals("/backup/photos/", RemotePath.normalizeDir("backup/photos"))
    }

    @Test
    fun `空值与空白归一为根目录`() {
        assertEquals("/", RemotePath.normalizeDir(null))
        assertEquals("/", RemotePath.normalizeDir(""))
        assertEquals("/", RemotePath.normalizeDir("   "))
        assertEquals("/", RemotePath.normalizeDir("/"))
    }

    @Test
    fun `折叠连续斜杠并转换反斜杠`() {
        assertEquals("/a/b/", RemotePath.normalizeDir("//a///b//"))
        assertEquals("/a/b/", RemotePath.normalizeDir("\\a\\b"))
    }

    @Test
    fun `拼接相对路径保持目录层级`() {
        assertEquals("/backup/2024/03/a.jpg", RemotePath.join("/backup", "2024/03/a.jpg"))
        assertEquals("/backup/a.jpg", RemotePath.join("backup/", "a.jpg"))
    }

    @Test
    fun `拼接时过滤掉跳级段防止越权写入`() {
        // `..` 若被透传，服务端可能被诱导写到备份目录之外
        assertEquals("/backup/etc/passwd", RemotePath.join("/backup", "../../etc/passwd"))
        assertEquals("/backup/a.jpg", RemotePath.join("/backup", "./a.jpg"))
    }

    @Test
    fun `相对路径为空时退回目录本身`() {
        assertEquals("/backup/", RemotePath.join("/backup", ""))
    }

    @Test
    fun `逐级展开目录用于递归建目录`() {
        assertEquals(
            listOf("/a/", "/a/b/", "/a/b/c/"),
            RemotePath.expandDirs("/a/b/c/")
        )
        assertEquals(emptyList<String>(), RemotePath.expandDirs("/"))
    }

    @Test
    fun `取父目录与末段名称`() {
        assertEquals("/backup/photos/", RemotePath.parentOf("/backup/photos/a.jpg"))
        assertEquals("/", RemotePath.parentOf("/a.jpg"))
        assertEquals("a.jpg", RemotePath.nameOf("/backup/a.jpg"))
    }

    @Test
    fun `拆分路径段供逐段编码`() {
        assertEquals(listOf("backup", "photos"), RemotePath.segments("//backup//photos//"))
        assertEquals(emptyList<String>(), RemotePath.segments("/"))
    }

    @Test
    fun `中文与空格路径原样保留不做编码`() {
        // 编码交给 OkHttp 逐段处理，规范化阶段不能提前转义
        assertEquals("/备份/我的 照片/", RemotePath.normalizeDir("备份/我的 照片"))
    }
}
