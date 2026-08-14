package com.wbackup.webdav.domain.model

/**
 * 备份传输通道。
 *
 * - [INTERNAL] 内网（局域网）地址：速度最快、零流量费，备份时优先选用；
 * - [EXTERNAL] 外网地址：作为内网不可达时的兜底通道。
 *
 * 对应需求：服务器配置同时支持内外网，上传时优先内网、否则外网。
 */
enum class TransferChannel(val key: String, val label: String) {
    INTERNAL("internal", "内网"),
    EXTERNAL("external", "外网")
}
