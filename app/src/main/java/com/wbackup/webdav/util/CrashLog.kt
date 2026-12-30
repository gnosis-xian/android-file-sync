package com.wbackup.webdav.util

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Process
import android.util.Log
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.system.exitProcess

/**
 * 内置崩溃日志兜底。
 *
 * 为什么需要它：第三方上报（Bugly 等）依赖网络、控制台配置与端上初始化，
 * 一旦哪个环节没生效，「app 闪退」就变成无从下手的黑盒。这里在进程内捕获未处理异常，
 * 把完整堆栈 + 版本/机型信息落到应用私有目录，用户可在「主界面 → 崩溃日志」里直接查看并复制。
 *
 * 设计要点：
 * - **链式调用**原有 handler，不吞掉系统或其它 SDK 的崩溃处理（系统弹窗、Bugly 上报照常）；
 *   因此若接入 Bugly，请在其初始化**之后**再调用 [install]，保证两边都能收到异常。
 * - 只写本地文件、不发网络请求，单份日志有长度上限、只保留最近 [MAX_FILES] 份，不会撑爆存储。
 * - 全部逻辑包在 try/catch 里：崩溃处理路径本身再抛异常是最糟糕的情况。
 */
object CrashLog {

    private const val TAG = "CrashLog"
    private const val DIR_NAME = "crash"
    private const val FILE_PREFIX = "crash-"
    private const val FILE_SUFFIX = ".txt"

    /** 最多保留的崩溃日志份数（按时间从新到旧） */
    private const val MAX_FILES = 5

    /** 单份日志的最大字符数，防止堆栈过大时写出一个巨型文件 */
    private const val MAX_CHARS = 64 * 1024

    private val dateFormat = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.CHINA)
    private val fileNameFormat = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US)

    @Volatile
    private var installed = false

    /** 安装全局未捕获异常处理器（可重复调用，只生效一次） */
    fun install(context: Context) {
        if (installed) return
        installed = true
        val appContext = context.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()

        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            runCatching { write(appContext, thread, throwable) }
                .onFailure { Log.w(TAG, "写崩溃日志失败", it) }
            // 交回给上一个 handler；若没有，就按系统默认行为结束进程
            // （否则进程会带着未捕获异常继续跑，处于不可预期的状态）
            if (previous != null) {
                previous.uncaughtException(thread, throwable)
            } else {
                Process.killProcess(Process.myPid())
                exitProcess(10)
            }
        }
    }

    /** 是否有崩溃日志 */
    fun hasLog(context: Context): Boolean = crashFiles(context).isNotEmpty()

    /** 最新一份崩溃日志的文本内容，没有则返回 null */
    fun latest(context: Context): String? =
        crashFiles(context).firstOrNull()?.let { file ->
            runCatching { file.readText() }.getOrNull()
        }

    /** 清空全部崩溃日志 */
    fun clear(context: Context) {
        runCatching { crashFiles(context).forEach { it.delete() } }
    }

    // ---------------------------------------------------------------------

    private fun crashDir(context: Context): File = File(context.filesDir, DIR_NAME)

    /** 崩溃日志文件列表，按文件名（即时间）从新到旧 */
    private fun crashFiles(context: Context): List<File> {
        val dir = crashDir(context)
        if (!dir.isDirectory) return emptyList()
        return dir.listFiles { f: File -> f.isFile && f.name.startsWith(FILE_PREFIX) }
            ?.sortedByDescending { it.name }
            .orEmpty()
    }

    private fun write(context: Context, thread: Thread, throwable: Throwable) {
        val dir = crashDir(context)
        if (!dir.exists() && !dir.mkdirs()) return
        val now = Date()
        val target = File(dir, "$FILE_PREFIX${fileNameFormat.format(now)}$FILE_SUFFIX")
        val text = buildString {
            appendLine("时间：${dateFormat.format(now)}")
            appendLine("线程：${thread.name}")
            appendLine("版本：${appVersion(context)}")
            appendLine("包名：${context.packageName}")
            appendLine("设备：${Build.MANUFACTURER} ${Build.MODEL} · Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
            appendLine()
            append(stackTraceOf(throwable))
        }.take(MAX_CHARS)
        target.writeText(text)
        Log.e(TAG, "已记录崩溃日志：${target.name}")
        // 顺便打到 logcat，方便连着电脑时直接在 adb 里看到
        Log.e(TAG, "未捕获异常", throwable)
        prune(dir)
    }

    private fun stackTraceOf(throwable: Throwable): String {
        val writer = StringWriter()
        PrintWriter(writer).use { throwable.printStackTrace(it) }
        // 把「Caused by」链一并带上，否则只剩最外层异常，定位不到根因
        var cause = throwable.cause
        while (cause != null) {
            writer.appendLine()
            writer.appendLine("Caused by: ")
            PrintWriter(writer).use { cause.printStackTrace(it) }
            cause = cause.cause
        }
        return writer.toString()
    }

    /** 只保留最近 [MAX_FILES] 份（文件名带时间戳，按名字降序即时间降序） */
    private fun prune(dir: File) {
        val files = dir.listFiles { f: File -> f.isFile && f.name.startsWith(FILE_PREFIX) }
            ?.sortedByDescending { it.name }
            .orEmpty()
        files.drop(MAX_FILES).forEach { runCatching { it.delete() } }
    }

    private fun appVersion(context: Context): String = runCatching {
        val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.packageManager.getPackageInfo(
                context.packageName,
                PackageManager.PackageInfoFlags.of(0)
            )
        } else {
            @Suppress("DEPRECATION")
            context.packageManager.getPackageInfo(context.packageName, 0)
        }
        "${info.versionName}(${info.longVersionCode})"
    }.getOrDefault("未知")
}
