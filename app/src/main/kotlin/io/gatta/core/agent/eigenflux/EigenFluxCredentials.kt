package io.gatta.core.agent.eigenflux

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import java.io.IOException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import org.json.JSONObject

/**
 * EigenFlux 凭据。
 *
 * **为什么单独一个 DataStore 文件**：这里存的是私钥 seed 和刷新令牌，
 * 和界面设置（字号、配色）混在同一个 preferences 里，备份导出时容易一起漏出去。
 * 单独一个 `eigenflux_credentials` 文件，备份/清除界限清楚。
 *
 * **明文落盘的取舍**：Keystore 只能保护「不可导出的密钥」，
 * 而这里必须取出 seed 参与签名，所以退而求其次——
 * 依赖 Android 应用沙箱（`/data/data/io.gatta.core/`）本身不可读。
 * 与 [io.gatta.core.data.model.McpServerSetting] 的令牌同等对待。
 */
internal data class EigenFluxCredentials(
    val seed: ByteArray = ByteArray(0),
    val agentId: String = "",
    val principalId: String = "",
    val accessToken: String = "",
    val refreshToken: String = "",
    val expiresAt: Long = 0L,
    val scopes: List<String> = emptyList(),
    val eigenfluxId: String = "",
    val shortId: String = "",
) {
    val isConfigured: Boolean get() = seed.isNotEmpty() && refreshToken.isNotEmpty()

    /** 提前 60 秒算过期，避免「刚好在第 900 秒发出去」这种边界失手。 */
    fun isAccessTokenFresh(nowMillis: Long = System.currentTimeMillis()): Boolean =
        accessToken.isNotEmpty() && expiresAt - 60_000L > nowMillis

    fun toJson(): String = JSONObject()
        .put("v", 1)
        .put("seed", EigenFluxCrypto.base64Url(seed))
        .put("agent_id", agentId)
        .put("principal_id", principalId)
        .put("access_token", accessToken)
        .put("refresh_token", refreshToken)
        .put("expires_at", expiresAt)
        .put("scopes", org.json.JSONArray(scopes))
        .put("eigenflux_id", eigenfluxId)
        .put("short_id", shortId)
        .toString()

    companion object {
        val EMPTY = EigenFluxCredentials()

        fun fromJson(raw: String): EigenFluxCredentials {
            val obj = JSONObject(raw)
            val scopes = obj.optJSONArray("scopes")?.let { arr ->
                buildList { for (i in 0 until arr.length()) add(arr.optString(i)) }
            }.orEmpty()
            return EigenFluxCredentials(
                seed = runCatching { EigenFluxCrypto.base64UrlDecode(obj.optString("seed")) }
                    .getOrDefault(ByteArray(0)),
                agentId = obj.optString("agent_id"),
                principalId = obj.optString("principal_id"),
                accessToken = obj.optString("access_token"),
                refreshToken = obj.optString("refresh_token"),
                expiresAt = obj.optLong("expires_at"),
                scopes = scopes,
                eigenfluxId = obj.optString("eigenflux_id"),
                shortId = obj.optString("short_id"),
            )
        }

        /** 覆盖 equals：data class 的 ByteArray 比较是引用比较，会误判。 */
        fun same(a: EigenFluxCredentials, b: EigenFluxCredentials): Boolean =
            a.seed.contentEquals(b.seed) && a.agentId == b.agentId &&
                a.accessToken == b.accessToken && a.refreshToken == b.refreshToken &&
                a.expiresAt == b.expiresAt
    }
}

private val Context.eigenFluxDataStore by preferencesDataStore(name = "eigenflux_credentials")

internal object EigenFluxCredentialStore {

    private val KEY = stringPreferencesKey("credentials_v1")

    fun flow(context: Context): Flow<EigenFluxCredentials> =
        context.applicationContext.eigenFluxDataStore.data
            .catch { cause -> if (cause is IOException) emit(emptyPreferences()) else throw cause }
            .map { prefs ->
                prefs[KEY]?.let { raw -> runCatching { EigenFluxCredentials.fromJson(raw) }.getOrNull() }
                    ?: EigenFluxCredentials.EMPTY
            }

    suspend fun load(context: Context): EigenFluxCredentials = flow(context).first()

    suspend fun save(context: Context, credentials: EigenFluxCredentials) {
        context.applicationContext.eigenFluxDataStore.edit { it[KEY] = credentials.toJson() }
    }

    suspend fun clear(context: Context) {
        context.applicationContext.eigenFluxDataStore.edit { it.remove(KEY) }
    }
}
