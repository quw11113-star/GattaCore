package io.gatta.core.data.model

import kotlinx.serialization.Serializable

/**
 * 电脑端控制配置。
 *
 * **为什么要放进设置**：以前靠 Gatta 手敲 `curl http://192.168.1.10:8765`，
 * 换台电脑、换个 IP、路由器重新分配地址，就得重新告诉它一遍。
 * 放进设置后，这些是用户可见、可改的配置，不依赖任何一方"记住"。
 *
 * **协议边界**：本配置只描述"连哪"，不描述"怎么通信"。
 * 通信协议见 [io.gatta.core.agent.pc.PcControlClient]，是一套固定的
 * HTTP 端点（/ping、/act、/get、/put）。想接别的实现，照着写一个即可。
 */
@Serializable
data class PcControlSettings(
    /** 服务根地址，例如 http://192.168.1.10:8765。不在末尾加斜杠。 */
    val baseUrl: String = "",
    /**
     * 访问令牌。电脑端脚本若未启用鉴权则留空。
     *
     * 明文存在 DataStore 里，和 [McpServerSetting] 同等对待。
     * **仅适用于可信局域网**，不要拿它连公网地址。
     */
    val token: String = "",
    /** 单次请求超时（秒）。命令类操作可能很慢，默认给足。 */
    val timeoutSeconds: Int = 60,
) {
    /** 去掉末尾斜杠后的根地址，供拼接端点使用。 */
    fun normalizedBaseUrl(): String = baseUrl.trim().trimEnd('/')

    companion object {
        const val MIN_TIMEOUT_SECONDS = 5
        const val MAX_TIMEOUT_SECONDS = 600
    }
}
