package io.gatta.core.ui

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.automirrored.rounded.MenuBook
import androidx.compose.material.icons.rounded.AccessibilityNew
import androidx.compose.material.icons.rounded.AccountTree
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Cloud
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.Dashboard
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.FilterAlt
import androidx.compose.material.icons.rounded.GppMaybe
import androidx.compose.material.icons.rounded.Hearing
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Hub
import androidx.compose.material.icons.rounded.ImportContacts
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Inventory
import androidx.compose.material.icons.rounded.Inventory2
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.Psychology
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.SettingsVoice
import androidx.compose.material.icons.rounded.Smartphone
import androidx.compose.material.icons.rounded.SportsBar
import androidx.compose.material.icons.rounded.SupportAgent
import androidx.compose.material.icons.rounded.SwipeUp
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material.icons.rounded.TravelExplore
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.runtime.Composable
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import io.gatta.core.GattaApp
import io.gatta.core.R
import io.gatta.core.agent.accessibility.AccessibilityProtectionClient
import io.gatta.core.agent.accessibility.AgentAccessibilityService
import io.gatta.core.agent.device.RootAccess
import io.gatta.core.config.PowerAssistantTarget
import io.gatta.core.core.boot.BootModuleInstallResult
import io.gatta.core.core.boot.GattaCoreBootModuleInstaller
import io.gatta.core.config.Prefs
import io.gatta.core.data.repository.ProviderRepository
import io.gatta.core.data.repository.RuntimeConfigRepository
import io.gatta.core.data.update.AppLatestRelease
import io.gatta.core.data.update.AppUpdateChecker
import io.gatta.core.systemizer.GoogleAppSystemizerInstaller
import io.gatta.core.systemizer.RootManager
import io.gatta.core.systemizer.SystemizerInstallResult
import io.gatta.core.ui.app.EnhancementSettingsHistory
import io.gatta.core.ui.app.rememberDeviceCapabilities
import io.gatta.core.ui.components.GattaArrowPreference
import io.gatta.core.ui.components.GattaDropdownPreference
import io.gatta.core.ui.components.GattaIcons
import io.gatta.core.ui.components.GattaPreference
import io.gatta.core.ui.components.GattaPreferenceColors
import io.gatta.core.ui.components.GattaPreferenceIcon
import io.gatta.core.ui.components.GattaSwitchPreference
import io.gatta.core.ui.components.GattaWindowDialog
import io.gatta.core.ui.components.LanguagePreference
import io.gatta.core.ui.components.MiuixDialogActions
import io.gatta.core.agent.browser.BrowserSessionRegistry
import io.gatta.core.ui.navigation.AppRoute
import io.gatta.core.ui.screens.settings.SettingsNavEntry
import io.gatta.core.ui.screens.settings.SettingsNavSection
import io.gatta.core.ui.screens.settings.SettingsDeckHeroState
import io.gatta.core.ui.screens.settings.SettingsNavigation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.DropdownItem
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme
import io.gatta.core.ui.components.preferenceIconTint

/**
 * 模块配置界面。
 *
 * 开关默认值由 [Prefs.Keys.BOOLEAN_DEFAULTS] 统一定义。Gatta Runtime 自己消费的开关写入
 * App 本地配置；仅 Hook 消费的开关通过 RemotePreferences 提交到 LSPosed。
 */
@Composable
internal fun SettingsScreen(
    context: Context,
    onNavigate: (AppRoute) -> Unit,
    onBack: () -> Unit,
    listState: LazyListState = rememberLazyListState(),
) {
    SettingsPageContent(context = context, onNavigate = onNavigate, onBack = onBack, listState = listState)
}

@Composable
private fun SettingsPageContent(
    context: Context,
    onNavigate: (AppRoute) -> Unit,
    onBack: () -> Unit,
    listState: LazyListState,
) {
    val coroutineScope = rememberCoroutineScope()
    val capabilities = rememberDeviceCapabilities()
    val enhancementHistory = remember(context.applicationContext) { EnhancementSettingsHistory(context) }
    var hasConnectedFramework by remember { mutableStateOf(enhancementHistory.hasConnected) }
    var hasUsedSystemizer by remember { mutableStateOf(enhancementHistory.hasUsedSystemizer) }
    var showSystemizerDialog by remember { mutableStateOf(false) }
    var installingSystemizer by remember { mutableStateOf(false) }
    var installingBootModule by remember { mutableStateOf(false) }

    // 悬浮窗权限状态：授权后从系统设置返回时（ON_RESUME）刷新。
    var overlayGranted by remember {
        mutableStateOf(android.provider.Settings.canDrawOverlays(context))
    }
    var accessibilityGranted by remember {
        mutableStateOf(isAgentAccessibilityEnabled(context))
    }
    var accessibilityProtectionEnabled by remember {
        mutableStateOf(AccessibilityProtectionClient.isEnabled(context))
    }
    var accessibilityProtectionPending by remember { mutableStateOf(false) }
    val openAssistantSettings: () -> Unit = {
        val failed = runCatching {
            context.startActivity(Intent(Settings.ACTION_VOICE_INPUT_SETTINGS))
        }.isFailure
        if (failed) {
            Toast.makeText(context, context.getString(R.string.settings_open_assistant_failed), Toast.LENGTH_SHORT).show()
        }
    }

    // 关于组：版本信息与更新检查。结果对话框在列表外渲染，状态需要页面级 owner。
    val appPackageInfo = remember {
        context.packageManager.getPackageInfo(context.packageName, 0)
    }
    val appVersionName = appPackageInfo.versionName.orEmpty()
    val appVersionSummary = "${appPackageInfo.versionName} (${appPackageInfo.longVersionCode})"
    val openUrl: (String) -> Unit = { url ->
        runCatching {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        }
    }
    var checkingUpdate by remember { mutableStateOf(false) }
    var availableUpdate by remember { mutableStateOf<AppLatestRelease?>(null) }
    val checkForUpdate: () -> Unit = {
        if (!checkingUpdate) {
            checkingUpdate = true
            coroutineScope.launch {
                val release = runCatching {
                    withContext(Dispatchers.IO) { AppUpdateChecker.fetchLatest() }
                }.onFailure { error ->
                    android.util.Log.w("AppUpdateChecker", "Update check failed: ${error.message}", error)
                }.getOrNull()
                checkingUpdate = false
                when {
                    release == null -> Toast.makeText(
                        context.applicationContext,
                        context.getString(R.string.ui_update_check_failed),
                        Toast.LENGTH_SHORT,
                    ).show()
                    AppUpdateChecker.isNewer(release.version, appVersionName) -> availableUpdate = release
                    else -> Toast.makeText(
                        context.applicationContext,
                        context.getString(R.string.ui_update_already_latest),
                        Toast.LENGTH_SHORT,
                    ).show()
                }
            }
        }
    }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                overlayGranted = android.provider.Settings.canDrawOverlays(context)
                accessibilityGranted = isAgentAccessibilityEnabled(context)
                accessibilityProtectionEnabled =
                    AccessibilityProtectionClient.isEnabled(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // Provider / Model 选中状态展示
    val providers by ProviderRepository.providersFlow().collectAsState(initial = emptyList())
    val selectedProviderId by RuntimeConfigRepository.selectedProviderIdFlow()
        .collectAsState(initial = null)
    val selectedModelId by RuntimeConfigRepository.selectedModelIdFlow()
        .collectAsState(initial = null)
    val selectedProvider = remember(providers, selectedProviderId) {
        providers.find { it.id == selectedProviderId }
    }
    val selectedModel = remember(selectedProvider, selectedModelId) {
        selectedProvider?.models?.find { it.id == selectedModelId }
    }
    val providerSummary = selectedProvider?.let { provider ->
        "${provider.name} / ${selectedModel?.displayName ?: stringResource(R.string.settings_model_not_selected)}"
    } ?: stringResource(R.string.settings_not_configured)

    // prefs 绑定到 XposedService：service 到达时切换到 RemotePreferences（跨进程提交到
    // LSPosed 数据库）；未就绪时保持 null，UI 禁止修改。
    var prefs by remember { mutableStateOf(Prefs.remotePreferencesForUi(GattaApp.serviceInstance)) }
    val agentPrefs = remember { Prefs.localAgentPreferences() }
    var powerAssistantTarget by remember(prefs) {
        mutableStateOf(prefs?.let(Prefs::powerAssistantTarget) ?: enhancementHistory.powerTarget())
    }
    DisposableEffect(prefs) {
        val targetPrefs = prefs ?: return@DisposableEffect onDispose {}
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { changedPrefs, key ->
            if (key == Prefs.Keys.POWER_KEY_ASSISTANT_TARGET ||
                key == Prefs.Keys.POWER_KEY_TAKEOVER
            ) {
                powerAssistantTarget = Prefs.powerAssistantTarget(changedPrefs)
            }
        }
        targetPrefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { targetPrefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    DisposableEffect(Unit) {
        val listener = object : GattaApp.ServiceStateListener {
            override fun onServiceStateChanged(service: io.github.libxposed.service.XposedService?) {
                prefs = Prefs.remotePreferencesForUi(service)
                prefs?.let { connected ->
                    enhancementHistory.captureConnected(connected)
                    hasConnectedFramework = true
                }
                Prefs.reconcileAgentPreferences(service)
                coroutineScope.launch {
                    RuntimeConfigRepository.ensureDefaults(service)
                }
            }
        }
        GattaApp.addServiceStateListener(listener, notifyImmediately = true)
        onDispose { GattaApp.removeServiceStateListener(listener) }
    }
    val powerAssistantTargets = PowerAssistantTarget.entries
    val powerAssistantItems = powerAssistantTargets.map { target ->
        DropdownItem(text = target.displayName(context))
    }

    val entries = mutableListOf<SettingsNavEntry>()
    fun addEntry(
        id: String,
        section: SettingsNavSection,
        title: String,
        keywords: String,
        content: @Composable () -> Unit,
    ) {
        entries += SettingsNavEntry(id, section, title, keywords, content)
    }

    fun addArrowEntry(
        id: String,
        section: SettingsNavSection,
        title: String,
        keywords: String,
        icon: ImageVector? = null,
        iconRes: Int? = null,
        summary: String? = null,
        enabled: Boolean = true,
        holdDownState: Boolean = false,
        displayTitle: String = title,
        endActions: @Composable RowScope.() -> Unit = {},
        onClick: () -> Unit,
    ) {
        addEntry(id, section, title, keywords) {
            GattaArrowPreference(
                title = displayTitle,
                summary = summary,
                startAction = {
                    val tint = preferenceIconTint()
                    if (iconRes != null) {
                        GattaPreferenceIcon(icon = iconRes, tint = tint, enabled = enabled)
                    } else if (icon != null) {
                        GattaPreferenceIcon(icon = icon, tint = tint, enabled = enabled)
                    }
                },
                endActions = endActions,
                enabled = enabled,
                holdDownState = holdDownState,
                onClick = onClick,
            )
        }
    }

    fun addSwitchEntry(
        id: String,
        section: SettingsNavSection,
        title: String,
        keywords: String,
        key: String,
        icon: ImageVector,
        targetPrefs: SharedPreferences? = agentPrefs,
        summary: String? = null,
    ) {
        addEntry(id, section, title, keywords) {
            SwitchPref(
                context = context,
                prefs = targetPrefs,
                title = title,
                summary = summary,
                key = key,
                icon = icon,
                iconTint = preferenceIconTint(),
            )
        }
    }

    addArrowEntry(
        id = "model",
        section = SettingsNavSection.Pinned,
        title = stringResource(R.string.nav_models),
        keywords = "模型服务 API 接口 供应商 令牌 key provider",
        icon = Icons.Rounded.Cloud,
        summary = providerSummary,
        onClick = { onNavigate(AppRoute.ModelProviders) },
    )

    addArrowEntry(
        id = "image-generation",
        section = SettingsNavSection.Pinned,
        title = stringResource(R.string.settings_image_gen_title),
        keywords = "生图 画图 绘图 图片 image generation 绘画 文生图",
        icon = Icons.Rounded.Image,
        summary = stringResource(R.string.settings_image_gen_summary),
        onClick = { onNavigate(AppRoute.ImageGenerationSettings) },
    )

    addArrowEntry(
        id = "appearance",
        section = SettingsNavSection.Pinned,
        title = stringResource(R.string.nav_appearance),
        keywords = "主题 配色 颜色 深色 暗色 夜间 背景 theme dark wallpaper " + stringResource(R.string.nav_appearance_hint),
        icon = Icons.Rounded.Palette,
        summary = stringResource(R.string.nav_appearance_hint),
        onClick = { onNavigate(AppRoute.AppearanceSettings) },
    )

    addArrowEntry(
        id = "voice",
        section = SettingsNavSection.Pinned,
        title = stringResource(R.string.nav_voice),
        keywords = "声音 朗读 听写 麦克风 唤醒 TTS STT voice audio speech " + stringResource(R.string.nav_voice_hint),
        icon = Icons.Rounded.Mic,
        summary = stringResource(R.string.nav_voice_hint),
        onClick = { onNavigate(AppRoute.SpeechSettings) },
    )

    addArrowEntry(
        id = "reading",
        section = SettingsNavSection.Appearance,
        title = stringResource(R.string.nav_reading),
        keywords = "字体 字号 大小 行高 排版 font text size reading " + stringResource(R.string.reading_font_size_summary),
        icon = Icons.AutoMirrored.Rounded.MenuBook,
        summary = stringResource(R.string.reading_font_size_summary),
        onClick = { onNavigate(AppRoute.ReadingSettings) },
    )

    addSwitchEntry(
        id = "thinking",
        section = SettingsNavSection.Conversation,
        title = stringResource(R.string.ui_deep_thinking_enabled_by_default_c032d6),
        keywords = "推理 深度思考 reasoning thinking",
        key = Prefs.Keys.AGENT_THINKING_ENABLED,
        icon = Icons.Rounded.Psychology,
    )

    addArrowEntry(
        id = "flow",
        section = SettingsNavSection.Conversation,
        title = stringResource(R.string.main_flow_title),
        keywords = "上下文 对话 流式 回复 context chat flow " + stringResource(R.string.main_flow_summary),
        icon = Icons.Rounded.Layers,
        summary = stringResource(R.string.main_flow_summary),
        onClick = { onNavigate(AppRoute.MainConversationFlowSettings) },
    )

    addArrowEntry(
        id = "memory",
        section = SettingsNavSection.Conversation,
        title = stringResource(R.string.ui_memory_b55ff5),
        keywords = "跨对话 记忆 记住 memory",
        icon = Icons.AutoMirrored.Rounded.MenuBook,
        onClick = { onNavigate(AppRoute.Memory) },
    )

    addArrowEntry(
        id = "knowledge",
        section = SettingsNavSection.Conversation,
        title = stringResource(R.string.settings_knowledge_title),
        keywords = "知识库 文档 手册 教程 knowledge base 帮助",
        icon = Icons.AutoMirrored.Rounded.MenuBook,
        summary = stringResource(R.string.settings_knowledge_summary),
        onClick = { onNavigate(AppRoute.Knowledge) },
    )

    addArrowEntry(
        id = "characters",
        section = SettingsNavSection.Conversation,
        title = stringResource(R.string.nav_characters),
        keywords = "人设 人物 卡 世界书 persona character",
        icon = Icons.Rounded.SportsBar,
        onClick = { onNavigate(AppRoute.Characters) },
    )

    addArrowEntry(
        id = "prompt-preset",
        section = SettingsNavSection.Conversation,
        title = stringResource(R.string.settings_prompt_preset_title),
        keywords = "提示词 预设 破甲 模型适配 三槽位 试跑 prompt preset template adaptation",
        icon = Icons.Rounded.Tune,
        summary = stringResource(R.string.settings_prompt_preset_summary),
        onClick = { onNavigate(AppRoute.PromptPreset) },
    )

    addEntry(
        id = "language",
        section = SettingsNavSection.Appearance,
        title = stringResource(R.string.nav_language),
        keywords = "中文 英文 简体 繁體 language locale",
    ) {
        LanguagePreference(iconTint = preferenceIconTint())
    }

    addArrowEntry(
        id = "tools",
        section = SettingsNavSection.Tools,
        title = stringResource(R.string.settings_tools_list),
        keywords = "功能 工具列表 tools",
        icon = Icons.Rounded.Dashboard,
        onClick = { onNavigate(AppRoute.Tools) },
    )

    addSwitchEntry(
        id = "web-enable",
        section = SettingsNavSection.Tools,
        title = stringResource(R.string.ui_enable_web_browsing_tools_8b6b03),
        keywords = "浏览器 联网 网页 browser web enable",
        key = Prefs.Keys.AGENT_BROWSER_TOOLS,
        icon = Icons.Rounded.Language,
    )

    addArrowEntry(
        id = "web",
        section = SettingsNavSection.Tools,
        title = stringResource(R.string.nav_web),
        keywords = "浏览器 网页 联网 browser web open",
        icon = Icons.Rounded.TravelExplore,
        summary = stringResource(R.string.settings_web_open_summary),
        onClick = { onNavigate(AppRoute.Browser(BrowserSessionRegistry.MANUAL_SESSION_KEY)) },
    )

    addSwitchEntry(
        id = "tool-routing",
        section = SettingsNavSection.Tools,
        title = stringResource(R.string.settings_tool_routing_title),
        keywords = "工具 路由 平铺 tool routing flat schema 小模型",
        key = Prefs.Keys.AGENT_TOOL_ROUTING,
        icon = Icons.Rounded.Hub,
        summary = stringResource(R.string.settings_tool_routing_summary),
    )

    addSwitchEntry(
        id = "pc-enable",
        section = SettingsNavSection.Tools,
        title = stringResource(R.string.pc_control_enabled),
        keywords = "电脑 PC Windows 开关 computer",
        key = Prefs.Keys.AGENT_PC_CONTROL_TOOLS,
        icon = Icons.Rounded.Hub,
    )

    addArrowEntry(
        id = "pc",
        section = SettingsNavSection.Tools,
        title = stringResource(R.string.nav_computer),
        keywords = "电脑 PC Windows 连接 computer pairing " + stringResource(R.string.pc_control_entry_summary),
        icon = Icons.Rounded.Hub,
        summary = stringResource(R.string.pc_control_entry_summary),
        onClick = { onNavigate(AppRoute.PcControlSettings) },
    )

    addArrowEntry(
        id = "delegation",
        section = SettingsNavSection.Tools,
        title = stringResource(R.string.nav_delegate),
        keywords = "子智能体 任务 并行 Subagent parallel",
        icon = Icons.Rounded.Hub,
        onClick = { onNavigate(AppRoute.Subagents) },
    )

    addArrowEntry(
        id = "skills",
        section = SettingsNavSection.Tools,
        title = stringResource(R.string.nav_skills),
        keywords = "技能 流程 skills workflow",
        icon = Icons.Rounded.ImportContacts,
        onClick = { onNavigate(AppRoute.Skills) },
    )

    addArrowEntry(
        id = "mcp",
        section = SettingsNavSection.Tools,
        title = stringResource(R.string.nav_connections),
        keywords = "MCP 服务器 server 外部工具 源 integration",
        icon = Icons.Rounded.AccountTree,
        onClick = { onNavigate(AppRoute.McpServers) },
    )

    addArrowEntry(
        id = "extensions",
        section = SettingsNavSection.Tools,
        title = stringResource(R.string.extensions_title),
        keywords = "插件 扩展 plugin extension",
        icon = Icons.Rounded.Layers,
        onClick = { onNavigate(AppRoute.Extensions) },
    )

    addSwitchEntry(
        id = "terminal-enable",
        section = SettingsNavSection.Tools,
        title = stringResource(R.string.ui_enable_terminal_file_tools_18bb43),
        keywords = "命令 文件 终端 terminal files",
        key = Prefs.Keys.AGENT_TERMINAL_TOOLS,
        icon = Icons.Rounded.Terminal,
    )

    addSwitchEntry(
        id = "prompt-preprocess",
        section = SettingsNavSection.Tools,
        title = stringResource(R.string.ui_input_preprocess_title),
        keywords = "输入预处理 注入 preprocess inject context",
        key = Prefs.Keys.AGENT_PREPROCESS_ENABLED,
        icon = Icons.Rounded.FilterAlt,
        summary = stringResource(R.string.ui_input_preprocess_summary),
    )

    addSwitchEntry(
        id = "prompt-preprocess-time",
        section = SettingsNavSection.Tools,
        title = stringResource(R.string.ui_input_preprocess_time_title),
        keywords = "时间 注入当前时间 time clock",
        key = Prefs.Keys.AGENT_PREPROCESS_CURRENT_TIME,
        icon = Icons.Rounded.Schedule,
        summary = stringResource(R.string.ui_input_preprocess_time_summary),
    )

    addSwitchEntry(
        id = "reply-suggestions",
        section = SettingsNavSection.Tools,
        title = stringResource(R.string.ui_reply_suggestions_title),
        keywords = "提示词预测 推荐追问 建议 suggestion predict follow-up",
        key = Prefs.Keys.AGENT_REPLY_SUGGESTIONS_ENABLED,
        icon = Icons.Rounded.AutoAwesome,
        summary = stringResource(R.string.ui_reply_suggestions_summary),
    )

    addArrowEntry(
        id = "linux",
        section = SettingsNavSection.Tools,
        title = stringResource(R.string.ui_linux_tool_environment_314d22),
        keywords = "Linux Debian 终端 环境 terminal",
        icon = Icons.Rounded.Inventory2,
        onClick = { onNavigate(AppRoute.LinuxEnvironment) },
    )

    addArrowEntry(
        id = "overlay",
        section = SettingsNavSection.Safety,
        title = stringResource(R.string.ui_floating_window_permissions_076b77),
        keywords = "悬浮窗 浮窗 权限 overlay floating window",
        icon = Icons.Rounded.Layers,
        endActions = {
            Text(
                text = stringResource(
                    if (overlayGranted) R.string.status_authorized else R.string.status_unauthorized,
                ),
                fontSize = MiuixTheme.textStyles.body2.fontSize,
                color = if (overlayGranted) {
                    MiuixTheme.colorScheme.onSurfaceVariantActions
                } else {
                    MiuixTheme.colorScheme.error
                },
            )
        },
        onClick = {
            if (!overlayGranted) {
                runCatching {
                    context.startActivity(
                        Intent(
                            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                            Uri.parse("package:${context.packageName}"),
                        ),
                    )
                }
            }
        },
    )

    addArrowEntry(
        id = "accessibility",
        section = SettingsNavSection.Safety,
        title = stringResource(R.string.ui_accessibility_enhancement_tools_8fd257),
        keywords = "无障碍 辅助 屏幕 权限 accessibility screen",
        icon = Icons.Rounded.AccessibilityNew,
        endActions = {
            val enabled = accessibilityGranted || AgentAccessibilityService.isAvailable()
            Text(
                text = stringResource(if (enabled) R.string.status_enabled else R.string.status_disabled),
                fontSize = MiuixTheme.textStyles.body2.fontSize,
                color = if (enabled) {
                    MiuixTheme.colorScheme.onSurfaceVariantActions
                } else {
                    MiuixTheme.colorScheme.primary
                },
            )
        },
        onClick = {
            runCatching {
                context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            }
        },
    )

    if (AccessibilityProtectionClient.isSupported() && (prefs != null || hasConnectedFramework)) {
        addEntry(
            id = "accessibility-protection",
            section = SettingsNavSection.Safety,
            title = stringResource(R.string.ui_enforce_accessibility_55e838),
            keywords = "无障碍 守护 保护 accessibility protection",
        ) {
            GattaSwitchPreference(
                title = stringResource(R.string.ui_enforce_accessibility_55e838),
                checked = accessibilityProtectionEnabled,
                onCheckedChange = { enabled ->
                    if (accessibilityProtectionPending) {
                        return@GattaSwitchPreference
                    }
                    accessibilityProtectionPending = true
                    AccessibilityProtectionClient.setEnabled(
                        context = context,
                        enabled = enabled,
                    ) { result ->
                        accessibilityProtectionPending = false
                        accessibilityProtectionEnabled = result.enabled
                        accessibilityGranted = isAgentAccessibilityEnabled(context)
                        val failureMessage = when (result.status) {
                            AccessibilityProtectionClient.ControlStatus.APPLIED -> null
                            AccessibilityProtectionClient.ControlStatus.UNAVAILABLE ->
                                context.getString(R.string.accessibility_protection_unavailable)
                            AccessibilityProtectionClient.ControlStatus.REJECTED ->
                                context.getString(R.string.accessibility_protection_rejected)
                        }
                        if (failureMessage != null) {
                            Toast.makeText(
                                context.applicationContext,
                                failureMessage,
                                Toast.LENGTH_SHORT,
                            ).show()
                        }
                    }
                },
                startAction = {
                    GattaPreferenceIcon(
                        icon = Icons.Rounded.VerifiedUser,
                        tint = preferenceIconTint(),
                        enabled = prefs != null && !accessibilityProtectionPending,
                    )
                },
                enabled = prefs != null && !accessibilityProtectionPending,
            )
        }
    }

    addSwitchEntry(
        id = "device-tools",
        section = SettingsNavSection.Safety,
        title = stringResource(R.string.ui_enable_device_direct_tools_e2d595),
        keywords = "设备 手机 系统 开关 device",
        key = Prefs.Keys.AGENT_DEVICE_DIRECT_TOOLS,
        icon = Icons.Rounded.Smartphone,
    )

    addSwitchEntry(
        id = "private-read",
        section = SettingsNavSection.Safety,
        title = stringResource(R.string.ui_allow_reading_of_sensitive_device_information_feaec0),
        keywords = "隐私 数据 敏感 读取 privacy read",
        key = Prefs.Keys.AGENT_DEVICE_SENSITIVE_READ_TOOLS,
        icon = Icons.Rounded.Visibility,
    )

    addSwitchEntry(
        id = "private-write",
        section = SettingsNavSection.Safety,
        title = stringResource(R.string.ui_allow_sensitive_device_operation_3d42ea),
        keywords = "隐私 操作 敏感 修改 privacy actions",
        key = Prefs.Keys.AGENT_DEVICE_SENSITIVE_ACTION_TOOLS,
        icon = Icons.Rounded.GppMaybe,
    )

    addArrowEntry(
        id = "backup",
        section = SettingsNavSection.Safety,
        title = stringResource(R.string.data_backup_title),
        keywords = "备份 恢复 导入 导出 迁移 backup restore export import",
        icon = Icons.Rounded.Description,
        onClick = { onNavigate(AppRoute.DataBackup) },
    )

    addArrowEntry(
        id = "assistant",
        section = SettingsNavSection.Device,
        title = stringResource(R.string.ui_gatta_system_assistant_003e9b),
        keywords = "语音 系统 默认 助手 system default assistant",
        icon = Icons.Rounded.SupportAgent,
        onClick = openAssistantSettings,
    )

    if (prefs != null || hasConnectedFramework) {
        addEntry(
            id = "power",
            section = SettingsNavSection.Device,
            title = stringResource(R.string.ui_long_press_the_power_button_1958d0),
            keywords = "电源键 长按 power button",
        ) {
            GattaDropdownPreference(
                title = stringResource(R.string.ui_long_press_the_power_button_1958d0),
                items = powerAssistantItems,
                selectedIndex = powerAssistantTargets.indexOf(powerAssistantTarget),
                onSelectedIndexChange = { index ->
                    val target = powerAssistantTargets.getOrNull(index)
                        ?: return@GattaDropdownPreference
                    val targetPrefs = prefs ?: return@GattaDropdownPreference
                    if (putStringSync(
                            prefs = targetPrefs,
                            key = Prefs.Keys.POWER_KEY_ASSISTANT_TARGET,
                            value = target.persistedValue,
                        )
                    ) {
                        powerAssistantTarget = target
                        enhancementHistory.recordCommittedTarget(target)
                    } else {
                        Toast.makeText(
                            context.applicationContext,
                            context.getString(R.string.settings_write_failed),
                            Toast.LENGTH_SHORT,
                        ).show()
                    }
                },
                startAction = {
                    GattaPreferenceIcon(
                        icon = Icons.Rounded.PowerSettingsNew,
                        tint = preferenceIconTint(),
                        enabled = prefs != null,
                    )
                },
                enabled = prefs != null,
            )
        }

        addSwitchEntry(
            id = "default-assistant",
            section = SettingsNavSection.Device,
            title = stringResource(R.string.ui_automatically_set_default_assistant_f86963),
            keywords = "默认 助手 自动 default assistant",
            key = Prefs.Keys.ASSISTANT_AUTO_CONFIG,
            icon = Icons.Rounded.Settings,
            targetPrefs = prefs,
        )

        addSwitchEntry(
            id = "oem",
            section = SettingsNavSection.Device,
            title = stringResource(R.string.ui_enable_vendor_assistant_custom_models_c8e465),
            keywords = "小布 小爱 厂商 助手 OEM",
            key = Prefs.Keys.AGENT_CUSTOM_MODEL,
            icon = Icons.Rounded.Cloud,
            targetPrefs = prefs,
        )

        addSwitchEntry(
            id = "oem-prefix",
            section = SettingsNavSection.Device,
            title = stringResource(R.string.ui_only_take_over_with_agent_prefix_d17556),
            keywords = "小布 小爱 前缀 prefix",
            key = Prefs.Keys.AGENT_REQUIRE_PREFIX,
            icon = Icons.Rounded.FilterAlt,
            targetPrefs = prefs,
        )

        addSwitchEntry(
            id = "circle-bar",
            section = SettingsNavSection.Device,
            title = stringResource(R.string.ui_long_press_on_the_gesture_bar_triggers_a_circle_to_s_b80117),
            keywords = "圈选 一圈即搜 手势 长按 circle to search",
            key = Prefs.Keys.GESTURE_BAR_CIRCLE_TO_SEARCH,
            icon = Icons.Rounded.SwipeUp,
            targetPrefs = prefs,
        )

        addSwitchEntry(
            id = "circle-fingers",
            section = SettingsNavSection.Device,
            title = stringResource(R.string.ui_long_press_with_two_fingers_to_trigger_a_circle_sear_ab597a),
            keywords = "圈选 一圈即搜 双指 two fingers circle",
            key = Prefs.Keys.DOUBLE_FINGER_CIRCLE_TO_SEARCH,
            icon = Icons.Rounded.TouchApp,
            targetPrefs = prefs,
        )

        addSwitchEntry(
            id = "gemini-hey",
            section = SettingsNavSection.Device,
            title = stringResource(R.string.ui_maintain_hey_google_detection_after_screen_rest_9d6877),
            keywords = "Gemini Hey Google 息屏",
            key = Prefs.Keys.HOTWORD_SELF_HEAL,
            icon = Icons.Rounded.Hearing,
            targetPrefs = prefs,
        )

        addSwitchEntry(
            id = "gemini-lock",
            section = SettingsNavSection.Device,
            title = stringResource(R.string.ui_lock_screen_evokes_automatic_voice_input_1cde18),
            keywords = "Gemini 锁屏 lock",
            key = Prefs.Keys.LOCKSCREEN_VOICE_COMMAND,
            icon = Icons.Rounded.Lock,
            targetPrefs = prefs,
        )

        addSwitchEntry(
            id = "gemini-screen",
            section = SettingsNavSection.Device,
            title = stringResource(R.string.ui_bright_screen_evokes_automatic_voice_input_4358fe),
            keywords = "Gemini 亮屏 screen",
            key = Prefs.Keys.SCREEN_ON_VOICE_COMMAND,
            icon = Icons.Rounded.SettingsVoice,
            targetPrefs = prefs,
        )
    }

    if (capabilities.root.isGranted || hasUsedSystemizer) {
        addArrowEntry(
            id = "gemini-system",
            section = SettingsNavSection.Device,
            title = stringResource(R.string.ui_convert_google_apps_to_system_apps_0f6d89),
            keywords = "Gemini Google 系统应用 system app",
            icon = Icons.Rounded.Inventory,
            summary = if (capabilities.root.isGranted) null else stringResource(R.string.capability_root_required),
            enabled = !installingSystemizer,
            holdDownState = showSystemizerDialog,
            onClick = {
                if (!capabilities.root.isGranted) {
                    onNavigate(AppRoute.SystemEnhance)
                } else if (!installingSystemizer) {
                    showSystemizerDialog = true
                }
            },
        )
    }

    addArrowEntry(
        id = "enhance",
        section = SettingsNavSection.Device,
        title = stringResource(R.string.capability_enhancements),
        keywords = "系统增强 系统集成 手机 system integration",
        icon = Icons.Rounded.Security,
        onClick = { onNavigate(AppRoute.SystemEnhance) },
    )

    addArrowEntry(
        id = "framework",
        section = SettingsNavSection.Advanced,
        title = stringResource(R.string.nav_modules),
        keywords = "模块 Magisk LSPosed framework " + stringResource(R.string.nav_modules_hint),
        iconRes = GattaIcons.layers,
        summary = stringResource(R.string.nav_modules_hint),
        onClick = { onNavigate(AppRoute.FrameworkManager) },
    )

    val bootTitle = stringResource(R.string.nav_boot)
    addArrowEntry(
        id = "boot",
        section = SettingsNavSection.Advanced,
        title = bootTitle,
        displayTitle = if (installingBootModule) stringResource(R.string.nav_boot_busy) else bootTitle,
        keywords = "开机 自启 模块 boot module " + stringResource(R.string.nav_boot_hint),
        icon = Icons.Rounded.PowerSettingsNew,
        summary = stringResource(R.string.nav_boot_hint),
        onClick = {
            if (!installingBootModule) {
                installingBootModule = true
                coroutineScope.launch {
                    if (!RootAccess.isGranted) RootAccess.request(context).join()
                    val result = GattaCoreBootModuleInstaller.installOrUpgrade(context)
                    installingBootModule = false
                    val message = when (result) {
                        is BootModuleInstallResult.Installed ->
                            context.getString(R.string.settings_boot_installed, result.version)
                        BootModuleInstallResult.RootRequired ->
                            context.getString(R.string.settings_boot_root_required)
                        is BootModuleInstallResult.Failed ->
                            context.getString(R.string.settings_boot_failed, result.code)
                    }
                    Toast.makeText(context.applicationContext, message, Toast.LENGTH_LONG).show()
                }
            }
        },
    )

    addArrowEntry(
        id = "privilege",
        section = SettingsNavSection.Advanced,
        title = stringResource(R.string.nav_privilege),
        keywords = "高级 权限 中枢 advanced privileges " + stringResource(R.string.nav_privilege_hint),
        iconRes = GattaIcons.shield,
        summary = stringResource(R.string.nav_privilege_hint),
        onClick = { onNavigate(AppRoute.PrivilegeHub) },
    )

    addArrowEntry(
        id = "hooks",
        section = SettingsNavSection.Advanced,
        title = stringResource(R.string.nav_hooks),
        keywords = "高级 脚本 hook script " + stringResource(R.string.nav_hooks_hint),
        iconRes = GattaIcons.sliders,
        summary = stringResource(R.string.nav_hooks_hint),
        onClick = { onNavigate(AppRoute.HookScripts) },
    )

    addArrowEntry(
        id = "hub",
        section = SettingsNavSection.Extras,
        title = stringResource(R.string.nav_explore),
        keywords = "功能 导航 浏览 hub capability " + stringResource(R.string.nav_explore_hint),
        iconRes = GattaIcons.grid,
        summary = stringResource(R.string.nav_explore_hint),
        onClick = { onNavigate(AppRoute.CapabilityHub) },
    )

    addSwitchEntry(
        id = "eigenflux-enable",
        section = SettingsNavSection.Extras,
        title = stringResource(R.string.eigenflux_enabled),
        keywords = "EigenFlux 社区 开关 community",
        key = Prefs.Keys.AGENT_EIGENFLUX_TOOLS,
        icon = Icons.Rounded.Public,
    )

    addArrowEntry(
        id = "eigenflux",
        section = SettingsNavSection.Extras,
        title = stringResource(R.string.eigenflux_title),
        keywords = "EigenFlux 社区 智能体 community " + stringResource(R.string.eigenflux_entry_summary),
        icon = Icons.Rounded.Public,
        summary = stringResource(R.string.eigenflux_entry_summary),
        onClick = { onNavigate(AppRoute.EigenFlux) },
    )

    addEntry(
        id = "version",
        section = SettingsNavSection.Support,
        title = stringResource(R.string.ui_about_version_title),
        keywords = "版本 version",
    ) {
        val eggController = io.gatta.core.easteregg.LocalInfectionController.current
        GattaPreference(
            title = stringResource(R.string.ui_about_version_title),
            summary = appVersionSummary,
            startAction = {
                GattaPreferenceIcon(
                    icon = Icons.Rounded.Info,
                    tint = preferenceIconTint(),
                )
            },
            onClick = { eggController?.onVersionTapped() },
        )
    }

    addArrowEntry(
        id = "update",
        section = SettingsNavSection.Support,
        title = stringResource(R.string.ui_about_update_title),
        keywords = "更新 升级 下载 update",
        icon = Icons.Rounded.SystemUpdate,
        summary = if (checkingUpdate) stringResource(R.string.ui_about_update_checking) else null,
        enabled = !checkingUpdate,
        onClick = checkForUpdate,
    )

    addArrowEntry(
        id = "feedback",
        section = SettingsNavSection.Support,
        title = stringResource(R.string.ui_about_feedback_title),
        keywords = "反馈 问题 支持 feedback support",
        icon = Icons.Rounded.BugReport,
        onClick = { openUrl("https://github.com/quw11113-star/GattaCore/issues") },
    )

    addArrowEntry(
        id = "repository",
        section = SettingsNavSection.Support,
        title = stringResource(R.string.ui_about_github_star_title),
        keywords = "源码 GitHub source repository " + stringResource(R.string.ui_about_github_star_hint),
        icon = Icons.Rounded.Code,
        summary = stringResource(R.string.ui_about_github_star_hint),
        onClick = { openUrl("https://github.com/quw11113-star/GattaCore") },
    )

    SettingsNavigation(
        entries = entries,
        onBack = onBack,
        listState = listState,
        heroState = SettingsDeckHeroState(
            providerSummary = providerSummary,
            rootGranted = capabilities.root.isGranted,
            accessibilityGranted = accessibilityGranted || AgentAccessibilityService.isAvailable(),
            overlayGranted = overlayGranted,
            onOpenModels = { onNavigate(AppRoute.ModelProviders) },
            onOpenImageGen = { onNavigate(AppRoute.ImageGenerationSettings) },
            onOpenAppearance = { onNavigate(AppRoute.AppearanceSettings) },
            onOpenReading = { onNavigate(AppRoute.ReadingSettings) },
            onOpenVoice = { onNavigate(AppRoute.SpeechSettings) },
            onOpenPrivilege = { onNavigate(AppRoute.PrivilegeHub) },
            onOpenAccessibility = {
                runCatching {
                    context.startActivity(
                        Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS),
                    )
                }
            },
            onOpenOverlay = {
                if (!overlayGranted) {
                    runCatching {
                        context.startActivity(
                            Intent(
                                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                Uri.parse("package:${context.packageName}"),
                            ),
                        )
                    }
                }
            },
        ),
    )

    SystemizerConfirmDialog(
        show = showSystemizerDialog,
        installing = installingSystemizer,
        onDismissRequest = {
            if (!installingSystemizer) {
                showSystemizerDialog = false
            }
        },
        onConfirm = {
            if (installingSystemizer) return@SystemizerConfirmDialog
            if (!capabilities.root.isGranted) {
                showSystemizerDialog = false
                onNavigate(AppRoute.SystemEnhance)
                return@SystemizerConfirmDialog
            }
            enhancementHistory.recordSystemizerUse()
            hasUsedSystemizer = true
            showSystemizerDialog = false
            installingSystemizer = true
            coroutineScope.launch {
                val result = withContext(Dispatchers.IO) {
                    GoogleAppSystemizerInstaller(context.applicationContext).install()
                }
                installingSystemizer = false
                Toast.makeText(
                    context.applicationContext,
                    result.toToastMessage(context),
                    Toast.LENGTH_LONG,
                ).show()
            }
        },
    )

    availableUpdate?.let { update ->
        GattaWindowDialog(
            show = true,
            title = stringResource(R.string.ui_update_available_title),
            summary = stringResource(R.string.ui_update_available_message, update.version, appVersionName),
            onDismissRequest = { availableUpdate = null },
        ) {
            MiuixDialogActions(
                confirmText = stringResource(R.string.ui_update_go_download),
                onCancel = { availableUpdate = null },
                onConfirm = {
                    availableUpdate = null
                    openUrl(update.url)
                },
            )
        }
    }
}

// ── 系统化确认对话框 ─────────────────────────────────────────────────────────

@Composable
private fun SystemizerConfirmDialog(
    show: Boolean,
    installing: Boolean,
    onDismissRequest: () -> Unit,
    onConfirm: () -> Unit,
) {
    GattaWindowDialog(
        show = show,
        title = stringResource(R.string.ui_convert_google_apps_to_system_apps_0f6d89),
        summary = stringResource(R.string.ui_system_applications_have_voice_wake_up_permissions_f_0190f2),
        onDismissRequest = onDismissRequest,
    ) {
        MiuixDialogActions(
            confirmText = if (installing) {
                stringResource(R.string.status_processing)
            } else {
                stringResource(R.string.action_confirm)
            },
            cancelEnabled = !installing,
            confirmEnabled = !installing,
            onCancel = onDismissRequest,
            onConfirm = onConfirm,
        )
    }
}

// ── 带图标的布尔开关 ─────────────────────────────────────────────────────────

/**
 * 单个布尔开关：状态随 [prefs]/[key] 变化重读，切换时同步写入。
 *
 * 配置来源由调用方按能力边界传入。Hook 开关仍可能因 LSPosed 未连接而禁用；Agent
 * Runtime 开关始终使用 App 本地配置。
 */
@Composable
internal fun SwitchPref(
    context: Context,
    prefs: SharedPreferences?,
    title: String,
    summary: String? = null,
    key: String,
    icon: ImageVector,
    iconTint: Color,
) {
    val enabled = prefs != null
    val history = remember(context.applicationContext) { EnhancementSettingsHistory(context) }
    val default = Prefs.Keys.BOOLEAN_DEFAULTS[key] ?: true
    var checked by remember(prefs, key) {
        mutableStateOf(prefs?.getBoolean(key, default) ?: history.checked(key, default))
    }
    DisposableEffect(prefs, key) {
        val targetPrefs = prefs ?: return@DisposableEffect onDispose {}
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { changedPrefs, changedKey ->
            if (changedKey == key) {
                checked = changedPrefs.getBoolean(key, default)
            }
        }
        targetPrefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { targetPrefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    GattaSwitchPreference(
        title = title,
        summary = summary,
        checked = checked,
        onCheckedChange = { value ->
            // 同步提交；RemotePreferences.commit() 失败（binder 提交失败）时回滚 UI 状态，
            // 避免 UI 显示已切换而 hook 进程实际未收到。
            val targetPrefs = prefs ?: return@GattaSwitchPreference
            if (putBooleanSync(targetPrefs, key, value)) {
                checked = value
                history.recordCommittedBoolean(key, value)
                if (key in Prefs.Keys.LOCAL_AGENT_KEYS) {
                    Prefs.reconcileAgentPreferences(GattaApp.serviceInstance)
                }
            } else {
                Toast.makeText(
                    context.applicationContext,
                    context.getString(R.string.settings_write_failed),
                    Toast.LENGTH_SHORT,
                ).show()
            }
        },
        startAction = {
            GattaPreferenceIcon(icon = icon, enabled = enabled, tint = iconTint)
        },
        enabled = enabled,
    )
}

/**
 * 同步写入布尔值。RemotePreferences 的 [commit] 先更新本进程 map 再同步等待 binder 提交，
 * 失败（binder RemoteException）返回 false 但本进程 map 已被改写——此时 hook 进程收不到新值。
 * 返回是否提交成功，供调用方决定是否更新 UI。
 */
private fun putBooleanSync(
    prefs: SharedPreferences,
    key: String,
    value: Boolean
): Boolean =
    runCatching { prefs.edit().putBoolean(key, value).commit() }.getOrDefault(false)

private fun putStringSync(
    prefs: SharedPreferences,
    key: String,
    value: String
): Boolean =
    runCatching { prefs.edit().putString(key, value).commit() }.getOrDefault(false)

private fun PowerAssistantTarget.displayName(context: Context): String =
    when (this) {
        PowerAssistantTarget.OEM -> context.getString(R.string.power_assistant_system_default)
        PowerAssistantTarget.GEMINI -> "Gemini"
        PowerAssistantTarget.GATTA -> "Gatta Core"
    }

private fun isAgentAccessibilityEnabled(context: Context): Boolean {
    val expected = ComponentName(
        context,
        AgentAccessibilityService::class.java
    ).flattenToString()
    val enabledServices = android.provider.Settings.Secure.getString(
        context.contentResolver,
        android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
    ).orEmpty()
    return enabledServices.split(':').any { it.equals(expected, ignoreCase = true) }
}

private fun SystemizerInstallResult.toToastMessage(context: Context): String =
    when (this) {
        SystemizerInstallResult.AlreadySystemized -> context.getString(R.string.systemizer_already_system)
        SystemizerInstallResult.GoogleAppMissing -> context.getString(R.string.systemizer_google_missing)
        SystemizerInstallResult.UnsupportedRootManager -> context.getString(R.string.systemizer_root_manager_missing)
        SystemizerInstallResult.KernelSuMetamoduleMissing -> context.getString(R.string.systemizer_metamodule_missing)
        is SystemizerInstallResult.RootPermissionUnavailable -> when (rootManager) {
            RootManager.KERNEL_SU -> context.getString(R.string.systemizer_grant_kernelsu)
            RootManager.MAGISK -> context.getString(R.string.systemizer_grant_magisk)
            RootManager.UNSUPPORTED -> context.getString(R.string.systemizer_root_denied)
        }
        is SystemizerInstallResult.InstalledRebootRequired -> context.getString(R.string.systemizer_installed)
        is SystemizerInstallResult.Failed -> commandOutput
            .lineSequence()
            .map { it.trim() }
            .lastOrNull { it.isNotEmpty() }
            ?.let { "$message：$it" }
            ?: message
    }
