package com.wbackup.webdav.webdav

import okhttp3.Authenticator
import okhttp3.Credentials
import okhttp3.Interceptor
import okhttp3.Request
import okhttp3.Response
import okhttp3.Route
import java.math.BigInteger
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger

/**
 * 记录一次会话中协商出来的 Digest 参数，供后续请求预先携带 Authorization 头。
 *
 * 之所以要缓存：上传使用流式 RequestBody，如果每次都靠 401 挑战再重发，
 * 大文件会白白上传两遍。缓存后除首次探测外都是一次成功。
 */
internal class DigestState {
    @Volatile var realm: String? = null
    @Volatile var nonce: String? = null
    @Volatile var qop: String? = null
    @Volatile var opaque: String? = null
    @Volatile var algorithm: String? = null

    val nonceCount = AtomicInteger(0)

    val isReady: Boolean get() = nonce != null

    fun reset() {
        realm = null
        nonce = null
        qop = null
        opaque = null
        algorithm = null
        nonceCount.set(0)
    }
}

/**
 * 预置认证头拦截器。
 *
 * - 默认走 Basic（绝大多数 WebDAV 服务端支持，Nextcloud / Kodbox / 坚果云均可）。
 * - 一旦 [DigestState] 中缓存了 Digest 挑战，则改用 Digest 预置头。
 */
internal class PreemptiveAuthInterceptor(
    private val username: String,
    private val password: String,
    private val digestState: DigestState
) : Interceptor {

    override fun intercept(chain: Interceptor.Chain): Response {
        val original = chain.request()
        if (username.isEmpty() || original.header("Authorization") != null) {
            return chain.proceed(original)
        }
        val header = if (digestState.isReady) {
            DigestHelper.buildHeader(username, password, original, digestState)
        } else {
            Credentials.basic(username, password, Charsets.UTF_8)
        }
        return chain.proceed(original.newBuilder().header("Authorization", header).build())
    }
}

/**
 * 处理 401 挑战：解析 `WWW-Authenticate`，若为 Digest 则缓存参数并重发一次。
 * Basic 情况下预置头已经带过了，再重试没有意义，直接放弃避免死循环。
 */
internal class WebDavAuthenticator(
    private val username: String,
    private val password: String,
    private val digestState: DigestState
) : Authenticator {

    override fun authenticate(route: Route?, response: Response): Request? {
        if (username.isEmpty()) return null
        // 已经重试过一次就不再重试，防止无限循环
        if (responseCount(response) >= 2) return null

        val challenge = response.headers("WWW-Authenticate")
            .firstOrNull { it.trim().startsWith("Digest", ignoreCase = true) }
            ?: return null

        val params = DigestHelper.parseChallenge(challenge)
        val nonce = params["nonce"] ?: return null

        digestState.realm = params["realm"]
        digestState.nonce = nonce
        digestState.qop = params["qop"]
        digestState.opaque = params["opaque"]
        digestState.algorithm = params["algorithm"]
        digestState.nonceCount.set(0)

        val header = DigestHelper.buildHeader(username, password, response.request, digestState)
        return response.request.newBuilder().header("Authorization", header).build()
    }

    private fun responseCount(response: Response): Int {
        var count = 1
        var prior = response.priorResponse
        while (prior != null) {
            count++
            prior = prior.priorResponse
        }
        return count
    }
}

/** HTTP Digest（RFC 2617，MD5 / MD5-sess，qop=auth）实现。 */
internal object DigestHelper {

    private val random = SecureRandom()

    fun parseChallenge(header: String): Map<String, String> {
        val body = header.trim().removePrefix("Digest").removePrefix("digest").trim()
        val result = mutableMapOf<String, String>()
        var i = 0
        while (i < body.length) {
            val eq = body.indexOf('=', i)
            if (eq < 0) break
            val key = body.substring(i, eq).trim().trim(',').trim().lowercase(Locale.ROOT)
            var valueStart = eq + 1
            val value: String
            if (valueStart < body.length && body[valueStart] == '"') {
                valueStart++
                val end = body.indexOf('"', valueStart)
                if (end < 0) break
                value = body.substring(valueStart, end)
                i = end + 1
            } else {
                var end = body.indexOf(',', valueStart)
                if (end < 0) end = body.length
                value = body.substring(valueStart, end).trim()
                i = end
            }
            result[key] = value
            // 跳过分隔逗号与空白
            while (i < body.length && (body[i] == ',' || body[i].isWhitespace())) i++
        }
        return result
    }

    fun buildHeader(
        username: String,
        password: String,
        request: Request,
        state: DigestState
    ): String {
        val realm = state.realm.orEmpty()
        val nonce = state.nonce.orEmpty()
        val algorithm = state.algorithm ?: "MD5"
        // qop 可能是 "auth,auth-int"，只支持 auth
        val qop = state.qop?.split(',')?.map { it.trim() }?.firstOrNull { it == "auth" }

        val uri = buildString {
            append(request.url.encodedPath)
            request.url.encodedQuery?.let { append('?').append(it) }
        }

        val cnonce = generateCnonce()
        val nc = String.format(Locale.US, "%08x", state.nonceCount.incrementAndGet())

        var ha1 = md5("$username:$realm:$password")
        if (algorithm.equals("MD5-sess", ignoreCase = true)) {
            ha1 = md5("$ha1:$nonce:$cnonce")
        }
        val ha2 = md5("${request.method}:$uri")

        val responseDigest = if (qop != null) {
            md5("$ha1:$nonce:$nc:$cnonce:$qop:$ha2")
        } else {
            md5("$ha1:$nonce:$ha2")
        }

        return buildString {
            append("Digest ")
            append("username=\"").append(username).append("\", ")
            append("realm=\"").append(realm).append("\", ")
            append("nonce=\"").append(nonce).append("\", ")
            append("uri=\"").append(uri).append("\", ")
            append("response=\"").append(responseDigest).append("\"")
            if (!state.algorithm.isNullOrEmpty()) append(", algorithm=").append(algorithm)
            if (qop != null) {
                append(", qop=").append(qop)
                append(", nc=").append(nc)
                append(", cnonce=\"").append(cnonce).append("\"")
            }
            state.opaque?.let { append(", opaque=\"").append(it).append("\"") }
        }
    }

    private fun generateCnonce(): String {
        val bytes = ByteArray(8)
        random.nextBytes(bytes)
        return bytes.joinToString("") { "%02x".format(it) }
    }

    private fun md5(text: String): String {
        val digest = MessageDigest.getInstance("MD5").digest(text.toByteArray(Charsets.UTF_8))
        return BigInteger(1, digest).toString(16).padStart(32, '0')
    }
}
