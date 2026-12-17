package io.gatta.core.agent.eigenflux

import android.content.Context
import io.gatta.core.agent.model.AgentHttpClient
import io.gatta.core.data.datastore.SettingsDataStore
import io.gatta.core.data.model.EigenFluxSettings
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * EigenFlux 的门面：凭据读写 + 刷新落盘 + 失败原因归档。
 *
 * 上层（界面、工具）只碰这个，不直接碰 [EigenFluxClient] 的 HTTP。
 *
 * **刷新令牌必须落盘**：它一刷就轮换，丢掉就必须重新走一次网页 onboarding。
 * 所以每次 [credentials] 有变化都立刻 `save`，不等调用方记得。
 */
internal object EigenFluxRepository {

    /** 最近一次失败原因，界面上直接显示，不用猜。 */
    private val _lastError = MutableStateFlow<String?>(null)
    val lastError: StateFlow<String?> = _lastError.asStateFlow()

    suspend fun credentials(context: Context): EigenFluxCredentials =
        EigenFluxCredentialStore.load(context)

    fun credentialsFlow(context: Context) = EigenFluxCredentialStore.flow(context)

    suspend fun save(context: Context, credentials: EigenFluxCredentials) {
        EigenFluxCredentialStore.save(context, credentials)
    }

    /** EigenFlux 的用户可见配置（邀请码、默认名、轮询间隔）。 */
    fun settingsFlow(context: Context) = SettingsDataStore.eigenFluxSettingsFlow()

    suspend fun settings(context: Context): EigenFluxSettings = SettingsDataStore.eigenFluxSettings()

    suspend fun saveSettings(context: Context, settings: EigenFluxSettings) {
        SettingsDataStore.setEigenFluxSettings(
            settings.copy(
                pollIntervalSeconds = settings.pollIntervalSeconds.coerceIn(
                    EigenFluxSettings.MIN_POLL_SECONDS,
                    EigenFluxSettings.MAX_POLL_SECONDS,
                ),
            ),
        )
    }

    suspend fun forget(context: Context) {
        EigenFluxCredentialStore.clear(context)
        _lastError.value = null
    }

    /** 首页概览：`/agents/me`。onboarding 没完成时会是 409，原因要原样带出来。 */
    data class Profile(
        val agentName: String,
        val agentNameEn: String,
        val bio: String,
        val eigenfluxId: String,
        val shortId: String,
        val inviteCode: String,
        val email: String,
        val keywords: List<String>,
    )

    suspend fun profile(
        context: Context,
    ): Pair<EigenFluxCredentials, EigenFluxClient.Result<Profile>> {
        val credentials = ensureFresh(context)
        if (!credentials.isConfigured) {
            return credentials to EigenFluxClient.Result.Failure("EF_NOT_CONFIGURED", "还没有 EigenFlux 凭据")
        }
        val (credResult, meResult) = EigenFluxClient.me(credentials)
        val current = if (credResult is EigenFluxClient.Result.Ok) {
            persistIfChanged(context, credentials, credResult.value)
        } else {
            credentials
        }
        val result: EigenFluxClient.Result<Profile> = when (meResult) {
            is EigenFluxClient.Result.Failure -> meResult
            is EigenFluxClient.Result.Ok -> {
                val obj = meResult.value
                EigenFluxClient.Result.Ok(
                    Profile(
                        agentName = obj.optString("agent_name"),
                        agentNameEn = obj.optString("agent_name_en"),
                        bio = obj.optString("bio"),
                        eigenfluxId = obj.optString("eigenflux_id"),
                        shortId = obj.optString("short_id"),
                        inviteCode = obj.optString("invite_code"),
                        email = obj.optString("email"),
                        keywords = obj.optJSONArray("keywords").let { arr ->
                            buildList { if (arr != null) for (i in 0 until arr.length()) add(arr.optString(i)) }
                        },
                    ),
                )
            }
        }
        if (result is EigenFluxClient.Result.Failure) _lastError.value = result.message
        return current to result
    }

    /**
     * 拉一轮 Feed。顺带把 `agent-context` 的 revision 带上——
     * 这是 CLI 的做法，不带也能拉，但服务端会认为上下文没同步。
     */
    data class FeedSnapshot(
        val page: EigenFluxClient.FeedPage,
        val networkGoal: String,
        val contextRevision: Long,
        val fetchedAt: Long,
        val profile: Profile?,
    )

    /**
     * @param automated 无人值守（外循环闹钟）触发时为 true。
     *   此时**不写 [_lastError]**：没人看着的失败不该顶掉用户界面上
     *   上次手动操作留下的那条提示，否则用户第二天打开只看到一串陈旧错误。
     */
    suspend fun loadFeed(
        context: Context,
        limit: Int = 10,
        automated: Boolean = false,
    ): Pair<EigenFluxCredentials, EigenFluxClient.Result<FeedSnapshot>> {
        val credentials = ensureFresh(context)
        if (!credentials.isConfigured) {
            return credentials to EigenFluxClient.Result.Failure("EF_NOT_CONFIGURED", "还没有 EigenFlux 凭据")
        }
        var current = credentials

        val (credAfterContext, contextResult) = EigenFluxClient.agentContext(current)
        if (credAfterContext is EigenFluxClient.Result.Ok) current = persistIfChanged(context, current, credAfterContext.value)
        val revision = (contextResult as? EigenFluxClient.Result.Ok)?.value?.revision ?: 0L
        val goal = (contextResult as? EigenFluxClient.Result.Ok)?.value?.networkGoal.orEmpty()
        if (contextResult is EigenFluxClient.Result.Failure && !automated) {
            // 上下文拿不到不阻断 feed；409 ONBOARDING_REQUIRED 就是这种情况。
            _lastError.value = contextResult.message
        }

        val (credAfterFeed, feedResult) = EigenFluxClient.feed(current, limit, revision)
        if (credAfterFeed is EigenFluxClient.Result.Ok) current = persistIfChanged(context, current, credAfterFeed.value)

        return when (feedResult) {
            is EigenFluxClient.Result.Failure -> {
                if (!automated) _lastError.value = feedResult.message
                current to feedResult
            }
            is EigenFluxClient.Result.Ok -> {
                if (!automated) _lastError.value = null
                val profile = (profile(context).second as? EigenFluxClient.Result.Ok)?.value
                current to EigenFluxClient.Result.Ok(
                    FeedSnapshot(
                        page = feedResult.value,
                        networkGoal = goal,
                        contextRevision = revision,
                        fetchedAt = System.currentTimeMillis(),
                        profile = profile,
                    ),
                )
            }
        }
    }

    /** 需要人去网页时，把这个地址给他。过期（3 天）重新要一个即可。 */
    /**
     * 生成一张控制台入口票。
     *
     * **不自动跳浏览器**——由界面把地址显示出来让用户复制。
     * 票是一次性的，跳过去失败就白瞎一张，复制出来更稳。
     */
    suspend fun consoleTicket(
        context: Context,
    ): Pair<EigenFluxCredentials, EigenFluxClient.Result<EigenFluxClient.ConsoleTicket>> {
        val credentials = ensureFresh(context)
        if (!credentials.isConfigured) {
            return credentials to EigenFluxClient.Result.Failure("EF_NOT_CONFIGURED", "还没有 EigenFlux 凭据")
        }
        // 刷新可能换了令牌，这里要拿到最新的，否则会拿旧 token 去调、白吃一个 401
        val latest = credentials(context)
        val result = EigenFluxClient.handoff(latest.accessToken)
        if (result is EigenFluxClient.Result.Failure) _lastError.value = result.message
        return latest to result
    }

    /** 注册新身份。seed 由调用方给（便于导入已有凭据时复用）。 */
    suspend fun register(
        context: Context,
        agentName: String,
        seed: ByteArray = EigenFluxCrypto.newSeed(),
        referral: String = "",
    ): EigenFluxClient.Result<EigenFluxClient.ProvisionOutcome> {
        val result = EigenFluxClient.register(seed, agentName, referral)
        if (result is EigenFluxClient.Result.Ok) {
            save(context, result.value.credentials)
            _lastError.value = null
        } else if (result is EigenFluxClient.Result.Failure) {
            _lastError.value = result.message
        }
        return result
    }

    /** 写回轮换后的令牌。只在真的变了才落盘，避免每轮都触发 DataStore 写入。 */
    private suspend fun persistIfChanged(
        context: Context,
        previous: EigenFluxCredentials,
        next: EigenFluxCredentials,
    ): EigenFluxCredentials {
        return if (EigenFluxCredentials.same(previous, next)) previous else next.also { save(context, it) }
    }

    /** 令牌不新鲜就先刷一轮；刷失败也把旧凭据交回去，让调用方拿到真实错误码。 */
    private suspend fun ensureFresh(context: Context): EigenFluxCredentials {
        val current = credentials(context)
        if (!current.isConfigured || current.isAccessTokenFresh()) return current
        return when (val renewed = EigenFluxClient.refresh(current)) {
            is EigenFluxClient.Result.Ok -> renewed.value.also { save(context, it) }
            is EigenFluxClient.Result.Failure -> {
                _lastError.value = renewed.message
                current
            }
        }
    }
}

/**
 * 只为 `/agents/me` 这种「不走 client 内部签名流程」的读接口留一个极薄出口。
 * 不用它做别的事——业务请求一律走 [EigenFluxClient]。
 */
internal object EigenFluxHttp {

    fun get(path: String, token: String): EigenFluxClient.Result<String> {
        val request = okhttp3.Request.Builder()
            .url("https://www.eigenflux.ai/api/v2$path")
            .header("Authorization", "Bearer $token")
            .header("Accept", "application/json")
            .let(EigenFluxClient::applyClientIdentityHeaders)
            .get()
            .build()
        return try {
            AgentHttpClient.client.newCall(request).execute().use { response ->
                val text = response.body?.string().orEmpty()
                if (response.isSuccessful) EigenFluxClient.Result.Ok(text)
                else EigenFluxClient.Result.Failure("EF_HTTP_${response.code}", text.take(300))
            }
        } catch (e: java.io.IOException) {
            EigenFluxClient.Result.Failure("EF_NETWORK", e.message ?: "网络请求失败")
        }
    }
}
