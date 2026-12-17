package io.gatta.core.data.repository

import io.gatta.core.data.datastore.SettingsDataStore
import io.gatta.core.data.model.PcControlSettings
import kotlinx.coroutines.flow.Flow

internal object PcControlRepository {

    fun settingsFlow(): Flow<PcControlSettings> = SettingsDataStore.pcControlSettingsFlow()

    suspend fun settings(): PcControlSettings = SettingsDataStore.pcControlSettings()

    suspend fun save(settings: PcControlSettings) = SettingsDataStore.setPcControlSettings(settings)

    /**
     * 校验配置。返回 null 表示可用，否则返回给用户看的原因。
     *
     * **只放行 http/https**，且不接受内嵌认证、查询串、片段。
     * 明文 http 允许——电脑端脚本没有证书，这与本地 TTS 同样的取舍。
     */
    fun validate(settings: PcControlSettings): String? {
        val url = settings.normalizedBaseUrl()
        if (url.isEmpty()) return "请填写电脑端地址，例如 http://192.168.1.10:8765"
        if (!url.startsWith("http://") && !url.startsWith("https://")) {
            return "地址必须以 http:// 或 https:// 开头"
        }
        val rest = url.substringAfter("://")
        if (rest.contains('@')) return "地址里不要嵌入用户名或密码"
        if (rest.contains('?')) return "地址里不要带查询参数"
        if (rest.contains('#')) return "地址里不要带片段"
        if (rest.substringBefore('/').isEmpty()) return "地址缺少主机名"
        val hostPort = rest.substringBefore('/')
        val host = if (hostPort.startsWith("[")) {
            hostPort.substringAfter('[').substringBefore(']')
        } else {
            hostPort.substringBefore(':')
        }
        if (!url.startsWith("https://") && !isPrivateHost(host)) {
            return "明文 http 只允许本机或局域网地址（如 192.168.x.x）；公网地址请用 https"
        }
        if (settings.timeoutSeconds !in PcControlSettings.MIN_TIMEOUT_SECONDS..PcControlSettings.MAX_TIMEOUT_SECONDS) {
            return "超时须在 ${PcControlSettings.MIN_TIMEOUT_SECONDS}～${PcControlSettings.MAX_TIMEOUT_SECONDS} 秒之间"
        }
        return null
    }

    /** 明文 http 限定在本机/局域网：私有 IPv4 段、localhost、无点主机名或 .local 等。 */
    private fun isPrivateHost(host: String): Boolean {
        val h = host.trim().lowercase()
        if (h == "localhost" || h == "127.0.0.1" || h == "::1") return true
        val octets = h.split('.').mapNotNull { it.toIntOrNull() }
        if (octets.size == 4 && octets.all { it in 0..255 }) {
            return when {
                octets[0] == 10 -> true
                octets[0] == 127 -> true
                octets[0] == 192 && octets[1] == 168 -> true
                octets[0] == 172 && octets[1] in 16..31 -> true
                octets[0] == 169 && octets[1] == 254 -> true
                octets[0] == 100 && octets[1] in 64..127 -> true
                else -> false
            }
        }
        return !h.contains('.') || h.endsWith(".local") || h.endsWith(".lan") || h.endsWith(".home")
    }
}
