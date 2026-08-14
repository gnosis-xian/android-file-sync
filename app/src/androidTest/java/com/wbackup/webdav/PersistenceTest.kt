package com.wbackup.webdav

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.wbackup.webdav.data.local.AppDatabase
import com.wbackup.webdav.data.local.entity.BackupFailedFileEntity
import com.wbackup.webdav.data.local.entity.BackupFolderEntity
import com.wbackup.webdav.data.local.entity.BackupFolderResultEntity
import com.wbackup.webdav.data.local.entity.BackupRecordEntity
import com.wbackup.webdav.data.prefs.SecureStore
import com.wbackup.webdav.domain.model.BackupResultStatus
import com.wbackup.webdav.domain.model.BackupTrigger
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 持久化层验证：Room 四张表的读写与级联清理、Keystore 加密存储往返。
 *
 * 对应需求「二、多文件夹管理」「七、备份记录（保留最近 100 条）」
 * 「八、密码加密存储」。
 */
@RunWith(AndroidJUnit4::class)
class PersistenceTest {

    private lateinit var db: AppDatabase
    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun tearDown() = db.close()

    // ------------------------------------------------------------------

    @Test
    fun 文件夹增删改查与排序() = runBlocking {
        val dao = db.folderDao()
        val a = dao.insert(folder("相册", "content://tree/a", "/backup/photos/", order = 0))
        val b = dao.insert(folder("文档", "content://tree/b", "/backup/docs/", order = 1))

        assertEquals(2, dao.getAll().size)
        assertEquals("相册", dao.getById(a)?.displayName)
        assertEquals(1, dao.countByLocalUri("content://tree/a"))
        assertEquals(0, dao.countByLocalUri("content://tree/zzz"))
        assertEquals(2, dao.nextSortOrder())

        // 重排序后顺序应反转
        dao.reorder(listOf(b, a))
        assertEquals(listOf("文档", "相册"), dao.getAll().map { it.displayName })

        // 勾选状态与自动备份开关
        dao.setAllSelected(false)
        assertTrue(dao.getSelected().isEmpty())
        dao.setSelected(a, true)
        assertEquals(listOf("相册"), dao.getSelected().map { it.displayName })
        dao.setAutoBackupEnabled(b, false)
        assertEquals(listOf("相册"), dao.getAutoBackupEnabled().map { it.displayName })

        // 备份结果回写
        dao.updateLastBackup(a, 1_700_000_000_000L, BackupResultStatus.SUCCESS, "上传 3，跳过 1")
        val updated = dao.getById(a)!!
        assertEquals(BackupResultStatus.SUCCESS, updated.lastBackupStatus)
        assertEquals("上传 3，跳过 1", updated.lastBackupMessage)

        dao.deleteById(a)
        assertEquals(1, dao.getAll().size)
        assertNull(dao.getById(a))
    }

    @Test
    fun 备份记录明细级联删除() = runBlocking {
        val dao = db.recordDao()
        val recordId = dao.insertRecord(
            BackupRecordEntity(
                startTime = System.currentTimeMillis(),
                trigger = BackupTrigger.MANUAL,
                status = BackupResultStatus.PARTIAL,
                folderCount = 1,
                totalFiles = 5,
                successCount = 4,
                failedCount = 1
            )
        )
        dao.insertFolderResult(
            BackupFolderResultEntity(
                recordId = recordId,
                folderId = 1L,
                folderName = "相册",
                remotePath = "/backup/photos/",
                status = BackupResultStatus.PARTIAL,
                totalFiles = 5,
                successCount = 4,
                failedCount = 1
            )
        )
        dao.insertFailedFiles(
            listOf(
                BackupFailedFileEntity(
                    recordId = recordId,
                    folderName = "相册",
                    relativePath = "2024/图 1.jpg",
                    fileSize = 1024,
                    errorMessage = "上传失败：HTTP 507 服务器空间不足",
                    timestamp = System.currentTimeMillis()
                )
            )
        )

        assertEquals(1, dao.observeFolderResults(recordId).first().size)
        assertEquals(1, dao.getFailedFiles(recordId).size)
        assertEquals(BackupResultStatus.PARTIAL, dao.getRecord(recordId)!!.status)

        // 删除主记录后，明细应被级联清理
        dao.deleteRecord(recordId)
        assertNull(dao.getRecord(recordId))
        assertTrue("失败明细应随主记录级联删除", dao.getFailedFiles(recordId).isEmpty())
        assertTrue(dao.observeFolderResults(recordId).first().isEmpty())
    }

    @Test
    fun 历史记录只保留最近一百条() = runBlocking {
        val dao = db.recordDao()
        repeat(120) { i ->
            dao.insertRecord(
                BackupRecordEntity(
                    startTime = 1_700_000_000_000L + i * 1000L,
                    status = BackupResultStatus.SUCCESS
                )
            )
        }
        dao.trimTo(100)
        val remaining = dao.observeRecent(200).first()
        assertEquals("应裁剪到 100 条", 100, remaining.size)
        // 保留的应是时间最新的那批
        assertEquals(1_700_000_119_000L, remaining.first().startTime)
        assertEquals(1_700_000_020_000L, remaining.last().startTime)
    }

    @Test
    fun 密码经_Keystore_加密后可正确还原() {
        val store = SecureStore(context)
        val secret = "P@ssw0rd·中文密码 with space"
        store.putString(SecureStore.KEY_PASSWORD, secret)
        assertEquals(secret, store.getString(SecureStore.KEY_PASSWORD))

        // 落盘内容必须是密文，不能出现明文
        val raw = context.getSharedPreferences("webdav_secure_prefs", Context.MODE_PRIVATE)
            .getString(SecureStore.KEY_PASSWORD, null)
        assertTrue("落盘值不应为空", !raw.isNullOrBlank())
        assertNotEquals("落盘不得是明文", secret, raw)
        assertTrue("密文应为 iv:cipher 格式", raw!!.contains(":"))

        // 同一明文两次加密应产生不同密文（随机 IV）
        store.putString(SecureStore.KEY_PASSWORD, secret)
        val raw2 = context.getSharedPreferences("webdav_secure_prefs", Context.MODE_PRIVATE)
            .getString(SecureStore.KEY_PASSWORD, null)
        assertNotEquals("随机 IV 应使密文每次不同", raw, raw2)

        store.putString(SecureStore.KEY_PASSWORD, null)
        assertNull(store.getString(SecureStore.KEY_PASSWORD))
        store.clear()
    }

    // ------------------------------------------------------------------

    private fun folder(name: String, uri: String, remote: String, order: Int) =
        BackupFolderEntity(
            displayName = name,
            localUri = uri,
            localPathLabel = name,
            remotePath = remote,
            sortOrder = order
        )
}
