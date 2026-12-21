package io.gatta.core.agent.model

import io.gatta.core.agent.runtime.AgentEvent
import io.gatta.core.agent.runtime.AgentRunController
import io.gatta.core.agent.memory.AgentMemoryContext
import io.gatta.core.agent.prompt.PromptPreprocessChain
import io.gatta.core.agent.skill.SkillContext
import io.gatta.core.agent.roleplay.RoleplayRunContext
import io.gatta.core.config.Prefs
import io.gatta.core.agent.tool.AgentToolCapabilities
import io.gatta.core.agent.tool.AgentToolRequirements
import io.gatta.core.data.model.AnthropicProviderSetting
import io.gatta.core.data.model.CustomBody
import io.gatta.core.data.model.CustomHeader
import io.gatta.core.data.model.OpenAiEndpointMode
import io.gatta.core.data.model.ModelReasoningCapabilities
import io.gatta.core.data.model.ProviderAuthModes
import io.gatta.core.data.model.ProviderTypes
import io.gatta.core.data.model.ReasoningEffort
import io.gatta.core.data.provider.BuiltinProviders
import io.gatta.core.data.provider.GeminiModelCapabilities
import io.gatta.core.data.provider.ProviderSourceRegistry
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import io.gatta.core.agent.terminal.TerminalExecutionContext
import org.json.JSONArray
import org.json.JSONObject
import io.gatta.core.agent.tool.AgentToolCatalog
import io.gatta.core.agent.tool.AgentToolGroupRouter

internal object AgentModelClient {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = false
    }
    private val traceFormatter = AgentTraceFormatter()

    fun loadConfig(): ModelConfig {
        val runtimeJson = Prefs.getString(Prefs.Keys.AGENT_RUNTIME_CONFIG_JSON)
        if (runtimeJson.isNotBlank()) {
            runCatching {
                json.decodeFromString<ModelConfig>(runtimeJson)
            }.getOrNull()?.let { runtime ->
                val thinkingAllowed = Prefs.isEnabled(Prefs.Keys.AGENT_THINKING_ENABLED)
                val effort = if (thinkingAllowed) {
                    runtime.effectiveReasoningEffort
                } else {
                    ReasoningEffort.OFF
                }
                return runtime.copy(
                    terminalTools = Prefs.isEnabled(Prefs.Keys.AGENT_TERMINAL_TOOLS),
                    browserTools = Prefs.isEnabled(Prefs.Keys.AGENT_BROWSER_TOOLS),
                    deviceDirectTools = Prefs.isEnabled(Prefs.Keys.AGENT_DEVICE_DIRECT_TOOLS),
                    deviceSensitiveReadTools =
                        Prefs.isEnabled(Prefs.Keys.AGENT_DEVICE_SENSITIVE_READ_TOOLS),
                    deviceSensitiveActionTools =
                        Prefs.isEnabled(Prefs.Keys.AGENT_DEVICE_SENSITIVE_ACTION_TOOLS),
                    thinkingEnabled = effort.enablesReasoning,
                    reasoningEffort = effort,
                    autoCompactionEnabled = Prefs.isEnabled(Prefs.Keys.AGENT_AUTO_COMPACTION_ENABLED),
                    maxCompletedToolBatches = Prefs.maxCompletedToolBatches(),
                    toolResultPagingCap = Prefs.toolResultPagingCap(),
                    subagentTools = Prefs.isEnabled(Prefs.Keys.AGENT_SUBAGENT_ENABLED),
                )
            }
        }
        return ModelConfig(
            providerId = "builtin-openai",
            providerName = "OpenAI",
            providerType = ProviderTypes.OPENAI_COMPATIBLE,
            providerSourceType = ProviderSourceRegistry.resolve(
                providerId = "builtin-openai",
                baseUrl = "https://api.openai.com/v1",
                providerType = ProviderTypes.OPENAI_COMPATIBLE,
            ),
            baseUrl = "https://api.openai.com/v1",
            apiKey = "",
            model = "gpt-5.5",
            modelDisplayName = "GPT-5.5",
            systemPrompt = BuiltinProviders.DEFAULT_SYSTEM_PROMPT,
            autoCompactionEnabled = Prefs.isEnabled(Prefs.Keys.AGENT_AUTO_COMPACTION_ENABLED),
            maxCompletedToolBatches = Prefs.maxCompletedToolBatches(),
            toolResultPagingCap = Prefs.toolResultPagingCap(),
            subagentTools = Prefs.isEnabled(Prefs.Keys.AGENT_SUBAGENT_ENABLED),
            terminalTools = Prefs.isEnabled(Prefs.Keys.AGENT_TERMINAL_TOOLS),
            browserTools = Prefs.isEnabled(Prefs.Keys.AGENT_BROWSER_TOOLS),
            deviceDirectTools = Prefs.isEnabled(Prefs.Keys.AGENT_DEVICE_DIRECT_TOOLS),
            deviceSensitiveReadTools =
                Prefs.isEnabled(Prefs.Keys.AGENT_DEVICE_SENSITIVE_READ_TOOLS),
            deviceSensitiveActionTools =
                Prefs.isEnabled(Prefs.Keys.AGENT_DEVICE_SENSITIVE_ACTION_TOOLS),
            thinkingEnabled = Prefs.isEnabled(Prefs.Keys.AGENT_THINKING_ENABLED),
            reasoningEffort = ReasoningEffort.fromLegacy(
                Prefs.isEnabled(Prefs.Keys.AGENT_THINKING_ENABLED)
            ),
        )
    }

    fun complete(
        config: ModelConfig,
        prompt: String,
        toolExecutor: ToolExecutor,
        images: List<ModelImage> = emptyList(),
        history: List<ConversationMessage> = emptyList(),
        provider: AgentProviderClient = ProviderClientFactory.getClient(config),
        runController: AgentRunController = AgentRunController(),
        skillContext: SkillContext = SkillContext.EMPTY,
        memoryContext: AgentMemoryContext = AgentMemoryContext.DISABLED,
        additionalTools: JSONArray = JSONArray(),
        executionContext: TerminalExecutionContext? = null,
        capabilitiesProvider: () -> AgentToolCapabilities = { AgentToolCapabilities(rootAvailable = false) },
        sessionId: String = java.util.UUID.randomUUID().toString(),
        compactOnly: Boolean = false,
        operationId: String = sessionId,
        initialUserMessageId: String = "user-$operationId",
        initialSupplementIndex: Int = 0,
        inputPreprocess: PromptPreprocessChain = PromptPreprocessChain.EMPTY,
        roleplayContext: RoleplayRunContext? = null,
        rewriteReply: Boolean = false,
        assistantScreenContext: String = "",
        toolFilter: ((JSONArray) -> JSONArray)? = null,
        onContextSnapshot: (AgentContextSnapshot) -> Unit = {},
        onTranscript: (List<ConversationMessage>) -> Unit = {},
        onTaskStage: (AgentTaskStage) -> Unit = {},
        handoffCapture: io.gatta.core.agent.handoff.SessionHandoffCapture? = null,
        healthMonitor: ContextHealthMonitor? = null,
        initialLane: ExecutionLane = ExecutionLane.STANDARD,
        onEvent: (AgentEvent) -> Unit = {}
    ): ModelResponse.Text {
        config.validate()
        val initialCapabilities = capabilitiesProvider()
        val messages = AgentPromptBuilder.buildInitialMessages(
            config,
            prompt,
            images,
            history,
            skillContext,
            memoryContext,
            rootAvailable = initialCapabilities.rootAvailable,
            roleplayContext = roleplayContext,
            executionContext = executionContext,
            // 改写回复只是重写措辞，不该带上一轮注入的时间等上下文。
            inputPreprocess = if (rewriteReply || config.limitedTools) PromptPreprocessChain.EMPTY else inputPreprocess,
        )
        if (rewriteReply) {
            messages.put(messages.length() - 1, AgentConversationCodec.userTextMessage(
                "请只改写下面这条角色回复，保持已有事实与实际工具结果，以当前角色设定改善表达。" +
                    "这不是重新执行任务；不得调用任何工具、重读设备、更新记忆或编造缺失证据。只输出替代正文。\n" +
                    "<reply_to_rewrite>\n$prompt\n</reply_to_rewrite>",
            ))
        } else if (!compactOnly) {
            messages.getJSONObject(messages.length() - 1).put("_gatta_message_id", initialUserMessageId)
            AssistantScreenContextProjection.attach(messages.getJSONObject(messages.length() - 1), assistantScreenContext)
        }
        if (!compactOnly && config.providerType == ProviderTypes.GEMINI) {
            GeminiEphemeralState.markRunStart(messages.getJSONObject(messages.length() - 1))
        }
        if (compactOnly) messages.remove(messages.length() - 1)
        val transcript = JSONArray()
        // 旧 history 中的无效消息可能在组装时被跳过，系统边界不能由 history 条数倒推。
        val systemCount = AgentPromptBuilder.buildSystemMessages(
            config, skillContext, memoryContext, initialCapabilities.rootAvailable, roleplayContext, executionContext,
        ).length()
        // 目录层状态：本任务内已解锁的工具分组，只增不解，随 run 结束一起丢弃。
        val unlockedToolGroups: MutableSet<String> =
            java.util.Collections.synchronizedSet(LinkedHashSet<String>())
        /** 自动解锁前先核对这一组对应的开关是否真的启用：目录里可见不等于用户允许执行。 */
        fun slotAllowedForUnlock(
            slot: io.gatta.core.agent.tool.ToolCatalogSlot,
            config: ModelConfig,
        ): Boolean = when (slot) {
            io.gatta.core.agent.tool.ToolCatalogSlot.TERMINAL -> config.terminalTools
            io.gatta.core.agent.tool.ToolCatalogSlot.BROWSER -> config.browserTools
            io.gatta.core.agent.tool.ToolCatalogSlot.DEVICE -> config.deviceDirectTools
            io.gatta.core.agent.tool.ToolCatalogSlot.PC -> Prefs.isEnabled(Prefs.Keys.AGENT_PC_CONTROL_TOOLS)
            io.gatta.core.agent.tool.ToolCatalogSlot.EIGENFLUX -> Prefs.isEnabled(Prefs.Keys.AGENT_EIGENFLUX_TOOLS)
            io.gatta.core.agent.tool.ToolCatalogSlot.ONION -> Prefs.isEnabled(Prefs.Keys.AGENT_ONION_TOOLS)
            else -> true
        }

        fun toolsFor(capabilities: AgentToolCapabilities): JSONArray {
            if (rewriteReply) return JSONArray()
            val tools = AgentToolCatalog.build(
                terminalTools = config.terminalTools,
                browserTools = config.browserTools,
                deviceDirectTools = config.deviceDirectTools,
                deviceSensitiveReadTools = config.deviceSensitiveReadTools,
                deviceSensitiveActionTools = config.deviceSensitiveActionTools,
                skillGitHubDiscovery = true,
                skillGitHubInstall = true,
                memoryTools = memoryContext.enabled,
                memoryWritable = roleplayContext == null,
                capabilities = capabilities,
                localWebSearch = !config.usesHostedWebSearch,
                pcTools = Prefs.isEnabled(Prefs.Keys.AGENT_PC_CONTROL_TOOLS),
                eigenFluxTools = Prefs.isEnabled(Prefs.Keys.AGENT_EIGENFLUX_TOOLS),
                // 中转工具只在本机装过中转组件时出现；配置项默认关闭，装完由开关或路由层带出。
                onionTools = Prefs.isEnabled(Prefs.Keys.AGENT_ONION_TOOLS),
                routerMode = Prefs.isEnabled(Prefs.Keys.AGENT_TOOL_ROUTING),
                unlockedGroups = unlockedToolGroups.toSet(),
            )
            for (index in 0 until additionalTools.length()) {
                tools.put(additionalTools.opt(index))
            }
            val filtered = toolFilter?.invoke(tools) ?: tools
            if (!config.limitedTools) return filtered
            android.util.Log.d("Gatta", "limited_tools: tools = 0 (一个都不下发)")
            // 小模型模式：一个工具都不下发。
            // 连 terminal 的 schema 对小模型都嫌重，先让它纯靠自然语言跑，
            // 需要动手时再由外部把命令结果贴给它。
            return JSONArray()
        }
        val tools = toolsFor(initialCapabilities)
        onEvent(
            AgentEvent.RunStarted(
                initialImages = images.size,
                initialImageBytes = images.sumOf { it.bytes },
                toolCount = tools.length(),
                terminalTools = config.terminalTools
            )
        )
        // 工具目录与系统提示都是请求前缀，按轮重算会让一次瞬时状态抖动废掉整段缓存。
        // Root 授权真正变化时整体重建；其余能力只增不减：短暂不可用的工具仍保留，执行时自行报告错误码。
        var promptRootAvailable = initialCapabilities.rootAvailable
        var publishedTools = tools
        var cachedCapabilities = initialCapabilities
        var cachedUnlocked = unlockedToolGroups.toSet()
        var cachedRouterMode = Prefs.isEnabled(Prefs.Keys.AGENT_TOOL_ROUTING)
        var cachedFlags = Triple(
            Prefs.isEnabled(Prefs.Keys.AGENT_PC_CONTROL_TOOLS),
            Prefs.isEnabled(Prefs.Keys.AGENT_EIGENFLUX_TOOLS),
            Prefs.isEnabled(Prefs.Keys.AGENT_ONION_TOOLS),
        )
        fun toolsForRound(): JSONArray {
            val capabilities = capabilitiesProvider()
            val unlocked = unlockedToolGroups.toSet()
            val routerMode = Prefs.isEnabled(Prefs.Keys.AGENT_TOOL_ROUTING)
            val flags = Triple(
                Prefs.isEnabled(Prefs.Keys.AGENT_PC_CONTROL_TOOLS),
                Prefs.isEnabled(Prefs.Keys.AGENT_EIGENFLUX_TOOLS),
                Prefs.isEnabled(Prefs.Keys.AGENT_ONION_TOOLS),
            )
            if (capabilities.rootAvailable != promptRootAvailable) {
                val systemMessages = AgentPromptBuilder.buildSystemMessages(
                    config, skillContext, memoryContext, capabilities.rootAvailable, roleplayContext, executionContext,
                )
                for (index in 0 until systemMessages.length()) {
                    messages.put(index, systemMessages.getJSONObject(index))
                }
                promptRootAvailable = capabilities.rootAvailable
                publishedTools = toolsFor(capabilities)
                cachedCapabilities = capabilities
                cachedUnlocked = unlocked
                cachedRouterMode = routerMode
                cachedFlags = flags
                return publishedTools
            }
            if (capabilities == cachedCapabilities &&
                unlocked == cachedUnlocked &&
                routerMode == cachedRouterMode &&
                flags == cachedFlags
            ) {
                return publishedTools
            }
            val published = toolNames(publishedTools)
            val added = toolsFor(capabilities).let { fresh ->
                (0 until fresh.length()).map(fresh::getJSONObject).filter { toolName(it) !in published }
            }
            if (added.isNotEmpty()) {
                publishedTools = JSONArray(publishedTools.toString()).also { merged -> added.forEach(merged::put) }
            }
            cachedCapabilities = capabilities
            cachedUnlocked = unlocked
            cachedRouterMode = routerMode
            cachedFlags = flags
            return publishedTools
        }
        val loop = AgentLoop(
            transcript = transcript,
            systemCount = systemCount,
            operationId = operationId,
            onContextSnapshot = if (rewriteReply) ({ _ -> }) else onContextSnapshot,
            onTranscript = onTranscript,
            onTaskStage = onTaskStage,
            sessionId = sessionId,
            config = config,
            messages = messages,
            tools = tools,
            provider = provider,
            // 目录在运行内只增不减，可见不再等于可用：执行前用同一规则复核，
            // 中途失去的能力返回与目录过滤一致的错误码，而不是让底层接口给出含糊的失败。
            prepareToolCall = io.gatta.core.hook.HookToolBridge::beforeExecution,
            toolExecutor = AgentModelClient.ToolExecutor { hookedCall ->
                val hookedArguments =
                    runCatching { JSONObject(hookedCall.argumentsJson) }.getOrElse { JSONObject() }
                if (hookedCall.name == AgentToolGroupRouter.LIST_TOOL_GROUPS) {
                    return@ToolExecutor ToolResult(
                        JSONObject().put("ok", true)
                            .put("groups", AgentToolGroupRouter.catalogText { slot -> slotAllowedForUnlock(slot, config) })
                            .toString(),
                    )
                }
                if (hookedCall.name == AgentToolGroupRouter.USE_TOOL_GROUP) {
                    val requestedKeys = linkedSetOf<String>()
                    hookedArguments.optJSONArray("groups")?.let { arr ->
                        for (i in 0 until arr.length()) {
                            val key = arr.optString(i).trim()
                            if (key.isNotEmpty()) requestedKeys += key
                        }
                    }
                    val singleKey = hookedArguments.optString("group").trim()
                    if (singleKey.isNotEmpty()) requestedKeys += singleKey
                    if (requestedKeys.isEmpty()) {
                        return@ToolExecutor ToolResult(
                            JSONObject().put("ok", false).put("code", "INVALID_ARGUMENT")
                                .put("message", "请通过 group 或 groups 传入至少一个分组 key。")
                                .toString(),
                        )
                    }
                    val unknown = mutableListOf<String>()
                    val disabled = mutableListOf<String>()
                    val newlyUnlocked = mutableListOf<String>()
                    val alreadyUnlocked = mutableListOf<String>()
                    val resolvedGroups = mutableListOf<AgentToolGroupRouter.Group>()
                    for (key in requestedKeys) {
                        val group = AgentToolGroupRouter.groupOf(key)
                        if (group == null) {
                            unknown += key
                        } else if (!slotAllowedForUnlock(group.slot, config)) {
                            disabled += key
                        } else {
                            resolvedGroups += group
                            if (unlockedToolGroups.add(group.key)) newlyUnlocked += group.key
                            else alreadyUnlocked += group.key
                        }
                    }
                    if (newlyUnlocked.isEmpty() && alreadyUnlocked.isEmpty()) {
                        return@ToolExecutor ToolResult(
                            if (disabled.isNotEmpty() && unknown.isEmpty()) {
                                JSONObject().put("ok", false).put("code", "GROUP_DISABLED")
                                    .put("disabled", JSONArray(disabled))
                                    .put("message", "以下工具分组已在用户设置中关闭，无法解锁：${disabled.joinToString(", ")}")
                                    .toString()
                            } else {
                                JSONObject().put("ok", false).put("code", "UNKNOWN_GROUP")
                                    .put("unknown", JSONArray(unknown))
                                    .apply { if (disabled.isNotEmpty()) put("disabled", JSONArray(disabled)) }
                                    .put("message", "没有名为 ${unknown.joinToString(", ")} 的分组；先调用 list_tool_groups 查看可用 key。")
                                    .toString()
                            },
                        )
                    }
                    val response = JSONObject()
                        .put("ok", true)
                        .put("unlocked", JSONArray(newlyUnlocked))
                        .put("already_unlocked", JSONArray(alreadyUnlocked))
                    if (disabled.isNotEmpty()) response.put("disabled", JSONArray(disabled))
                    if (unknown.isNotEmpty()) response.put("unknown", JSONArray(unknown))
                    if (requestedKeys.size == 1 && resolvedGroups.size == 1) {
                        val only = resolvedGroups.single()
                        response.put("group", only.key)
                        response.put("title", only.title)
                        response.put("message", if (newlyUnlocked.isNotEmpty()) {
                            "已解锁「${only.title}」，本任务内该组工具直接可用。"
                        } else {
                            "「${only.title}」此前已解锁，直接调用即可。"
                        })
                    } else {
                        val summaryParts = mutableListOf<String>()
                        if (newlyUnlocked.isNotEmpty()) summaryParts += "已解锁：${newlyUnlocked.joinToString(", ")}"
                        if (alreadyUnlocked.isNotEmpty()) summaryParts += "此前已解锁：${alreadyUnlocked.joinToString(", ")}"
                        if (disabled.isNotEmpty()) summaryParts += "已关闭无法解锁：${disabled.joinToString(", ")}"
                        if (unknown.isNotEmpty()) summaryParts += "未知分组：${unknown.joinToString(", ")}"
                        response.put("message", summaryParts.joinToString("；"))
                    }
                    return@ToolExecutor ToolResult(response.toString())
                }
                val unavailable = AgentToolRequirements.find(hookedCall.name)
                    ?.let { capabilitiesProvider().unavailableCode(hookedCall.name, hookedArguments) }
                if (unavailable == null) {
                    toolExecutor.execute(hookedCall)
                } else if (unavailable == "ROOT_REQUIRED" || unavailable == "SHELL_REQUIRED") {
                    // 执行前的第二次判据。目录里在、参数把档位抬高的工具（写 /system 之类）走这里。
                    // 以前这里只回一个裸错误码，和投影层那边的 PRIVILEGE_INSUFFICIENT 又分成两套；
                    // 现在凡是档位不够，一律走同一份拒绝体。
                    ToolResult(
                        AgentToolRequirements.denialJson(
                            hookedCall.name,
                            hookedArguments,
                            io.gatta.core.agent.privilege.PrivilegeProfileStore.current,
                        ),
                    )
                } else {
                    ToolResult(
                        JSONObject().put("ok", false).put("code", unavailable)
                            .put("message", "该工具当前不可用（" + unavailable + "），本次未执行").toString(),
                    )
                }
            },
            runController = runController,
            traceFormatter = traceFormatter,
            onEvent = onEvent,
            purpose = if (rewriteReply) ProviderRequestPurpose.REPLY_REWRITE else ProviderRequestPurpose.CHAT,
            roleplayContext = roleplayContext,
            initialSupplementIndex = initialSupplementIndex,
            toolsForRound = ::toolsForRound,
            toolGroupUnlocker = { name ->
                if (!Prefs.isEnabled(Prefs.Keys.AGENT_TOOL_ROUTING)) {
                    false
                } else {
                    val slot = io.gatta.core.agent.tool.AgentToolRegistry.slotOf(name)
                    val key = slot?.let { io.gatta.core.agent.tool.AgentToolGroupRouter.keyOf(it) }
                    if (key != null && slotAllowedForUnlock(slot, config)) {
                        // 同一批次里第二次调用同组工具时 add 返回 false，但这条调用本身依然应该放行。
                        if (unlockedToolGroups.add(key)) {
                            android.util.Log.d("Gatta", "tool routing: auto-unlocked " + key + " for " + name)
                        }
                        true
                    } else {
                        false
                    }
                }
            },
            toolDenial = { name, arguments ->
                val profile = io.gatta.core.agent.privilege.PrivilegeProfileStore.current
                io.gatta.core.agent.tool.AgentToolRequirements.denialFor(name, arguments, profile)
                    ?: capabilitiesProvider().unavailableCode(name, arguments)?.let { code ->
                        JSONObject().put("ok", false).put("code", code)
                            .put("message", "该工具当前不可用（" + code + "），本次未执行").toString()
                    }
            },
            handoffCapture = handoffCapture,
            healthMonitor = healthMonitor,
            initialLane = initialLane,
        )
        val result = try {
            if (compactOnly) loop.compactOnly() else loop.run()
        } catch (throwable: Throwable) {
            throw AgentModelExecutionException(
                cause = throwable,
                contextSnapshot = if (rewriteReply) null else loop.contextSnapshot(),
                reasoningContent = loop.reasoningSnapshot(),
                transcript = AgentToolBatchRecovery.completeInterrupted(AgentConversationCodec.transcript(
                    transcript,
                    0,
                    loop.sensitiveToolCallIdsSnapshot(),
                )),
            )
        }
        return ModelResponse.Text(
            content = result.content,
            contextSnapshot = if (rewriteReply) null else loop.contextSnapshot(),
            reasoningContent = result.reasoningContent,
            transcript = AgentConversationCodec.transcript(
                transcript,
                0,
                result.sensitiveToolCallIds,
            ),
            handoffDirectiveJson = result.handoffDirectiveJson,
        )
    }

    private fun toolName(tool: JSONObject): String? = tool.optJSONObject("function")?.optString("name")

    private fun toolNames(tools: JSONArray): Set<String> =
        (0 until tools.length()).mapNotNullTo(mutableSetOf()) { toolName(tools.getJSONObject(it)) }

    private fun ModelConfig.validate() {
        require(baseUrl.isNotBlank()) { "请先配置 API 地址" }
        when {
            authMode == ProviderAuthModes.API_KEY -> require(apiKey.isNotBlank()) { "请先配置 API Key" }
            ProviderAuthModes.isOAuth(authMode) -> {
                require(providerId.isNotBlank()) { "账号登录缺少服务商标识，请重新选择服务商" }
                require(apiKey.isEmpty()) { "账号登录配置不能包含 API Key" }
            }
            else -> error("不支持的服务商认证方式")
        }
        require(model.isNotBlank()) { "请先配置模型名" }
        require(
            reasoningCapabilities?.mandatory != true ||
                effectiveReasoningEffort != ReasoningEffort.OFF
        ) { "当前模型强制启用思考，不能选择 Off 或禁用思考权限" }
        if (extraBodyJson.isNotBlank()) {
            runCatching { JSONObject(extraBodyJson) }
                .getOrElse { throwable ->
                    error("额外请求体 JSON 无效：${throwable.message ?: throwable.javaClass.simpleName}")
                }
        }
    }

    fun buildUserHistoryMessage(
        text: String,
        images: List<ModelImage>,
    ): ConversationMessage =
        AgentConversationCodec.durableMessage(AgentConversationCodec.userMessage(text, images))

    internal fun summarizeOpenUriArguments(argumentsJson: String): String =
        traceFormatter.summarizeOpenUriArguments(argumentsJson)

    internal fun summarizeBrowserToolArguments(argumentsJson: String): String =
        traceFormatter.summarizeBrowserArguments(argumentsJson)

    internal fun summarizeToolResult(toolName: String, result: ToolResult): String =
        traceFormatter.summarizeResult(toolName, result)

    @Serializable
    data class ModelConfig(
        val providerId: String = "",
        val providerName: String = "",
        val providerType: String = ProviderTypes.OPENAI_COMPATIBLE,
        val providerSourceType: String = "",
        val baseUrl: String,
        val apiKey: String,
        val model: String,
        val modelDisplayName: String = "",
        val contextWindow: Int? = null,
        val systemPrompt: String,
        val anthropicVersion: String = AnthropicProviderSetting.DEFAULT_ANTHROPIC_VERSION,
        val openAiEndpointMode: String = OpenAiEndpointMode.CHAT_COMPLETIONS,
        val hostedWebSearchEnabled: Boolean = false,
        val supportsSearchSuggestions: Boolean = false,
        val terminalTools: Boolean = false,
        val browserTools: Boolean = true,
        val deviceDirectTools: Boolean = true,
        val deviceSensitiveReadTools: Boolean = false,
        val deviceSensitiveActionTools: Boolean = false,
        val thinkingEnabled: Boolean = false,
        val reasoningEffort: ReasoningEffort? = null,
        val reasoningCapabilities: ModelReasoningCapabilities? = null,
        val extraBodyJson: String = "",
        val customHeaders: List<CustomHeader> = emptyList(),
        val customBody: List<CustomBody> = emptyList(),
        val autoCompactionEnabled: Boolean = Prefs.Keys.BOOLEAN_DEFAULTS.getValue(Prefs.Keys.AGENT_AUTO_COMPACTION_ENABLED),
        val subagentTools: Boolean = Prefs.Keys.BOOLEAN_DEFAULTS.getValue(Prefs.Keys.AGENT_SUBAGENT_ENABLED),
        val authMode: String = ProviderAuthModes.API_KEY,
        /** 小模型模式：只注入终端工具，其余工具目录全部不下发。 */
        val limitedTools: Boolean = false,
        /** 单次运行的完整工具批次上限；null 不限制。 */
        val maxCompletedToolBatches: Int? = null,
        val providerInputReserveTokens: Int = 0,
        val toolResultPagingCap: Int = AgentToolResultPages.DEFAULT_CAP,
    ) {
        init { require(maxCompletedToolBatches == null || maxCompletedToolBatches > 0) }
        val usesHostedWebSearch: Boolean
            get() = hostedWebSearchEnabled && when (providerType) {
                ProviderTypes.OPENAI_COMPATIBLE -> openAiEndpointMode == OpenAiEndpointMode.RESPONSES
                ProviderTypes.GEMINI -> supportsSearchSuggestions && GeminiModelCapabilities.supportsHostedSearch(model)
                else -> false
            }

        val hostedWebSearchToolName: String
            get() = if (providerType == ProviderTypes.GEMINI) "google_search" else "web_search"

        val effectiveReasoningEffort: ReasoningEffort
            get() = reasoningEffort ?: ReasoningEffort.fromLegacy(thinkingEnabled)

        /** 未知窗口不阻断对话：只关闭依赖窗口的自动压缩，手动压缩与服务商溢出错误照常可用。 */
        val knownContextWindow: Int?
            get() = contextWindow?.takeIf { it > 0 }
    }

    @Serializable
    data class ConversationMessage(
        val role: String,
        val content: String = "",
        val contentJson: String = "",
        val toolCallId: String = "",
        val reasoningContent: String = "",
        val toolCallsJson: String = "",
        val contextSummary: Boolean = false,
        val compactedUserTurns: Int = 0,
        val summaryThroughUserTurn: Int = 0,
        val messageId: String = "",
    )

    fun interface ToolExecutor {
        fun execute(toolCall: ToolCall): ToolResult
    }

    data class ToolCall(
        val id: String,
        val name: String,
        val argumentsJson: String,
        val round: Int = 1,
    )

    data class ToolResult(
        val content: String,
        val images: List<ModelImage> = emptyList(),
        /**
         * 敏感结果仍会供当前 Agent loop 使用，但工具参数与原始结果不会进入持久会话。
         * 最终 assistant 自己组织的答复不受此标记影响。
         */
        val sensitive: Boolean = false,
        val command: String? = null,
    )

    /** 图片引用：入口侧可为本地 URI/路径，进入模型协议前必须解析为远程 URL 或 data URL。 */
    data class ModelImage(
        val reference: String,
        val mimeType: String,
        val bytes: Int,
        val width: Int? = null,
        val height: Int? = null,
        val source: String = "unknown",
        /** 截图已具有可上传编码，跨进程物化时保留字节，不走附件转码。 */
        val preserveOriginal: Boolean = false,
    )

    sealed interface ModelResponse {
        data class Text(
            val content: String,
            val reasoningContent: String = "",
            val transcript: List<ConversationMessage> = emptyList(),
            val contextSnapshot: AgentContextSnapshot? = null,
            val handoffDirectiveJson: String = "",
        ) : ModelResponse
    }

}

internal class AgentModelExecutionException(
    cause: Throwable,
    val reasoningContent: String,
    val transcript: List<AgentModelClient.ConversationMessage>,
    val contextSnapshot: AgentContextSnapshot? = null,
) : RuntimeException(cause.message ?: cause.javaClass.simpleName, cause)
