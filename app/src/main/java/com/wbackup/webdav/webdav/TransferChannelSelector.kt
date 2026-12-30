package com.wbackup.webdav.webdav

import com.wbackup.webdav.data.prefs.ServerConfig
import com.wbackup.webdav.domain.model.TransferChannel
import kotlinx.coroutines.CancellationException

/**
 * 一次通道选择的结果：选中的通道、实际使用的 URL，以及连接测试结论。
 */
data class ChannelChoice(
    val channel: TransferChannel,
    val url: String,
    val message: String
)

/**
 * 传输通道选择器：在已配置的内网 / 外网地址中，**优先内网，否则外网**。
 *
 * 选择策略：按「内网 → 外网」的优先级对每个地址做连接测试（PROPFIND/OPTIONS），
 * 第一个可达的地址即为本次备份使用的通道。连接测试复用 [WebDavClient.testConnection]，
 * 因此只要有任一通道能连上 WebDAV，就不会误判为失败。
 *
 * 调用方（备份引擎 / 配置页测试按钮）拿到 [ChannelChoice] 后即可据此创建客户端并打日志。
 */
object TransferChannelSelector {

    suspend fun select(config: ServerConfig): ChannelChoice? {
        val candidates = buildList {
            if (config.internalUrl.isNotBlank()) {
                add(ChannelChoice(TransferChannel.INTERNAL, config.internalUrl.trim(), ""))
            }
            if (config.externalUrl.isNotBlank()) {
                add(ChannelChoice(TransferChannel.EXTERNAL, config.externalUrl.trim(), ""))
            }
        }
        if (candidates.isEmpty()) return null

        for (candidate in candidates) {
            val probe = ServerConfig(
                internalUrl = candidate.url,
                externalUrl = "",
                username = config.username,
                password = config.password,
                allowSelfSignedCert = config.allowSelfSignedCert
            )
            // 不能用 runCatching().getOrNull()：它会连同 CancellationException 一起吞掉，
            // 导致备份取消时仍在继续探测下一个通道。
            val result = try {
                WebDavClient(probe).use { it.testConnection() }
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                null
            }
            if (result != null && result.success) {
                return candidate.copy(message = result.message)
            }
        }
        return null
    }
}
