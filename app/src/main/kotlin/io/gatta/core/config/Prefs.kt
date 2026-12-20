package io.gatta.core.config

import android.content.Context
import android.content.SharedPreferences
import io.github.libxposed.service.XposedService

/**
 * 模块配置中枢。
 *
 * - Hook 进程（system_server / SystemUI / Google / 系统助手等）在模块加载时调用
 *   [attachRemote]，缓存框架提供的只读 [SharedPreferences]；之后所有拦截回调用 [isEnabled]
 *   读取当前进程持有的 remote preferences。
 * - Gatta Runtime 自己消费的开关保存在 App 私有配置中，不依赖 Xposed Service。
 * - Hook 消费的开关通过 [remotePreferencesForUi] 写入本地 group 文件；
 *   Hook 进程用 XSharedPreferences 读同一份文件。
 *
 * 通道选择依据：LSPosed 2.2.1 (7912) 的 framework.dex 里没有 `SendBinder` /
 * `requestRemotePreferences` 实现，XposedService binder 永远不会送达模块，
 * 因此不能依赖 libxposed 的 RemotePreferences 路线。
 */
internal object Prefs {

    /** 远程配置组名，UI 写入与 Hook 读取必须一致。 */
    const val GROUP = "gatta_prefs"

    /** 迁移标记：本地副本首次创建时从 UI 历史快照灌入旧值，之后不再重复。 */
    private const val MIGRATED_FLAG = "local_group_migrated_v1"

    /** 模块自身的包名，XSharedPreferences 需要它来定位 shared_prefs 目录。 */
    private const val MODULE_PACKAGE = "io.gatta.core"

    private const val LOCAL_AGENT_GROUP = "gatta_agent_preferences"

    /** 所有功能开关 key。默认值按功能风险独立定义。 */
    object Keys {
        const val POWER_KEY_ASSISTANT_TARGET = "power_key_assistant_target"
        // 兼容旧版布尔协议；新 UI 不再写入，缺少三态配置时 true 仍表示 Gemini。
        const val POWER_KEY_TAKEOVER = "power_key_takeover"
        const val ASSISTANT_AUTO_CONFIG = "assistant_auto_config"
        const val HOTWORD_SELF_HEAL = "hotword_self_heal"
        const val GESTURE_BAR_CIRCLE_TO_SEARCH = "gesture_bar_circle_to_search"
        const val DOUBLE_FINGER_CIRCLE_TO_SEARCH = "double_finger_circle_to_search"
        const val LOCKSCREEN_VOICE_COMMAND = "lockscreen_voice_command"
        const val SCREEN_ON_VOICE_COMMAND = "screen_on_voice_command"
        const val AGENT_CUSTOM_MODEL = "agent_custom_model"
        const val AGENT_REQUIRE_PREFIX = "agent_require_prefix"
        const val AGENT_TERMINAL_TOOLS = "agent_terminal_tools"
        const val AGENT_BROWSER_TOOLS = "agent_browser_tools"
        const val AGENT_DEVICE_DIRECT_TOOLS = "agent_device_direct_tools"
        const val AGENT_DEVICE_SENSITIVE_READ_TOOLS = "agent_device_sensitive_read_tools"
        const val AGENT_DEVICE_SENSITIVE_ACTION_TOOLS = "agent_device_sensitive_action_tools"
        const val AGENT_THINKING_ENABLED = "agent_thinking_enabled"
        const val AGENT_TOOL_RESULT_PAGING_CAP = "agent_tool_result_paging_cap"
        const val AGENT_MAX_COMPLETED_TOOL_BATCHES = "agent_max_completed_tool_batches"
        const val AGENT_AUTO_COMPACTION_ENABLED = "agent_auto_compaction_enabled"
        const val AGENT_HANDOFF_MODE = "agent_handoff_mode"
        const val AGENT_HANDOFF_CLEAR_TOKENS = "agent_handoff_clear_tokens"
        const val AGENT_HANDOFF_MAX_DEPTH = "agent_handoff_max_depth"
        const val AGENT_SUBAGENT_ENABLED = "agent_subagent_enabled"
        const val AGENT_PC_CONTROL_TOOLS = "agent_pc_control_tools"
        const val AGENT_EIGENFLUX_TOOLS = "agent_eigenflux_tools"
        const val AGENT_TOOL_ROUTING = "agent_tool_routing"
        const val AGENT_ONION_TOOLS = "agent_onion_tools"
        const val AGENT_RUNTIME_CONFIG_JSON = "agent_runtime_config_json"
        /** 输入预处理总开关：关掉后本轮用户消息逐字节保持原样。 */
        const val AGENT_PREPROCESS_ENABLED = "agent_preprocess_enabled"
        /** 把设备本地时间注入本轮用户消息（角色会话自动让路）。 */
        const val AGENT_PREPROCESS_CURRENT_TIME = "agent_preprocess_current_time"
        /** 回复完成后自动生成推荐追问建议（提示词预测）。 */
        const val AGENT_REPLY_SUGGESTIONS_ENABLED = "agent_reply_suggestions_enabled"

        /** 全部布尔开关及其默认值。 */
        val BOOLEAN_DEFAULTS: Map<String, Boolean> = mapOf(
            POWER_KEY_TAKEOVER to false,
            ASSISTANT_AUTO_CONFIG to false,
            HOTWORD_SELF_HEAL to false,
            GESTURE_BAR_CIRCLE_TO_SEARCH to true,
            DOUBLE_FINGER_CIRCLE_TO_SEARCH to false,
            LOCKSCREEN_VOICE_COMMAND to false,
            SCREEN_ON_VOICE_COMMAND to false,
            AGENT_CUSTOM_MODEL to true,
            AGENT_REQUIRE_PREFIX to false,
            AGENT_TERMINAL_TOOLS to true,
            AGENT_BROWSER_TOOLS to true,
            AGENT_DEVICE_DIRECT_TOOLS to true,
            AGENT_DEVICE_SENSITIVE_READ_TOOLS to true,
            AGENT_DEVICE_SENSITIVE_ACTION_TOOLS to true,
            AGENT_THINKING_ENABLED to true,
            AGENT_AUTO_COMPACTION_ENABLED to true,
            AGENT_SUBAGENT_ENABLED to true,
            AGENT_PC_CONTROL_TOOLS to false,
            AGENT_EIGENFLUX_TOOLS to true,
            AGENT_TOOL_ROUTING to false,
            AGENT_ONION_TOOLS to true,
            AGENT_PREPROCESS_ENABLED to true,
            AGENT_PREPROCESS_CURRENT_TIME to true,
            AGENT_REPLY_SUGGESTIONS_ENABLED to true,
        )

        /** 由 Gatta Runtime 最终裁决、不要求 Xposed 框架在线的开关。 */
        val LOCAL_AGENT_KEYS: Set<String> = setOf(
            AGENT_TERMINAL_TOOLS,
            AGENT_BROWSER_TOOLS,
            AGENT_DEVICE_DIRECT_TOOLS,
            AGENT_DEVICE_SENSITIVE_READ_TOOLS,
            AGENT_DEVICE_SENSITIVE_ACTION_TOOLS,
            AGENT_THINKING_ENABLED,
            AGENT_AUTO_COMPACTION_ENABLED,
            AGENT_SUBAGENT_ENABLED,
            AGENT_PC_CONTROL_TOOLS,
            AGENT_EIGENFLUX_TOOLS,
            AGENT_TOOL_ROUTING,
            AGENT_ONION_TOOLS,
            AGENT_PREPROCESS_ENABLED,
            AGENT_PREPROCESS_CURRENT_TIME,
            AGENT_REPLY_SUGGESTIONS_ENABLED,
        )
    }

    /** Hook 进程缓存的只读 remote preferences，由 ModuleMain 在 onModuleLoaded 注入。 */
    @Volatile
    private var remote: SharedPreferences? = null

    @Volatile
    private var localAgent: SharedPreferences? = null

    /**
     * App 进程可写的开关配置。
     *
     * 这一份是事实源：UI 直接写本进程的 `gatta_prefs.xml`，Hook 进程用
     * XSharedPreferences 读同一份文件。不再经过框架的 RemotePreferences binder。
     */
    @Volatile
    private var localGroup: SharedPreferences? = null

    /** App 进程调用：初始化不依赖 Xposed Service 的 Agent 配置。 */
    fun initLocal(context: Context) {
        if (localAgent == null) {
            synchronized(this) {
                if (localAgent == null) {
                    localAgent = context.applicationContext.getSharedPreferences(
                        LOCAL_AGENT_GROUP,
                        Context.MODE_PRIVATE,
                    )
                }
            }
        }
    }

    /**
     * App 进程调用：打开 Hook 开关的本地可写副本。
     *
     * 首次创建时把 [io.gatta.core.ui.app.EnhancementSettingsHistory] 里 11-11 之前
     * 那批旧值迁进来，否则切通道会让用户已有配置全部退回默认值。
     */
    fun initGroup(context: Context) {
        if (localGroup != null) return
        synchronized(this) {
            if (localGroup != null) return
            val preferences = context.applicationContext.getSharedPreferences(GROUP, Context.MODE_PRIVATE)
            localGroup = preferences
            if (!preferences.getBoolean(MIGRATED_FLAG, false)) {
                val editor = preferences.edit()
                val history = io.gatta.core.ui.app.EnhancementSettingsHistory(context)
                Keys.BOOLEAN_DEFAULTS
                    .filterKeys { it !in Keys.LOCAL_AGENT_KEYS }
                    .forEach { (key, default) -> editor.putBoolean(key, history.checked(key, default)) }
                editor.putString(
                    Keys.POWER_KEY_ASSISTANT_TARGET,
                    history.powerTarget().persistedValue,
                )
                editor.putBoolean(MIGRATED_FLAG, true)
                editor.commit()
            }
        }
    }

    /** Hook 进程调用：缓存框架提供的只读 SharedPreferences。 */
    fun attachRemote(prefs: SharedPreferences?) {
        remote = prefs
    }

    /** Hook 进程监听框架下发的配置变化；listener 必须由调用方在进程生命周期内强引用。 */
    fun registerRemoteListener(listener: SharedPreferences.OnSharedPreferenceChangeListener): Boolean {
        val preferences = remote ?: return false
        preferences.registerOnSharedPreferenceChangeListener(listener)
        return true
    }

    /**
     * 读取布尔开关。remote 不可用（框架未注入或调用失败）时回退各功能自己的默认值；
     * 默认值与设置页展示保持一致。
     */
    fun isEnabled(key: String): Boolean {
        val default = Keys.BOOLEAN_DEFAULTS[key] ?: true
        val preferences = if (key in Keys.LOCAL_AGENT_KEYS) localAgent ?: remote else remote
        return preferences?.getBoolean(key, default) ?: default
    }

    fun getString(key: String): String {
        return remote?.getString(key, "") ?: ""
    }

    fun powerAssistantTarget(): PowerAssistantTarget = powerAssistantTarget(remote)

    fun powerAssistantTarget(preferences: SharedPreferences?): PowerAssistantTarget {
        val persistedValue = runCatching {
            preferences?.getString(Keys.POWER_KEY_ASSISTANT_TARGET, null)
        }.getOrNull()
        val legacyDefault = Keys.BOOLEAN_DEFAULTS.getValue(Keys.POWER_KEY_TAKEOVER)
        val legacyTakeover = runCatching {
            preferences?.getBoolean(Keys.POWER_KEY_TAKEOVER, legacyDefault)
        }.getOrNull() ?: legacyDefault
        return PowerAssistantTarget.resolve(persistedValue, legacyTakeover)
    }

    /**
     * UI 进程获取可写的开关配置。
     *
     * 直接返回本进程的 `gatta_prefs.xml`：开关永远可读写，不再取决于框架是否
     * 把 service binder 推过来。`service` 参数保留只为不改调用点，已不参与判定。
     */
    @Suppress("UNUSED_PARAMETER")
    fun remotePreferencesForUi(service: XposedService?): SharedPreferences? = localGroup

    /** Gatta 设置页与 Runtime 使用的本地 Agent 配置，不依赖 LSPosed。 */
    fun localAgentPreferences(): SharedPreferences? = localAgent

    fun toolResultPagingCap(preferences: SharedPreferences? = localAgent): Int {
        val defaults = io.gatta.core.agent.model.AgentToolResultPages.DEFAULT_CAP
        val value = runCatching { preferences?.getInt(Keys.AGENT_TOOL_RESULT_PAGING_CAP, defaults) }.getOrNull()
        return io.gatta.core.agent.model.AgentToolResultPages.normalizeCap(value ?: defaults)
    }

    /** 缺省、零及不合法的旧值均不启用上限。 */
    fun maxCompletedToolBatches(preferences: SharedPreferences? = localAgent): Int? =
        preferences?.let {
            runCatching { it.getInt(Keys.AGENT_MAX_COMPLETED_TOOL_BATCHES, 0) }.getOrDefault(0)
        }?.takeIf { it > 0 }

    fun handoffMode(preferences: SharedPreferences? = localAgent): io.gatta.core.agent.handoff.HandoffMode {
        val raw = runCatching {
            preferences?.getString(Keys.AGENT_HANDOFF_MODE, io.gatta.core.agent.handoff.HandoffMode.AUTO.wireValue)
        }.getOrNull()
        return io.gatta.core.agent.handoff.HandoffMode.fromWireValue(raw)
    }

    fun setHandoffMode(mode: io.gatta.core.agent.handoff.HandoffMode, preferences: SharedPreferences? = localAgent) {
        preferences?.edit()?.putString(Keys.AGENT_HANDOFF_MODE, mode.wireValue)?.apply()
    }

    /** 0 表示自动按 min(window * 0.45, 100_000) 计算。 */
    fun handoffClearTokens(preferences: SharedPreferences? = localAgent): Int {
        val raw = runCatching { preferences?.getInt(Keys.AGENT_HANDOFF_CLEAR_TOKENS, 0) }.getOrNull() ?: 0
        return if (raw == 0 || raw in 20_000..400_000) raw else 0
    }

    /** 最大连续自动接力次数，默认 3，合法范围 1..5。 */
    fun handoffMaxDepth(preferences: SharedPreferences? = localAgent): Int {
        val raw = runCatching { preferences?.getInt(Keys.AGENT_HANDOFF_MAX_DEPTH, 3) }.getOrNull() ?: 3
        return raw.coerceIn(1, 5)
    }

    /**
     * Hook 进程读取开关配置的备用通道。
     *
     * LSPosed 2.2.1 (7912) 的 framework.dex 里没有任何 `SendBinder` /
     * `requestRemotePreferences` 实现，XposedService binder 永远不会到达模块，
     * 于是 `getRemotePreferences` 只能拿到空 map，不会抛错。这里改用框架仍然
     * 提供的 `de.robv.android.xposed.XSharedPreferences` 直接读模块的
     * `gatta_prefs.xml` —— UI 侧写入的正是同一个文件。
     *
     * 走反射是为了不引入 classic Xposed api 依赖：compileOnly 会让 hook 进程
     * 在类缺失时直接 NoClassDefFoundError，而这里要的是可降级。
     */
    fun openLegacyRemote(onFailure: (String) -> Unit): SharedPreferences? {
        return try {
            val type = Class.forName("de.robv.android.xposed.XSharedPreferences")
            val instance = type
                .getConstructor(String::class.java, String::class.java)
                .newInstance(MODULE_PACKAGE, GROUP)
            // reload() 让框架重新解析文件；拿不到就退回它自身的缓存值。
            runCatching { type.getMethod("reload").invoke(instance) }
                .onFailure { onFailure("reload 不可用: ${it.javaClass.simpleName}") }
            instance as? SharedPreferences
        } catch (throwable: Throwable) {
            onFailure("${throwable.javaClass.simpleName}: ${throwable.message}")
            null
        }
    }

    /**
     * 把本地 Agent 配置与开关 group 对齐：本地有值就以本地为准写进 group，
     * group 有值而本地缺失时补进本地。
     */
    fun reconcileAgentPreferences(service: XposedService?) {
        val local = localAgent ?: return
        val remotePreferences = remotePreferencesForUi(service) ?: return
        val localEditor = local.edit()
        val remoteEditor = remotePreferences.edit()
        var updateLocal = false
        var updateRemote = false

        Keys.LOCAL_AGENT_KEYS.forEach { key ->
            val default = Keys.BOOLEAN_DEFAULTS.getValue(key)
            when {
                local.contains(key) -> {
                    remoteEditor.putBoolean(key, local.getBoolean(key, default))
                    updateRemote = true
                }
                remotePreferences.contains(key) -> {
                    localEditor.putBoolean(key, remotePreferences.getBoolean(key, default))
                    updateLocal = true
                }
            }
        }
        if (updateLocal) localEditor.commit()
        if (updateRemote) runCatching { remoteEditor.commit() }
    }
}
