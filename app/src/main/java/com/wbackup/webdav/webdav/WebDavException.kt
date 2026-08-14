package com.wbackup.webdav.webdav

import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException
import javax.net.ssl.SSLHandshakeException

/**
 * WebDAV 操作异常。[userMessage] 已经是可直接展示给用户的中文文案。
 */
class WebDavException(
    val userMessage: String,
    val httpCode: Int? = null,
    cause: Throwable? = null
) : IOException(userMessage, cause) {

    companion object {

        /** 把 HTTP 状态码翻译成用户能看懂的原因 */
        fun fromHttpCode(code: Int, operation: String, detail: String? = null): WebDavException {
            val msg = when (code) {
                401 -> "认证失败：用户名或密码错误"
                403 -> "服务器拒绝访问：账号无该目录的写入权限"
                404 -> "路径不存在：请检查服务器地址与远程目录"
                405 -> "服务器不允许该操作（$operation）"
                409 -> "父目录不存在，无法创建"
                412 -> "前置条件失败：目标可能已被其他端修改"
                413 -> "文件过大，超出服务器允许的上传大小"
                423 -> "资源被锁定，请稍后重试"
                429 -> "请求过于频繁，服务器暂时限流"
                in 500..502 -> "服务器内部错误（HTTP $code）"
                503 -> "服务暂不可用，可能正在维护"
                507 -> "服务器存储空间不足"
                else -> "$operation 失败（HTTP $code）"
            }
            return WebDavException(
                userMessage = if (detail.isNullOrBlank()) msg else "$msg：$detail",
                httpCode = code
            )
        }

        /** 把底层网络异常翻译成用户能看懂的原因 */
        fun fromThrowable(t: Throwable, operation: String): WebDavException {
            if (t is WebDavException) return t
            val msg = when (t) {
                is UnknownHostException -> "无法解析服务器地址，请检查网址或网络连接"
                is SSLHandshakeException ->
                    "HTTPS 证书校验失败。若使用自签名证书，请在服务器配置中开启「信任自签名证书」"
                is SSLException -> "SSL 连接异常：${t.message ?: "未知错误"}"
                is ConnectException -> "无法连接服务器，请确认地址、端口以及服务是否已启动"
                is NoRouteToHostException -> "网络不可达，请检查是否与服务器处于同一网络"
                is SocketTimeoutException -> "连接超时，服务器无响应"
                is InterruptedIOException -> "请求超时或被中断"
                else -> "$operation 失败：${t.message ?: t.javaClass.simpleName}"
            }
            return WebDavException(msg, cause = t)
        }
    }
}
