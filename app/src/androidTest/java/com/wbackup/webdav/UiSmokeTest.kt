package com.wbackup.webdav

import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * UI 冒烟测试。
 *
 * 目的：
 * 1. 验证各页面导航与标题渲染正常；
 * 2. 逐页截图，作为人工复核素材；
 * 3. 真实 WebDAV 连接与上传链路由 [WebDavClientE2ETest] 覆盖。
 *
 * 不依赖坐标，全部用控件文字 / contentDescription 定位，稳定性高。
 */
class UiSmokeTest {

    private lateinit var device: UiDevice

    /**
     * 真实运行的包名。debug 变体带 `.debug` 后缀，不能硬编码，
     * 否则 `am start` 与 `By.res` 都会落空。
     */
    private val pkg: String
        get() = InstrumentationRegistry.getInstrumentation().targetContext.packageName

    /** Activity 类名固定在 namespace 下，不随 applicationIdSuffix 变化 */
    private val activity = "com.wbackup.webdav.MainActivity"

    private val timeoutMs: Long = 8000

    @Before
    fun launch() {
        device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        device.pressHome()
        // 通过 am 启动后等待主界面标题出现
        device.executeShellCommand(
            "am start -W -n $pkg/$activity -a android.intent.action.MAIN --ez open_progress false"
        )
        device.wait(Until.hasObject(By.text("WebDAV 备份")), timeoutMs)
    }

    private fun waitTitle(title: String): UiObject2 {
        val obj = device.wait(Until.findObject(By.text(title)), timeoutMs)
        assertNotNull("未找到标题：$title", obj)
        return obj!!
    }

    private fun tap(contentDescription: String): UiObject2 {
        val obj = device.wait(Until.findObject(By.desc(contentDescription)), timeoutMs)
        assertNotNull("未找到控件：$contentDescription", obj)
        obj!!.click()
        return obj
    }

    private fun shot(name: String): java.io.File {
        // 写到 /sdcard/Download/ 便于 adb pull 直接取图（无需 run-as / root）
        val dir = java.io.File("/sdcard/Download").also { it.mkdirs() }
        val f = java.io.File(dir, "$name.png")
        device.takeScreenshot(f)
        return f
    }

    @Test
    fun 主页渲染并导航到服务器配置() {
        waitTitle("WebDAV 备份")
        // 截图：主页
        val mainShot = shot("ui-main")
        assertTrue("主页截图应已生成", mainShot.exists())

        // 通过顶栏「服务器配置」图标进入
        tap("服务器配置")
        val title = waitTitle("服务器配置")
        assertNotNull(title)
        val serverShot = shot("ui-server")
        assertTrue(serverShot.exists())
    }

    @Test
    fun 服务器配置页可浏览并截图() {
        // 先回到主页再进配置页，保证状态干净
        launch()
        tap("服务器配置")
        waitTitle("服务器配置")

        // 截图：服务器配置页（含输入框布局），供人工复核。
        // 真实连接链路由 WebDavClientE2ETest 覆盖（已通过）。
        val serverShot = shot("ui-server")
        assertTrue("服务器配置页截图应已生成", serverShot.exists())
    }

    @Test
    fun 可进入备份记录与自动备份与添加文件夹页() {
        launch()
        tap("历史记录")
        // 主页只有 contentDescription 是「历史记录」，标题文字节点仅存在于本页
        waitTitle("历史记录")
        val h = shot("ui-history")
        assertTrue(h.exists())
        device.pressBack()

        waitTitle("WebDAV 备份")
        tap("自动备份")
        waitTitle("自动备份")
        val a = shot("ui-auto")
        assertTrue(a.exists())
        device.pressBack()

        waitTitle("WebDAV 备份")
        tap("添加文件夹")
        waitTitle("添加文件夹")
        val f = shot("ui-folder")
        assertTrue(f.exists())
    }
}
