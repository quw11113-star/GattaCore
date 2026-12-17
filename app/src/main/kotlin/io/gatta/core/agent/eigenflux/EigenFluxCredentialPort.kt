package io.gatta.core.agent.eigenflux

import android.content.Context
import java.security.MessageDigest
import org.json.JSONObject

/**
 * EigenFlux 凭据的人工迁移通道。
 *
 * **要解决什么问题**：
 * 凭据只存在本机 DataStore 里。卸载、换机、刷机 → 私钥一起没 → 只能重新走一遍
 * 网页 onboarding。而 onboarding 需要一个真实邮箱，不是随时都能重来。
 *
 * **为什么不直接把文件拷来拷去**：
 * `[实测 2026-11-12]` 那正是我踩过的坑——手拼 protobuf 拼错层级，
 * App 读盘时抛 `CorruptionException` 当场闪退。
 * **这个文件只能由 DataStore 自己写。**
 * 所以这里只负责「把内容编码成一段文本」，落盘一律走 [EigenFluxCredentialStore.save]。
 *
 * **安全边界**：
 * 导出串里就是私钥 seed 本身。谁拿到串，谁就是这个身份。
 * 所以：
 * - 不写进任何自动备份（备份侧靠 `containsSecrets = true` 自动跳过）
 * - 不写日志、不进崩溃上报
 * - 界面上必须给出明确警告，且默认打码
 */
internal object EigenFluxCredentialPort {

    /** 导出串前缀。用它能一眼认出这是凭据而不是别的 base64。 */
    private const val PREFIX = "EFCRED1."

    sealed interface Exported {
        data class Ok(val text: String, val fingerprint: String, val agentId: String) : Exported
        data class Failure(val code: String, val message: String) : Exported
    }

    sealed interface Imported {
        data class Ok(val credentials: EigenFluxCredentials) : Imported
        data class Failure(val code: String, val message: String) : Imported
    }

    /** 公钥指纹：`sha256(公钥)` 的 base64url 前 43 字符，与服务器返回的 key_fingerprint 同源。 */
    fun fingerprint(seed: ByteArray): String {
        val pub = EigenFluxCrypto.publicKeyEncoded(seed)
        val digest = MessageDigest.getInstance("SHA-256").digest(pub)
        return EigenFluxCrypto.base64Url(digest)
    }

    /**
     * 把当前凭据编成一段可复制的文本。
     *
     * 只带迁移必需的东西：seed + 令牌 + 身份标识。
     * **不带**任何与这台设备绑定的东西（设备名、路径），这样换机后不会带偏。
     */
    suspend fun export(context: Context): Exported {
        val credentials = EigenFluxCredentialStore.load(context)
        if (!credentials.isConfigured) {
            return Exported.Failure("EF_NOT_CONFIGURED", "还没有凭据可以导出")
        }
        val payload = JSONObject()
            .put("v", 1)
            .put("seed", EigenFluxCrypto.base64Url(credentials.seed))
            .put("agent_id", credentials.agentId)
            .put("principal_id", credentials.principalId)
            .put("access_token", credentials.accessToken)
            .put("refresh_token", credentials.refreshToken)
            .put("expires_at", credentials.expiresAt)
            .put("scopes", org.json.JSONArray(credentials.scopes))
            .put("eigenflux_id", credentials.eigenfluxId)
            .put("short_id", credentials.shortId)
            .toString()
        val encoded = EigenFluxCrypto.base64Url(payload.toByteArray(Charsets.UTF_8))
        return Exported.Ok(
            text = PREFIX + encoded,
            fingerprint = fingerprint(credentials.seed),
            agentId = credentials.agentId,
        )
    }

    /**
     * 从一段文本恢复凭据。
     *
     * **校验顺序**：前缀 → base64 → JSON 结构 → seed 长度 → 公钥可导出。
     * 任何一步不过就整体拒绝，**不做部分接受**——宁可明确失败，
     * 也不能写进去一份半坏的东西让 App 之后某次读盘才炸。
     */
    suspend fun import(context: Context, raw: String): Imported {
        val text = raw.trim()
        if (text.isEmpty()) return Imported.Failure("EF_IMPORT_EMPTY", "导入串是空的")
        if (!text.startsWith(PREFIX)) {
            return Imported.Failure("EF_IMPORT_PREFIX", "格式不对：应当以 $PREFIX 开头")
        }
        val body = text.removePrefix(PREFIX).filterNot { it.isWhitespace() }
        val decoded = runCatching { EigenFluxCrypto.base64UrlDecode(body) }.getOrNull()
            ?: return Imported.Failure("EF_IMPORT_BASE64", "base64 解不开，可能复制时漏了字符")
        val obj = runCatching { JSONObject(decoded.toString(Charsets.UTF_8)) }.getOrNull()
            ?: return Imported.Failure("EF_IMPORT_JSON", "内容不是合法 JSON")

        val seed = runCatching { EigenFluxCrypto.base64UrlDecode(obj.optString("seed")) }.getOrNull()
            ?: return Imported.Failure("EF_IMPORT_SEED", "seed 缺失或编码不对")
        if (seed.size != 32) {
            return Imported.Failure("EF_IMPORT_SEED", "seed 长度应为 32 字节，实际 ${seed.size}")
        }
        val agentId = obj.optString("agent_id")
        val refreshToken = obj.optString("refresh_token")
        if (agentId.isEmpty() || refreshToken.isEmpty()) {
            return Imported.Failure("EF_IMPORT_FIELDS", "缺少 agent_id 或 refresh_token")
        }
        // 真验一下这把 seed 能不能导出公钥；不能就说明 seed 是坏的
        val pubOk = runCatching { EigenFluxCrypto.publicKeyEncoded(seed) }.getOrNull()
        if (pubOk == null || pubOk.size != 32) {
            return Imported.Failure("EF_IMPORT_SEED", "这把 seed 导不出公钥，是坏的")
        }

        val scopes = obj.optJSONArray("scopes")?.let { arr ->
            buildList { for (i in 0 until arr.length()) add(arr.optString(i)) }
        }.orEmpty()

        val credentials = EigenFluxCredentials(
            seed = seed,
            agentId = agentId,
            principalId = obj.optString("principal_id"),
            accessToken = obj.optString("access_token"),
            refreshToken = refreshToken,
            expiresAt = obj.optLong("expires_at"),
            scopes = scopes,
            eigenfluxId = obj.optString("eigenflux_id"),
            shortId = obj.optString("short_id"),
        )
        // **落盘走 DataStore**，绝不手写 preferences_pb。
        EigenFluxCredentialStore.save(context, credentials)
        return Imported.Ok(credentials)
    }
}
