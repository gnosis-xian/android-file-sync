package com.wbackup.webdav.webdav

import android.util.Log
import com.wbackup.webdav.data.prefs.ServerConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.Closeable
import java.io.IOException
import java.util.Collections
import java.util.concurrent.TimeUnit
import kotlin.coroutines.cancellation.CancellationException
import kotlin.coroutines.coroutineContext
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** 连接测试结果 */
data class ConnectionTestResult(
    val success: Boolean,
    val message: String
)

/**
 * 轻量 WebDAV 客户端，基于 OkHttp 直接实现 PROPFIND / MKCOL / PUT / OPTIONS。
 *
 * 为什么不用 sardine-android：
 * 1. 需要精细的上传进度回调（sardine 只暴露 InputStream，拿不到实时字节数）；
 * 2. 需要「可选信任自签名证书」这种运行时可切换的 SSL 策略；
 * 3. 需要把 HTTP 状态码翻译成中文错误原因展示在进度页；
 * 4. 少一个 JitPack 依赖，构建更稳定。
 *
 * 线程模型：所有挂起函数内部切到 [Dispatchers.IO]，并通过 [await] 支持协程取消
 * 时立即中断底层 Call（对应需求「四、2 备份过程中支持取消」）。
 *
 * 实例与一次备份会话绑定，会话结束调用 [close] 释放连接池。
 */
class WebDavClient(
    private val config: ServerConfig,
    /** 并发上传上限；默认取自 [UPLOAD_CONCURRENCY]，可被设置项覆盖 */
    private val uploadConcurrency: Int = UPLOAD_CONCURRENCY
) : Closeable {

    private val digestState = DigestState()

    /** 已确认存在的远端目录缓存，避免同一目录反复 MKCOL */
    private val ensuredDirs: MutableSet<String> = Collections.synchronizedSet(mutableSetOf<String>())

    private val client: OkHttpClient by lazy { buildClient() }

    private fun buildClient(): OkHttpClient {
        // 并发上传上限：连接池与调度器都按它来限制，避免一次性打开过多连接挤占资源。
        // BackupEngine 的协程并发度也引用同一个值，二者保持一致。该值来自设置项（默认 3）。
        val dispatcher = Dispatcher().apply {
            maxRequests = uploadConcurrency * 2
            maxRequestsPerHost = uploadConcurrency
        }
        val builder = OkHttpClient.Builder()
            .connectTimeout(CONNECT_TIMEOUT_SEC, TimeUnit.SECONDS)
            .readTimeout(READ_TIMEOUT_SEC, TimeUnit.SECONDS)
            // writeTimeout 作用于单次 socket 写操作，不是整个大文件的总时长，
            // 因此设成 2 分钟既能兜住卡死，又不会误伤大文件上传。
            .writeTimeout(WRITE_TIMEOUT_SEC, TimeUnit.SECONDS)
            .callTimeout(0, TimeUnit.MILLISECONDS)
            .connectionPool(ConnectionPool(uploadConcurrency, 5, TimeUnit.MINUTES))
            .dispatcher(dispatcher)
            .retryOnConnectionFailure(true)
            .followRedirects(true)
            .addInterceptor(PreemptiveAuthInterceptor(config.username, config.password, digestState))
            .authenticator(WebDavAuthenticator(config.username, config.password, digestState))

        if (config.allowSelfSignedCert) {
            InsecureTrust.apply(builder)
        }
        return builder.build()
    }

    // ------------------------------------------------------------------
    // 对外能力
    // ------------------------------------------------------------------

    /**
     * 测试连接，对应需求「一、3」。
     * 先尝试 PROPFIND（最能证明 WebDAV 可用），失败再退化到 OPTIONS 探测 DAV 头。
     */
    suspend fun testConnection(): ConnectionTestResult = withContext(Dispatchers.IO) {
        val base = parseBaseUrl() ?: return@withContext ConnectionTestResult(
            false,
            "服务器地址格式不正确，请填写完整地址，例如 http://192.168.1.10:5244/dav"
        )
        try {
            val request = Request.Builder()
                .url(urlFor("/", directory = true))
                .header("Depth", "0")
                .header("Content-Type", "application/xml; charset=utf-8")
                .method("PROPFIND", PROPFIND_BODY.toRequestBody(XML_MEDIA_TYPE))
                .build()

            client.newCall(request).await().use { response ->
                when {
                    response.code == 207 || response.isSuccessful -> {
                        val server = response.header("Server").orEmpty()
                        val dav = response.header("DAV").orEmpty()
                        val extra = buildList {
                            if (server.isNotBlank()) add("服务器：$server")
                            if (dav.isNotBlank()) add("DAV：$dav")
                        }.joinToString("，")
                        ConnectionTestResult(
                            true,
                            if (extra.isBlank()) "连接成功，地址 $base 可用" else "连接成功（$extra）"
                        )
                    }

                    response.code == 401 -> ConnectionTestResult(false, "认证失败：用户名或密码错误")
                    response.code == 403 -> ConnectionTestResult(false, "认证通过但无访问权限，请检查账号权限")
                    response.code == 404 -> ConnectionTestResult(
                        false,
                        "地址不存在（404）：请确认 WebDAV 入口路径，例如是否缺少 /dav 后缀"
                    )

                    response.code == 405 || response.code == 501 -> optionsFallback()
                    else -> ConnectionTestResult(
                        false,
                        "连接失败：HTTP ${response.code} ${response.message}"
                    )
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            ConnectionTestResult(false, WebDavException.fromThrowable(t, "连接测试").userMessage)
        }
    }

    private suspend fun optionsFallback(): ConnectionTestResult = try {
        val request = Request.Builder().url(urlFor("/", directory = true)).method("OPTIONS", null).build()
        client.newCall(request).await().use { response ->
            val dav = response.header("DAV")
            when {
                !response.isSuccessful ->
                    ConnectionTestResult(false, "连接失败：HTTP ${response.code} ${response.message}")

                dav.isNullOrBlank() ->
                    ConnectionTestResult(false, "该地址可访问，但未声明 DAV 能力，可能不是 WebDAV 入口")

                else -> ConnectionTestResult(true, "连接成功（DAV：$dav）")
            }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (t: Throwable) {
        ConnectionTestResult(false, WebDavException.fromThrowable(t, "连接测试").userMessage)
    }

    /**
     * 列出远端目录下的一层内容，返回 `名称 -> 资源` 的映射，用于增量比对。
     * 目录不存在时返回空 Map（首次备份的正常情况，不视为错误）。
     */
    suspend fun listDirectory(dirPath: String): Map<String, WebDavResource> =
        withContext(Dispatchers.IO) {
            val url = urlFor(dirPath, directory = true)
            val request = Request.Builder()
                .url(url)
                .header("Depth", "1")
                .header("Content-Type", "application/xml; charset=utf-8")
                .method("PROPFIND", PROPFIND_BODY.toRequestBody(XML_MEDIA_TYPE))
                .build()

            try {
                client.newCall(request).await().use { response ->
                    if (response.code == 404) return@use emptyMap()
                    if (response.code != 207 && !response.isSuccessful) {
                        throw WebDavException.fromHttpCode(response.code, "读取远端目录")
                    }
                    val body = response.body ?: return@use emptyMap()
                    val selfPath = "/" + url.pathSegments.filter { it.isNotEmpty() }.joinToString("/")
                    PropfindParser.parse(body.byteStream())
                        .asSequence()
                        .filter { it.path.trimEnd('/') != selfPath.trimEnd('/') }
                        .filter { it.name.isNotEmpty() }
                        .associateBy { it.name }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                throw WebDavException.fromThrowable(t, "读取远端目录")
            }
        }

    /**
     * 确保远端目录存在（逐级 MKCOL），对应需求「四、4 保持本地目录结构」。
     * 已创建过的目录会被缓存，同一次会话内不会重复请求。
     */
    suspend fun ensureDirectory(dirPath: String) {
        val normalized = RemotePath.normalizeDir(dirPath)
        if (normalized == "/" || ensuredDirs.contains(normalized)) return

        withContext(Dispatchers.IO) {
            for (level in RemotePath.expandDirs(normalized)) {
                coroutineContext.ensureActive()
                if (ensuredDirs.contains(level)) continue
                mkcol(level)
                ensuredDirs.add(level)
            }
        }
    }

    private suspend fun mkcol(dirPath: String) {
        val request = Request.Builder()
            .url(urlFor(dirPath, directory = true))
            .method("MKCOL", null)
            .build()
        try {
            client.newCall(request).await().use { response ->
                when (response.code) {
                    201 -> Unit                    // 创建成功
                    200, 204 -> Unit               // 少数服务端返回 200
                    301, 302 -> Unit               // 已存在并发生重定向
                    405 -> Unit                    // Method Not Allowed = 目录已存在
                    409 -> throw WebDavException("父目录不存在，无法创建 $dirPath", 409)
                    else -> if (!response.isSuccessful) {
                        throw WebDavException.fromHttpCode(response.code, "创建远端目录 $dirPath")
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            throw WebDavException.fromThrowable(t, "创建远端目录 $dirPath")
        }
    }

    /**
     * 上传单个文件（覆盖写）。
     *
     * @param remoteFilePath 远端完整文件路径
     * @param length         文件字节数，用于设置 Content-Length 与计算进度
     * @param onProgress     进度回调：(已写字节, 总字节)
     */
    suspend fun upload(
        remoteFilePath: String,
        length: Long,
        mimeType: String?,
        provider: StreamProvider,
        onProgress: (Long, Long) -> Unit
    ) = withContext(Dispatchers.IO) {
        val path = RemotePath.normalizeFile(remoteFilePath)
        val body = StreamRequestBody(
            provider = provider,
            length = length,
            mediaType = (mimeType ?: DEFAULT_MIME).toMediaTypeOrNull(),
            onProgress = onProgress
        )
        val request = Request.Builder()
            .url(urlFor(path, directory = false))
            .header("Content-Type", mimeType ?: DEFAULT_MIME)
            // 明确禁用 Expect: 100-continue，部分服务端对其支持不佳
            .put(body)
            .build()

        try {
            client.newCall(request).await().use { response ->
                when {
                    response.isSuccessful -> Unit          // 200 / 201 / 204
                    response.code == 409 -> {
                        // 父目录缺失，补建后重试一次
                        ensuredDirs.remove(RemotePath.parentOf(path))
                        ensureDirectory(RemotePath.parentOf(path))
                        retryUpload(path, length, mimeType, provider, onProgress)
                    }

                    else -> throw WebDavException.fromHttpCode(response.code, "上传文件")
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            throw WebDavException.fromThrowable(t, "上传文件")
        }
    }

    private suspend fun retryUpload(
        path: String,
        length: Long,
        mimeType: String?,
        provider: StreamProvider,
        onProgress: (Long, Long) -> Unit
    ) {
        val body = StreamRequestBody(
            provider, length, (mimeType ?: DEFAULT_MIME).toMediaTypeOrNull(), onProgress
        )
        val request = Request.Builder()
            .url(urlFor(path, directory = false))
            .header("Content-Type", mimeType ?: DEFAULT_MIME)
            .put(body)
            .build()
        client.newCall(request).await().use { response ->
            if (!response.isSuccessful) {
                throw WebDavException.fromHttpCode(response.code, "上传文件")
            }
        }
    }

    override fun close() {
        runCatching {
            client.dispatcher.executorService.shutdown()
            client.connectionPool.evictAll()
            client.cache?.close()
        }.onFailure { Log.w(TAG, "释放 OkHttp 资源失败", it) }
    }

    // ------------------------------------------------------------------
    // URL 构造
    // ------------------------------------------------------------------

    private fun parseBaseUrl(): HttpUrl? {
        var raw = config.baseUrl.trim()
        if (raw.isEmpty()) return null
        if (!raw.startsWith("http://", true) && !raw.startsWith("https://", true)) {
            raw = "http://$raw"
        }
        // 去掉结尾斜杠，避免 addPathSegment 产生 //
        raw = raw.trimEnd('/')
        return raw.toHttpUrlOrNull()
    }

    /**
     * 把「基地址 + 远端相对路径」拼成最终 URL，逐段交给 OkHttp 做百分号编码，
     * 中文、空格、# 等字符都能正确处理。
     */
    private fun urlFor(path: String, directory: Boolean): HttpUrl {
        val base = parseBaseUrl() ?: throw WebDavException("服务器地址无效，请重新配置")
        val builder = base.newBuilder()
        RemotePath.segments(path).forEach { builder.addPathSegment(it) }
        // 目录必须以 / 结尾，否则部分服务端（如 Apache mod_dav）会 301
        if (directory) builder.addPathSegment("")
        return builder.build()
    }

    // ------------------------------------------------------------------

    /**
     * 把 OkHttp 的异步回调桥接成挂起函数，并在协程取消时立即 cancel 底层 Call，
     * 让「取消备份」能够真正中断正在传输的大文件。
     */
    private suspend fun Call.await(): Response = suspendCancellableCoroutine { cont ->
        cont.invokeOnCancellation { runCatching { cancel() } }
        enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (!cont.isCancelled) cont.resumeWithException(e)
            }

            override fun onResponse(call: Call, response: Response) {
                // 若协程在回调抵达后才被取消，需要主动关闭响应体防止连接泄漏
                val onCancel: (Throwable) -> Unit = { response.closeQuietly() }
                cont.resume(response, onCancel)
            }
        })
    }

    private fun Response.closeQuietly() = runCatching { close() }

    companion object {
        const val TAG = "WebDavClient"
        const val CONNECT_TIMEOUT_SEC = 20L
        const val READ_TIMEOUT_SEC = 60L
        const val WRITE_TIMEOUT_SEC = 120L
        const val DEFAULT_MIME = "application/octet-stream"

        /** 并发上传数量上限：同时约束 OkHttp 连接池/调度器与 BackupEngine 协程并发度。 */
        const val UPLOAD_CONCURRENCY = 3

        val XML_MEDIA_TYPE = "application/xml; charset=utf-8".toMediaTypeOrNull()

        /** 只请求增量比对真正需要的四个属性，减少响应体积 */
        val PROPFIND_BODY = """
            <?xml version="1.0" encoding="utf-8"?>
            <d:propfind xmlns:d="DAV:">
              <d:prop>
                <d:resourcetype/>
                <d:getcontentlength/>
                <d:getlastmodified/>
                <d:displayname/>
              </d:prop>
            </d:propfind>
        """.trimIndent()
    }
}
