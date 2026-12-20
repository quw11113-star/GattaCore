package io.gatta.core.ui.screens.preset

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Error
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.gatta.core.R
import io.gatta.core.agent.preset.BuiltInModelAdaptations
import io.gatta.core.agent.preset.ComposedPresetSlots
import io.gatta.core.agent.preset.ModelAdaptationFamily
import io.gatta.core.agent.preset.ModelSlotAdaptation
import io.gatta.core.agent.preset.ObfuscationLevel
import io.gatta.core.agent.preset.PresetCatalog
import io.gatta.core.agent.preset.PresetChoice
import io.gatta.core.agent.preset.PresetSceneTemplate
import io.gatta.core.agent.preset.PresetSceneTemplates
import io.gatta.core.agent.preset.PresetScope
import io.gatta.core.agent.preset.PromptHealthLevel
import io.gatta.core.agent.preset.PromptHealthReport
import io.gatta.core.agent.preset.PromptPresetCatalog
import io.gatta.core.agent.preset.PromptPresetComposer
import io.gatta.core.agent.preset.PromptPresetFiles
import io.gatta.core.agent.preset.PromptPresetImporter
import io.gatta.core.agent.preset.PromptPresetMetrics
import io.gatta.core.agent.preset.PromptPresetStudioState
import io.gatta.core.agent.preset.PromptPresetVerifier
import io.gatta.core.agent.preset.PromptProbeResult
import io.gatta.core.agent.preset.SavedPresetProfile
import io.gatta.core.agent.roleplay.CharacterDepthPrompt
import io.gatta.core.agent.roleplay.CharacterProfile
import io.gatta.core.data.datastore.SettingsDataStore
import io.gatta.core.data.model.AnthropicProviderSetting
import io.gatta.core.data.model.CustomProviderSetting
import io.gatta.core.data.model.GeminiProviderSetting
import io.gatta.core.data.model.OpenAiCompatibleProviderSetting
import io.gatta.core.data.model.ProviderSetting
import io.gatta.core.data.repository.CharacterRepository
import io.gatta.core.data.repository.ProviderRepository
import io.gatta.core.data.repository.RuntimeConfigRepository
import io.gatta.core.ui.components.GattaPreferenceDivider
import io.gatta.core.ui.components.GattaPreferenceGroup
import io.gatta.core.ui.components.GattaPreferenceGroupTitle
import io.gatta.core.ui.components.GattaSwitch
import io.gatta.core.ui.components.GattaTextButton
import io.gatta.core.ui.components.MiuixScaffoldPage
import java.util.UUID
import kotlinx.coroutines.launch
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.theme.MiuixTheme

private enum class PreviewSlotTab(val label: String) {
    SYSTEM("顶部系统"),
    DEPTH("深度锚定"),
    POST("末尾回扣"),
    MERGED("合并全文"),
}

private enum class ApplyTargetMode { NONE, CHARACTER, PROVIDER }

private val adaptationJsonCodec = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
    prettyPrint = true
}

/**
 * 「设置 → 对话 → 提示词预设」独立工作台：
 * - 场景一键套用 + 折叠分组微调 + 自动记忆草稿与多方案保存；
 * - 按模型家族 / 单模型三槽位动态适配（顶部系统 / 深度锚定 / 末尾回扣）；
 * - 实时 Token/冲突健康指标 + 当前模型在线试跑检验；
 * - 一键直接应用到角色卡（三槽位分别落盘）或模型服务商，并兼容 SillyTavern JSON 导入导出。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PromptPresetScreen(
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    @Suppress("DEPRECATION")
    val clipboardManager = LocalClipboardManager.current
    val coroutineScope = rememberCoroutineScope()
    val catalog = remember { runCatching { PromptPresetCatalog.load(context) }.getOrNull() }

    if (catalog == null) {
        MiuixScaffoldPage(title = context.getString(R.string.pps_000), onBack = onBack) {
            item(key = "missing") {
                Text(
                    text = context.getString(R.string.pps_001),
                    style = MiuixTheme.textStyles.footnote1,
                    modifier = Modifier.padding(16.dp),
                )
            }
        }
        return
    }

    var studioState by remember { mutableStateOf(PromptPresetStudioState()) }
    var hydrated by remember { mutableStateOf(false) }

    var presetScope by remember { mutableStateOf(PresetScope.DIALOG) }
    var targetFamily by remember { mutableStateOf(ModelAdaptationFamily.CLAUDE) }
    var activeModelSummary by remember { mutableStateOf<String?>(null) }
    var activeModelFamily by remember { mutableStateOf<ModelAdaptationFamily?>(null) }

    var selected by remember { mutableStateOf(catalog.defaultSelectedIn(PresetScope.DIALOG)) }
    var choices by remember { mutableStateOf(catalog.defaultChoicesIn(PresetScope.DIALOG)) }
    var agentName by remember { mutableStateOf("") }
    var agentRole by remember { mutableStateOf("") }
    var personality by remember { mutableStateOf("") }
    var userName by remember { mutableStateOf(context.getString(R.string.pps_002)) }
    var wordsText by remember { mutableStateOf("800") }
    var obfuscation by remember { mutableStateOf(ObfuscationLevel.NONE) }
    var slotOverrides by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    var sensitiveOverrides by remember { mutableStateOf<Map<String, Boolean>>(emptyMap()) }
    var manualOverride by remember { mutableStateOf(false) }
    var manualSystem by remember { mutableStateOf("") }
    var manualDepth by remember { mutableStateOf("") }
    var manualPost by remember { mutableStateOf("") }

    var status by remember { mutableStateOf<String?>(null) }
    var previewTab by remember { mutableStateOf(PreviewSlotTab.SYSTEM) }

    // 折叠区状态：默认折叠以保持页面紧凑
    var adaptationExpanded by remember { mutableStateOf(false) }
    var modelOverrideExpanded by remember { mutableStateOf(false) }
    var newOverridePattern by remember { mutableStateOf("") }
    var editingOverrideKey by remember { mutableStateOf<String?>(null) }

    var choicesExpanded by remember { mutableStateOf(false) }
    var expandedGroups by remember { mutableStateOf<Set<String>>(emptySet()) }
    var advancedExpanded by remember { mutableStateOf(false) }
    var showPerModuleSlotEditor by remember { mutableStateOf(false) }
    var saveProfileExpanded by remember { mutableStateOf(false) }
    var newProfileName by remember { mutableStateOf("") }

    // 一键应用状态
    var applyTargetMode by remember { mutableStateOf(ApplyTargetMode.NONE) }
    var applyAppendMode by remember { mutableStateOf(false) }
    var characters by remember { mutableStateOf<List<CharacterProfile>>(emptyList()) }
    var providers by remember { mutableStateOf<List<ProviderSetting>>(emptyList()) }

    // 在线实测检验状态
    val verifier = remember { PromptPresetVerifier() }
    var probePrompt by remember { mutableStateOf(PromptPresetVerifier.defaultProbePrompt(PresetScope.DIALOG)) }
    var probeRunning by remember { mutableStateOf(false) }
    var probeResult by remember { mutableStateOf<PromptProbeResult?>(null) }

    // 加载持久化状态 & 当前对话模型
    LaunchedEffect(Unit) {
        val loaded = runCatching { SettingsDataStore.promptPresetStudioState() }
            .getOrDefault(PromptPresetStudioState())
        studioState = loaded
        val currentCfg = runCatching { RuntimeConfigRepository.currentRuntimeConfig() }.getOrNull()
        if (currentCfg != null) {
            val detected = ModelAdaptationFamily.resolve(currentCfg)
            activeModelFamily = detected
            activeModelSummary = "${currentCfg.modelDisplayName.ifBlank { currentCfg.model }}（${detected.shortLabel}）"
            targetFamily = detected
        }
        loaded.draft?.let { d ->
            val scope = PresetScope.entries.firstOrNull { it.id == d.scopeId } ?: PresetScope.DIALOG
            presetScope = scope
            targetFamily = ModelAdaptationFamily.fromId(d.targetFamilyId)
            val allowedIds = catalog.modulesIn(scope).map { it.id }.toSet()
            selected = (d.selectedModuleIds intersect allowedIds).ifEmpty { catalog.defaultSelectedIn(scope) }
            val defaultChoices = catalog.defaultChoicesIn(scope)
            choices = defaultChoices + d.choices.filterKeys { it in defaultChoices }
            wordsText = d.words.coerceAtLeast(50).toString()
            agentName = d.agentName
            agentRole = d.agentRole
            personality = d.personality
            userName = d.userName.ifBlank { context.getString(R.string.pps_002) }
            slotOverrides = d.slotOverrides
            sensitiveOverrides = d.sensitiveOverrides
            obfuscation = ObfuscationLevel.fromId(d.obfuscationId)
            manualOverride = d.manualOverride
            manualSystem = d.manualSystemPrompt
            manualDepth = d.manualDepthPrompt
            manualPost = d.manualPostHistory
            probePrompt = PromptPresetVerifier.defaultProbePrompt(scope)
        }
        hydrated = true
    }

    val effectiveCatalog = remember(catalog, slotOverrides, sensitiveOverrides) {
        catalog.copy(
            modules = catalog.modules.map { module ->
                module.copy(
                    slot = slotOverrides[module.id] ?: module.slot,
                    sensitive = sensitiveOverrides[module.id] ?: module.sensitive,
                )
            },
        )
    }

    val currentAdaptation = studioState.adaptationFor(targetFamily)

    val composedSlots: ComposedPresetSlots = remember(
        effectiveCatalog, selected, choices, agentName, agentRole, personality,
        userName, wordsText, presetScope, obfuscation, currentAdaptation,
    ) {
        PromptPresetComposer.composeSlots(
            catalog = effectiveCatalog,
            selected = selected,
            choices = choices,
            agentName = agentName,
            agentRole = agentRole,
            personality = personality,
            userName = userName,
            words = wordsText.toIntOrNull() ?: 800,
            scope = presetScope,
            obfuscation = obfuscation,
            modelAdaptation = currentAdaptation,
        )
    }

    val effectiveSlots = remember(manualOverride, composedSlots, manualSystem, manualDepth, manualPost) {
        if (manualOverride) {
            ComposedPresetSlots(
                systemPrompt = manualSystem,
                depthPrompt = manualDepth,
                depth = composedSlots.depth,
                postHistoryInstructions = manualPost,
                plainBeforeObfuscation = listOf(manualSystem, manualDepth, manualPost)
                    .filter(String::isNotBlank)
                    .joinToString("\n\n"),
            )
        } else {
            composedSlots
        }
    }

    val healthReport: PromptHealthReport = remember(
        effectiveSlots, presetScope, selected, choices, obfuscation, targetFamily,
    ) {
        PromptPresetMetrics.analyze(
            slots = effectiveSlots,
            plainBeforeObfuscation = effectiveSlots.plainBeforeObfuscation,
            scope = presetScope,
            selectedModules = selected,
            choices = choices,
            obfuscation = obfuscation,
            targetFamily = targetFamily,
        )
    }

    fun buildCurrentProfile(id: String = "draft", name: String = "草稿"): SavedPresetProfile =
        SavedPresetProfile(
            id = id,
            name = name,
            scopeId = presetScope.id,
            targetFamilyId = targetFamily.id,
            selectedModuleIds = selected,
            choices = choices,
            words = wordsText.toIntOrNull() ?: 800,
            agentName = agentName,
            agentRole = agentRole,
            personality = personality,
            userName = userName,
            slotOverrides = slotOverrides,
            sensitiveOverrides = sensitiveOverrides,
            obfuscationId = obfuscation.id,
            manualOverride = manualOverride,
            manualSystemPrompt = manualSystem,
            manualDepthPrompt = manualDepth,
            manualPostHistory = manualPost,
            updatedAt = System.currentTimeMillis(),
        )

    fun persistStudio(next: PromptPresetStudioState) {
        studioState = next
        coroutineScope.launch {
            runCatching { SettingsDataStore.setPromptPresetStudioState(next) }
        }
    }

    // 每次编辑自动静默记住草稿，退出再进来不丢失
    LaunchedEffect(
        hydrated, presetScope, targetFamily, selected, choices, wordsText,
        agentName, agentRole, personality, userName, slotOverrides, sensitiveOverrides,
        obfuscation, manualOverride, manualSystem, manualDepth, manualPost,
    ) {
        if (!hydrated) return@LaunchedEffect
        val next = studioState.copy(draft = buildCurrentProfile())
        studioState = next
        runCatching { SettingsDataStore.setPromptPresetStudioState(next) }
    }

    fun applyProfile(profile: SavedPresetProfile) {
        val scope = PresetScope.entries.firstOrNull { it.id == profile.scopeId } ?: PresetScope.DIALOG
        val allowedModules = catalog.modulesIn(scope).map { it.id }.toSet()
        val defaultChoices = catalog.defaultChoicesIn(scope)
        presetScope = scope
        targetFamily = ModelAdaptationFamily.fromId(profile.targetFamilyId)
        selected = profile.selectedModuleIds intersect allowedModules
        choices = defaultChoices + profile.choices.filterKeys { it in defaultChoices }
        wordsText = profile.words.coerceAtLeast(50).toString()
        agentName = profile.agentName
        agentRole = profile.agentRole
        personality = profile.personality
        userName = profile.userName.ifBlank { context.getString(R.string.pps_002) }
        slotOverrides = profile.slotOverrides
        sensitiveOverrides = profile.sensitiveOverrides
        obfuscation = ObfuscationLevel.fromId(profile.obfuscationId)
        manualOverride = profile.manualOverride
        manualSystem = profile.manualSystemPrompt
        manualDepth = profile.manualDepthPrompt
        manualPost = profile.manualPostHistory
        probePrompt = PromptPresetVerifier.defaultProbePrompt(scope)
        status = "已载入方案「${profile.name}」"
    }

    fun switchScope(nextScope: PresetScope) {
        val allowedModules = catalog.modulesIn(nextScope).map { it.id }.toSet()
        val defaultChoices = catalog.defaultChoicesIn(nextScope)
        val nextSelected = (selected intersect allowedModules).ifEmpty { catalog.defaultSelectedIn(nextScope) }
        val nextChoices = defaultChoices.toMutableMap().apply {
            choices.forEach { (id, idx) ->
                val group = catalog.choicesIn(nextScope).firstOrNull { it.id == id }
                if (group != null && idx in 1..group.options.size) put(id, idx)
            }
        }
        presetScope = nextScope
        selected = nextSelected
        choices = nextChoices
        manualOverride = false
        if (nextScope == PresetScope.WORK && previewTab != PreviewSlotTab.SYSTEM) {
            previewTab = PreviewSlotTab.SYSTEM
        }
        probePrompt = PromptPresetVerifier.defaultProbePrompt(nextScope)
        probeResult = null
        status = context.getString(R.string.pps_003, nextScope.label)
    }

    fun applyTemplate(template: PresetSceneTemplate) {
        val allowedModules = catalog.modulesIn(presetScope).map { it.id }.toSet()
        val defaultChoices = catalog.defaultChoicesIn(presetScope)
        selected = template.moduleIds intersect allowedModules
        choices = defaultChoices + template.choices.filterKeys { it in defaultChoices }
        wordsText = template.words.toString()
        manualOverride = false
        status = "已套用场景模板「${template.name}」"
    }

    // 导入/导出：单套预设 JSON（含三槽位 + ST 兼容）
    val presetImporter = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            coroutineScope.launch {
                runCatching { PromptPresetFiles.readText(context, uri) }
                    .onSuccess { raw ->
                        val imported = PromptPresetImporter.toPresetSlots(raw)
                        if (imported.mergedPlainText().isBlank()) {
                            status = context.getString(R.string.pps_004)
                        } else {
                            manualSystem = imported.systemPrompt
                            manualDepth = imported.depthPrompt
                            manualPost = imported.postHistoryInstructions
                            manualOverride = true
                            status = "已导入 ${imported.mergedPlainText().length} 字（支持三槽位直接编辑与应用）"
                        }
                    }
                    .onFailure { status = context.getString(R.string.pps_006, it.message) }
            }
        }
    }

    val presetExporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) {
            coroutineScope.launch {
                val json = PromptPresetComposer.exportJson(
                    catalog = effectiveCatalog,
                    selected = selected,
                    choices = choices,
                    agentName = agentName,
                    agentRole = agentRole,
                    personality = personality,
                    userName = userName,
                    words = wordsText.toIntOrNull() ?: 800,
                    promptText = effectiveSlots.systemPrompt,
                    scope = presetScope,
                    obfuscation = obfuscation,
                    depthPromptText = effectiveSlots.depthPrompt,
                    depth = effectiveSlots.depth,
                    postHistoryText = effectiveSlots.postHistoryInstructions,
                )
                runCatching { PromptPresetFiles.writeText(context, uri, json) }
                    .onSuccess { status = "已导出预设 JSON（含三槽位与 SillyTavern 兼容结构）" }
                    .onFailure { status = context.getString(R.string.pps_008, it.message) }
            }
        }
    }

    // 导入/导出：整套动态模型适配策略 JSON
    val adaptationExporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) {
            coroutineScope.launch {
                val json = adaptationJsonCodec.encodeToString(studioState)
                runCatching { PromptPresetFiles.writeText(context, uri, json) }
                    .onSuccess { status = "已导出全套模型适配策略与已存方案" }
                    .onFailure { status = "导出策略失败：${it.message}" }
            }
        }
    }

    val adaptationImporter = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            coroutineScope.launch {
                runCatching { PromptPresetFiles.readText(context, uri) }
                    .mapCatching { raw -> adaptationJsonCodec.decodeFromString<PromptPresetStudioState>(raw) }
                    .onSuccess { imported ->
                        persistStudio(imported)
                        status = "已导入模型适配策略与 ${imported.savedProfiles.size} 套方案"
                    }
                    .onFailure { status = "导入策略失败：${it.message}" }
            }
        }
    }

    MiuixScaffoldPage(
        title = context.getString(R.string.pps_009),
        onBack = onBack,
        modifier = Modifier.imePadding(),
        actions = {
            GattaTextButton(
                text = "保存",
                onClick = { saveProfileExpanded = !saveProfileExpanded },
            )
            GattaTextButton(
                text = context.getString(R.string.pps_010),
                onClick = {
                    val safeName = agentName.ifBlank { "prompt_preset" } + "_" + presetScope.id
                    presetExporter.launch("${safeName}_preset.json")
                },
            )
        },
    ) {
        // ── 顶部状态提示条 ───────────────────────────────────────────
        status?.let { message ->
            item(key = "status-banner") {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(MiuixTheme.colorScheme.primary.copy(alpha = 0.10f))
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                ) {
                    Text(
                        text = message,
                        style = MiuixTheme.textStyles.footnote2,
                        color = MiuixTheme.colorScheme.primary,
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(onClick = { status = null }, minWidth = 24.dp, minHeight = 24.dp) {
                        Icon(Icons.Rounded.Close, contentDescription = null, modifier = Modifier.size(14.dp))
                    }
                }
            }
        }

        // ── 保存新方案面板（按需展开） ────────────────────────────────
        if (saveProfileExpanded) {
            item(key = "save-profile-panel") {
                GattaPreferenceGroup(modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("保存当前组合为我的预设方案", style = MiuixTheme.textStyles.footnote1, fontWeight = FontWeight.Medium)
                        TextField(
                            value = newProfileName,
                            onValueChange = { newProfileName = it },
                            label = "方案名称（例如：Claude 沉浸剧情 / DeepSeek 写代码）",
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            GattaTextButton(
                                text = "确认保存",
                                colors = ButtonDefaults.textButtonColorsPrimary(),
                                onClick = {
                                    val cleanName = newProfileName.trim().ifBlank { "${presetScope.label}·${targetFamily.shortLabel}" }
                                    val profile = buildCurrentProfile(id = UUID.randomUUID().toString(), name = cleanName)
                                    val nextProfiles = (studioState.savedProfiles.filterNot { it.name == cleanName } + profile)
                                        .sortedByDescending { it.updatedAt }
                                    persistStudio(studioState.copy(savedProfiles = nextProfiles))
                                    newProfileName = ""
                                    saveProfileExpanded = false
                                    status = "已保存方案「$cleanName」"
                                },
                            )
                            GattaTextButton(text = "取消", onClick = { saveProfileExpanded = false })
                        }
                    }
                }
            }
        }

        // ── 1. 通道 + 场景模板 + 我的方案（首屏 10 秒配完） ───────────
        item(key = "quick-title") { GattaPreferenceGroupTitle("通道与一键场景") }
        item(key = "quick-card") {
            GattaPreferenceGroup(modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    // 作用通道
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        PresetScope.entries.forEach { option ->
                            SelectablePill(
                                label = option.label,
                                selected = presetScope == option,
                                onClick = { if (presetScope != option) switchScope(option) },
                            )
                        }
                    }
                    Text(
                        text = scopeHint(presetScope, context),
                        style = MiuixTheme.textStyles.footnote2,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                    GattaPreferenceDivider(hasLeading = false)

                    // 一键场景模板
                    Text("一键场景模板", style = MiuixTheme.textStyles.footnote2, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        PresetSceneTemplates.forScope(presetScope).forEach { tpl ->
                            SelectablePill(
                                label = tpl.name,
                                selected = selected == (tpl.moduleIds intersect catalog.modulesIn(presetScope).map { it.id }.toSet()) && !manualOverride,
                                onClick = { applyTemplate(tpl) },
                            )
                        }
                        SelectablePill(
                            label = "空白自定义",
                            selected = selected.isEmpty() && !manualOverride,
                            onClick = {
                                selected = emptySet()
                                manualOverride = false
                                status = "已清空模块，可按需勾选或直接手写"
                            },
                        )
                    }

                    // 目标模型家族
                    GattaPreferenceDivider(hasLeading = false)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = "目标模型家族",
                            style = MiuixTheme.textStyles.footnote2,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            modifier = Modifier.weight(1f),
                        )
                        activeModelSummary?.let { summary ->
                            Text(
                                text = "当前：$summary",
                                style = MiuixTheme.textStyles.footnote2,
                                color = MiuixTheme.colorScheme.primary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        ModelAdaptationFamily.entries.forEach { family ->
                            SelectablePill(
                                label = family.shortLabel,
                                selected = targetFamily == family,
                                onClick = { targetFamily = family },
                            )
                        }
                    }
                    Text(
                        text = targetFamily.summary,
                        style = MiuixTheme.textStyles.footnote2,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )

                    // 我的已存方案
                    if (studioState.savedProfiles.isNotEmpty()) {
                        GattaPreferenceDivider(hasLeading = false)
                        Text("我的预设方案", style = MiuixTheme.textStyles.footnote2, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            studioState.savedProfiles.forEach { profile ->
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier
                                        .clip(CircleShape)
                                        .background(MiuixTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f))
                                        .clickable { applyProfile(profile) }
                                        .padding(start = 12.dp, end = 6.dp, top = 5.dp, bottom = 5.dp),
                                ) {
                                    Text(
                                        text = profile.name,
                                        style = MiuixTheme.textStyles.footnote2,
                                        maxLines = 1,
                                    )
                                    Spacer(Modifier.width(4.dp))
                                    Icon(
                                        imageVector = Icons.Rounded.Close,
                                        contentDescription = "删除方案",
                                        tint = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                        modifier = Modifier
                                            .size(14.dp)
                                            .clickable {
                                                persistStudio(
                                                    studioState.copy(
                                                        savedProfiles = studioState.savedProfiles.filterNot { it.id == profile.id },
                                                    ),
                                                )
                                                status = "已删除方案「${profile.name}」"
                                            },
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // ── 2. 实时健康指标与诊断卡 ──────────────────────────────────
        item(key = "metrics-title") { GattaPreferenceGroupTitle("实时健康指标") }
        item(key = "metrics-card") {
            HealthMetricsCard(report = healthReport, scope = presetScope)
        }

        // ── 3. 运行时按模型动态适配（核心新能力，全可自定义） ─────────
        item(key = "runtime-adapt-title") { GattaPreferenceGroupTitle("运行时按模型动态适配") }
        item(key = "runtime-adapt-card") {
            GattaPreferenceGroup(modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SwitchRow(
                        title = "发请求时按当前模型自动装配",
                        summary = "同一张角色卡切不同模型时，自动把对应家族的三槽位策略动态注入内存副本，无需反复改卡",
                        checked = studioState.runtimeAdaptationEnabled,
                        onCheckedChange = { enabled ->
                            persistStudio(studioState.copy(runtimeAdaptationEnabled = enabled))
                            status = if (enabled) "已开启运行时按模型动态适配" else "已关闭运行时动态适配"
                        },
                    )
                    AnimatedVisibility(visible = studioState.runtimeAdaptationEnabled) {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            GattaPreferenceDivider(hasLeading = false)
                            SwitchRow(
                                title = "角色会话（对话）动态生效",
                                summary = "自动装配顶部语境、深度锚定（depthPrompt）与末尾回扣（postHistory）",
                                checked = studioState.applyRuntimeInDialog,
                                onCheckedChange = { persistStudio(studioState.copy(applyRuntimeInDialog = it)) },
                            )
                            SwitchRow(
                                title = "普通会话（工作）动态生效",
                                summary = "自动装配当前模型家族的工作执行风格前缀",
                                checked = studioState.applyRuntimeInWork,
                                onCheckedChange = { persistStudio(studioState.copy(applyRuntimeInWork = it)) },
                            )
                        }
                    }
                    GattaPreferenceDivider(hasLeading = false)
                    CollapsibleHeader(
                        title = "编辑「${targetFamily.shortLabel}」家族三槽位策略",
                        subtitle = if (studioState.familyAdaptations.containsKey(targetFamily.id)) "已自定义" else "内置默认",
                        expanded = adaptationExpanded,
                        onToggle = { adaptationExpanded = !adaptationExpanded },
                    )
                    AnimatedVisibility(visible = adaptationExpanded) {
                        val adapt = currentAdaptation
                        fun updateFamily(next: ModelSlotAdaptation) {
                            persistStudio(
                                studioState.copy(familyAdaptations = studioState.familyAdaptations + (targetFamily.id to next)),
                            )
                        }
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            SwitchRow(
                                title = "启用「${targetFamily.shortLabel}」适配",
                                summary = "关闭后该家族发请求与生成预览均不注入适配文本",
                                checked = adapt.enabled,
                                onCheckedChange = { updateFamily(adapt.copy(enabled = it)) },
                            )
                            TextField(
                                value = adapt.dialogSystemPrefix,
                                onValueChange = { updateFamily(adapt.copy(dialogSystemPrefix = it)) },
                                label = "对话 · 顶部语境框架（systemPrompt）",
                                minLines = 2,
                                maxLines = 6,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            TextField(
                                value = adapt.dialogDepthPrompt,
                                onValueChange = { updateFamily(adapt.copy(dialogDepthPrompt = it)) },
                                label = "对话 · 深度锚定（depthPrompt，推荐 1~2 行）",
                                minLines = 2,
                                maxLines = 4,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Text("插入深度：", style = MiuixTheme.textStyles.footnote2, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                                listOf(0, 1, 2, 3, 4).forEach { d ->
                                    SelectablePill(
                                        label = "D$d",
                                        selected = adapt.depth == d,
                                        onClick = { updateFamily(adapt.copy(depth = d)) },
                                    )
                                }
                            }
                            TextField(
                                value = adapt.dialogPostHistory,
                                onValueChange = { updateFamily(adapt.copy(dialogPostHistory = it)) },
                                label = "对话 · 历史末尾回扣（postHistoryInstructions）",
                                minLines = 2,
                                maxLines = 4,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            TextField(
                                value = adapt.workSystemPrefix,
                                onValueChange = { updateFamily(adapt.copy(workSystemPrefix = it)) },
                                label = "工作 · 执行风格前缀（普通会话）",
                                minLines = 2,
                                maxLines = 4,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                GattaTextButton(
                                    text = "恢复该家族默认",
                                    onClick = {
                                        persistStudio(
                                            studioState.copy(familyAdaptations = studioState.familyAdaptations - targetFamily.id),
                                        )
                                        status = "已恢复「${targetFamily.shortLabel}」内置默认策略"
                                    },
                                )
                            }
                        }
                    }

                    GattaPreferenceDivider(hasLeading = false)
                    CollapsibleHeader(
                        title = "按具体模型 ID 精细覆写",
                        subtitle = "${studioState.modelOverrides.size} 条",
                        expanded = modelOverrideExpanded,
                        onToggle = { modelOverrideExpanded = !modelOverrideExpanded },
                    )
                    AnimatedVisibility(visible = modelOverrideExpanded) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(
                                text = "优先级高于家族默认（支持精确模型 ID 或子串匹配，如 gemini-3.8-flash、deepseek-v4）。",
                                style = MiuixTheme.textStyles.footnote2,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            )
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                TextField(
                                    value = newOverridePattern,
                                    onValueChange = { newOverridePattern = it },
                                    label = "模型 ID 或关键词",
                                    singleLine = true,
                                    modifier = Modifier.weight(1f),
                                )
                                GattaTextButton(
                                    text = "添加",
                                    colors = ButtonDefaults.textButtonColorsPrimary(),
                                    onClick = {
                                        val key = newOverridePattern.trim()
                                        if (key.isNotEmpty()) {
                                            val seed = studioState.modelOverrides[key] ?: BuiltInModelAdaptations.defaultFor(targetFamily)
                                            persistStudio(studioState.copy(modelOverrides = studioState.modelOverrides + (key to seed)))
                                            editingOverrideKey = key
                                            newOverridePattern = ""
                                            status = "已创建模型覆写「$key」"
                                        }
                                    },
                                )
                            }
                            studioState.modelOverrides.forEach { (pattern, overrideAdapt) ->
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(MiuixTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f))
                                        .padding(10.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(
                                            text = pattern,
                                            style = MiuixTheme.textStyles.footnote1,
                                            fontWeight = FontWeight.Medium,
                                            modifier = Modifier
                                                .weight(1f)
                                                .clickable {
                                                    editingOverrideKey = if (editingOverrideKey == pattern) null else pattern
                                                },
                                        )
                                        IconButton(
                                            onClick = {
                                                persistStudio(studioState.copy(modelOverrides = studioState.modelOverrides - pattern))
                                                if (editingOverrideKey == pattern) editingOverrideKey = null
                                            },
                                            minWidth = 28.dp,
                                            minHeight = 28.dp,
                                        ) {
                                            Icon(Icons.Rounded.Delete, contentDescription = "删除覆写", modifier = Modifier.size(16.dp))
                                        }
                                    }
                                    if (editingOverrideKey == pattern) {
                                        fun saveOverride(updated: ModelSlotAdaptation) {
                                            persistStudio(studioState.copy(modelOverrides = studioState.modelOverrides + (pattern to updated)))
                                        }
                                        TextField(
                                            value = overrideAdapt.dialogSystemPrefix,
                                            onValueChange = { saveOverride(overrideAdapt.copy(dialogSystemPrefix = it)) },
                                            label = "对话顶部前缀",
                                            minLines = 2,
                                            maxLines = 4,
                                            modifier = Modifier.fillMaxWidth(),
                                        )
                                        TextField(
                                            value = overrideAdapt.dialogDepthPrompt,
                                            onValueChange = { saveOverride(overrideAdapt.copy(dialogDepthPrompt = it)) },
                                            label = "对话深度锚定",
                                            minLines = 1,
                                            maxLines = 3,
                                            modifier = Modifier.fillMaxWidth(),
                                        )
                                        TextField(
                                            value = overrideAdapt.dialogPostHistory,
                                            onValueChange = { saveOverride(overrideAdapt.copy(dialogPostHistory = it)) },
                                            label = "对话末尾回扣",
                                            minLines = 1,
                                            maxLines = 3,
                                            modifier = Modifier.fillMaxWidth(),
                                        )
                                        TextField(
                                            value = overrideAdapt.workSystemPrefix,
                                            onValueChange = { saveOverride(overrideAdapt.copy(workSystemPrefix = it)) },
                                            label = "工作执行前缀",
                                            minLines = 1,
                                            maxLines = 3,
                                            modifier = Modifier.fillMaxWidth(),
                                        )
                                    }
                                }
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                GattaTextButton(
                                    text = "导入全套策略",
                                    onClick = { adaptationImporter.launch(arrayOf("application/json", "text/plain")) },
                                )
                                GattaTextButton(
                                    text = "导出全套策略",
                                    onClick = { adaptationExporter.launch("gatta_prompt_adaptations.json") },
                                )
                            }
                        }
                    }
                }
            }
        }

        // ── 4. 模块与单选规则微调（默认折叠，紧凑横向胶囊） ──────────
        item(key = "tune-title") { GattaPreferenceGroupTitle("模块与规则微调（按需展开）") }

        // 单选规则折叠卡（去掉冗余的 target_model，因为顶部已有独立三槽位模型适配）
        val scopedChoices = catalog.choicesIn(presetScope).filterNot { it.id == "target_model" }
        if (scopedChoices.isNotEmpty()) {
            item(key = "choices-card") {
                GattaPreferenceGroup(modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        CollapsibleHeader(
                            title = "单选规则组（授权 / 人称 / 节奏 / 文风 / 格式）",
                            subtitle = "${scopedChoices.size} 组",
                            expanded = choicesExpanded,
                            onToggle = { choicesExpanded = !choicesExpanded },
                        )
                        AnimatedVisibility(visible = choicesExpanded) {
                            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                scopedChoices.forEach { choice ->
                                    CompactChoiceRow(
                                        choice = choice,
                                        selectedIndex = choices[choice.id] ?: choice.defaultIndex,
                                        onSelect = { idx ->
                                            choices = choices + (choice.id to idx)
                                            manualOverride = false
                                        },
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // 各功能模块折叠组
        val groups = effectiveCatalog.modulesIn(presetScope).map { it.group }.distinct()
        groups.forEach { group ->
            val groupModules = effectiveCatalog.modulesIn(presetScope).filter { it.group == group }
            val activeCount = groupModules.count { selected.contains(it.id) }
            val isExpanded = group in expandedGroups
            item(key = "module-group-$group") {
                GattaPreferenceGroup(modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        CollapsibleHeader(
                            title = group,
                            subtitle = "已选 $activeCount/${groupModules.size}",
                            expanded = isExpanded,
                            onToggle = {
                                expandedGroups = if (isExpanded) expandedGroups - group else expandedGroups + group
                            },
                        )
                        AnimatedVisibility(visible = isExpanded) {
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                groupModules.forEach { module ->
                                    val checked = selected.contains(module.id)
                                    SwitchRow(
                                        title = module.name,
                                        summary = module.summary,
                                        checked = checked,
                                        onCheckedChange = { nextChecked ->
                                            selected = if (nextChecked) selected + module.id else selected - module.id
                                            manualOverride = false
                                        },
                                    )
                                    if (checked && showPerModuleSlotEditor) {
                                        val currentSlot = module.slot.trim().lowercase()
                                        FlowRow(
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                            verticalArrangement = Arrangement.spacedBy(4.dp),
                                            modifier = Modifier.padding(bottom = 4.dp),
                                        ) {
                                            SlotChoices.forEach { (slotId, slotLabel) ->
                                                SelectablePill(
                                                    label = slotLabel,
                                                    selected = currentSlot == slotId,
                                                    onClick = {
                                                        slotOverrides = slotOverrides + (module.id to slotId)
                                                        manualOverride = false
                                                    },
                                                )
                                            }
                                            SelectablePill(
                                                label = if (module.sensitive) "敏感:是" else "敏感:否",
                                                selected = module.sensitive,
                                                onClick = {
                                                    sensitiveOverrides = sensitiveOverrides + (module.id to !module.sensitive)
                                                    manualOverride = false
                                                },
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // ── 5. 高级选项（基础信息覆写 / 单项槽位 / 隐藏编码，默认收起） ──
        item(key = "advanced-card") {
            GattaPreferenceGroup(modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    CollapsibleHeader(
                        title = "高级选项（身份覆写 / 槽位微调 / 隐藏编码）",
                        subtitle = if (obfuscation != ObfuscationLevel.NONE) "隐藏:${obfuscation.label}" else "默认",
                        expanded = advancedExpanded,
                        onToggle = { advancedExpanded = !advancedExpanded },
                    )
                    AnimatedVisibility(visible = advancedExpanded) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (presetScope != PresetScope.WORK) {
                                TextField(
                                    value = agentName,
                                    onValueChange = { agentName = it; manualOverride = false },
                                    label = context.getString(R.string.pps_016),
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                                TextField(
                                    value = agentRole,
                                    onValueChange = { agentRole = it; manualOverride = false },
                                    label = context.getString(R.string.pps_017),
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                                TextField(
                                    value = personality,
                                    onValueChange = { personality = it; manualOverride = false },
                                    label = context.getString(R.string.pps_018),
                                    minLines = 2,
                                    maxLines = 4,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    TextField(
                                        value = userName,
                                        onValueChange = { userName = it; manualOverride = false },
                                        label = context.getString(R.string.pps_019),
                                        singleLine = true,
                                        modifier = Modifier.weight(1f),
                                    )
                                    TextField(
                                        value = wordsText,
                                        onValueChange = { wordsText = it.filter(Char::isDigit).take(5); manualOverride = false },
                                        label = context.getString(R.string.pps_020),
                                        singleLine = true,
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                            }
                            SwitchRow(
                                title = "显示模块槽位与敏感标记",
                                summary = "开启后可在上方展开的模块里微调放置位置（顶部/深度/末尾）",
                                checked = showPerModuleSlotEditor,
                                onCheckedChange = { showPerModuleSlotEditor = it },
                            )
                            GattaPreferenceDivider(hasLeading = false)
                            Text("隐藏强度（可选，默认不隐藏）", style = MiuixTheme.textStyles.footnote2, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                ObfuscationLevel.entries.forEach { level ->
                                    SelectablePill(
                                        label = level.label,
                                        selected = obfuscation == level,
                                        onClick = {
                                            obfuscation = level
                                            manualOverride = false
                                        },
                                    )
                                }
                            }
                            Text(
                                text = obfuscation.hint,
                                style = MiuixTheme.textStyles.footnote2,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            )
                        }
                    }
                }
            }
        }

        // ── 6. 三槽位预览与一键直接应用 ──────────────────────────────
        item(key = "preview-title") { GattaPreferenceGroupTitle("三槽位预览与一键应用") }
        item(key = "preview-card") {
            GattaPreferenceGroup(modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    val visibleTabs = if (presetScope == PresetScope.WORK) {
                        listOf(PreviewSlotTab.SYSTEM)
                    } else {
                        PreviewSlotTab.entries
                    }
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        visibleTabs.forEach { tab ->
                            val badge = when (tab) {
                                PreviewSlotTab.SYSTEM -> "${healthReport.systemTokens}t"
                                PreviewSlotTab.DEPTH -> "${healthReport.depthTokens}t"
                                PreviewSlotTab.POST -> "${healthReport.postHistoryTokens}t"
                                PreviewSlotTab.MERGED -> "${healthReport.estimatedTokens}t"
                            }
                            SelectablePill(
                                label = "${tab.label} · $badge",
                                selected = previewTab == tab,
                                onClick = { previewTab = tab },
                            )
                        }
                    }

                    val activeText = when (previewTab) {
                        PreviewSlotTab.SYSTEM -> effectiveSlots.systemPrompt
                        PreviewSlotTab.DEPTH -> effectiveSlots.depthPrompt
                        PreviewSlotTab.POST -> effectiveSlots.postHistoryInstructions
                        PreviewSlotTab.MERGED -> effectiveSlots.mergedPlainText()
                    }
                    TextField(
                        value = activeText,
                        onValueChange = { edited ->
                            if (previewTab == PreviewSlotTab.MERGED) {
                                manualSystem = edited
                                manualDepth = ""
                                manualPost = ""
                                manualOverride = true
                            } else {
                                if (!manualOverride) {
                                    manualSystem = composedSlots.systemPrompt
                                    manualDepth = composedSlots.depthPrompt
                                    manualPost = composedSlots.postHistoryInstructions
                                }
                                when (previewTab) {
                                    PreviewSlotTab.SYSTEM -> manualSystem = edited
                                    PreviewSlotTab.DEPTH -> manualDepth = edited
                                    PreviewSlotTab.POST -> manualPost = edited
                                    PreviewSlotTab.MERGED -> Unit
                                }
                                manualOverride = true
                            }
                        },
                        label = if (manualOverride) "${previewTab.label}（手动编辑中）" else previewTab.label,
                        minLines = 6,
                        maxLines = 18,
                        modifier = Modifier.fillMaxWidth(),
                    )

                    if (manualOverride) {
                        GattaTextButton(
                            text = "恢复自动拼接",
                            onClick = {
                                manualOverride = false
                                status = "已恢复按当前勾选自动拼接"
                            },
                        )
                    }

                    // 一键直达应用 + 复制 + 导入导出
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (presetScope != PresetScope.WORK) {
                            GattaTextButton(
                                text = "应用到角色卡…",
                                colors = ButtonDefaults.textButtonColorsPrimary(),
                                onClick = {
                                    if (applyTargetMode == ApplyTargetMode.CHARACTER) {
                                        applyTargetMode = ApplyTargetMode.NONE
                                    } else {
                                        applyTargetMode = ApplyTargetMode.CHARACTER
                                        coroutineScope.launch {
                                            CharacterRepository.initialize(context)
                                            characters = runCatching { CharacterRepository.list() }.getOrDefault(emptyList())
                                        }
                                    }
                                },
                            )
                        }
                        if (presetScope != PresetScope.DIALOG) {
                            GattaTextButton(
                                text = "应用到服务商…",
                                colors = ButtonDefaults.textButtonColorsPrimary(),
                                onClick = {
                                    if (applyTargetMode == ApplyTargetMode.PROVIDER) {
                                        applyTargetMode = ApplyTargetMode.NONE
                                    } else {
                                        applyTargetMode = ApplyTargetMode.PROVIDER
                                        coroutineScope.launch {
                                            ProviderRepository.ensureBuiltInsMerged()
                                            providers = runCatching {
                                                ProviderRepository.allProviders().filter { it.isEnabled }
                                            }.getOrDefault(emptyList())
                                        }
                                    }
                                },
                            )
                        }
                        GattaTextButton(
                            text = "复制",
                            onClick = {
                                val text = activeText.ifBlank { effectiveSlots.mergedPlainText() }
                                if (text.isBlank()) {
                                    status = "当前槽位为空，无可复制内容"
                                } else {
                                    @Suppress("DEPRECATION")
                                    clipboardManager.setText(AnnotatedString(text))
                                    status = "已复制「${previewTab.label}」（${text.length} 字）"
                                }
                            },
                        )
                        GattaTextButton(
                            text = "导入文件",
                            onClick = {
                                presetImporter.launch(arrayOf("application/json", "text/plain", "application/octet-stream"))
                            },
                        )
                    }

                    // 展开的内联目标选择器（角色卡 / 服务商）
                    AnimatedVisibility(visible = applyTargetMode != ApplyTargetMode.NONE) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(MiuixTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f))
                                .padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text(
                                    text = if (applyTargetMode == ApplyTargetMode.CHARACTER) {
                                        "选择角色卡（三槽位分别落盘）"
                                    } else {
                                        "选择已启用模型服务商"
                                    },
                                    style = MiuixTheme.textStyles.footnote1,
                                    fontWeight = FontWeight.Medium,
                                    modifier = Modifier.weight(1f),
                                )
                                SelectablePill(
                                    label = "覆盖",
                                    selected = !applyAppendMode,
                                    onClick = { applyAppendMode = false },
                                )
                                SelectablePill(
                                    label = "追加",
                                    selected = applyAppendMode,
                                    onClick = { applyAppendMode = true },
                                )
                            }
                            if (applyTargetMode == ApplyTargetMode.CHARACTER) {
                                if (characters.isEmpty()) {
                                    Text("暂无角色卡，请先在角色页创建或导入。", style = MiuixTheme.textStyles.footnote2)
                                } else {
                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        characters.forEach { profile ->
                                            GattaTextButton(
                                                text = profile.card.name.ifBlank { "未命名角色" },
                                                onClick = {
                                                    coroutineScope.launch {
                                                        runCatching {
                                                            val card = profile.card
                                                            val nextSys = mergeApply(card.systemPrompt, effectiveSlots.systemPrompt, applyAppendMode)
                                                            val nextPost = mergeApply(card.postHistoryInstructions, effectiveSlots.postHistoryInstructions, applyAppendMode)
                                                            val nextDepthText = mergeApply(card.depthPrompt?.prompt.orEmpty(), effectiveSlots.depthPrompt, applyAppendMode)
                                                            val updatedCard = card
                                                                .withEdits(systemPrompt = nextSys, postHistoryInstructions = nextPost)
                                                                .withDepthPrompt(
                                                                    if (nextDepthText.isBlank()) null
                                                                    else CharacterDepthPrompt(nextDepthText, effectiveSlots.depth, "system"),
                                                                )
                                                            CharacterRepository.save(profile.copy(card = updatedCard))
                                                        }.onSuccess {
                                                            applyTargetMode = ApplyTargetMode.NONE
                                                            status = "已${if (applyAppendMode) "追加" else "写入"}到角色「${profile.card.name}」（含三槽位）"
                                                        }.onFailure { err ->
                                                            status = "应用到角色失败：${err.message}"
                                                        }
                                                    }
                                                },
                                            )
                                        }
                                    }
                                }
                            } else if (applyTargetMode == ApplyTargetMode.PROVIDER) {
                                if (providers.isEmpty()) {
                                    Text("暂无已启用的模型服务商。", style = MiuixTheme.textStyles.footnote2)
                                } else {
                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        providers.forEach { provider ->
                                            GattaTextButton(
                                                text = provider.name,
                                                onClick = {
                                                    coroutineScope.launch {
                                                        runCatching {
                                                            val nextPrompt = mergeApply(
                                                                provider.systemPrompt.orEmpty(),
                                                                effectiveSlots.mergedPlainText(),
                                                                applyAppendMode,
                                                            )
                                                            ProviderRepository.updateProvider(provider.withSystemPrompt(nextPrompt))
                                                        }.onSuccess {
                                                            applyTargetMode = ApplyTargetMode.NONE
                                                            status = "已${if (applyAppendMode) "追加" else "写入"}到服务商「${provider.name}」"
                                                        }.onFailure { err ->
                                                            status = "应用到服务商失败：${err.message}"
                                                        }
                                                    }
                                                },
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // ── 7. 用当前模型实测检验台（客观指标验证） ───────────────────
        item(key = "verify-title") { GattaPreferenceGroupTitle("当前模型实测检验") }
        item(key = "verify-card") {
            GattaPreferenceGroup(modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 20.dp)) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = "直接向当前已选模型发送一次隔离测试（不写入聊天记录、不调用工具），实时验证延迟、终止状态与是否出戏/漏标签。",
                        style = MiuixTheme.textStyles.footnote2,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                    TextField(
                        value = probePrompt,
                        onValueChange = { probePrompt = it },
                        label = "测试输入句",
                        minLines = 2,
                        maxLines = 4,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        GattaTextButton(
                            text = if (probeRunning) "正在试跑…" else "用当前模型试跑",
                            enabled = !probeRunning && probePrompt.isNotBlank(),
                            colors = ButtonDefaults.textButtonColorsPrimary(),
                            onClick = {
                                probeRunning = true
                                probeResult = null
                                coroutineScope.launch {
                                    val res = verifier.verify(
                                        slots = effectiveSlots,
                                        scope = presetScope,
                                        probePrompt = probePrompt,
                                    )
                                    probeResult = res
                                    probeRunning = false
                                }
                            },
                        )
                        GattaTextButton(
                            text = "重置测试句",
                            enabled = !probeRunning,
                            onClick = { probePrompt = PromptPresetVerifier.defaultProbePrompt(presetScope) },
                        )
                    }
                    probeResult?.let { result ->
                        ProbeResultView(result = result)
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun HealthMetricsCard(
    report: PromptHealthReport,
    scope: PresetScope,
) {
    val badgeColor = when (report.healthLevel) {
        PromptHealthLevel.OPTIMAL -> MiuixTheme.colorScheme.primary
        PromptHealthLevel.BALANCED -> MiuixTheme.colorScheme.secondary
        PromptHealthLevel.HEAVY -> MiuixTheme.colorScheme.error
    }
    GattaPreferenceGroup(modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(badgeColor.copy(alpha = 0.14f))
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                ) {
                    Text(
                        text = report.healthLevel.label,
                        style = MiuixTheme.textStyles.footnote2,
                        fontWeight = FontWeight.SemiBold,
                        color = badgeColor,
                    )
                }
                Text(
                    text = "${report.totalChars} 字 · 约 ${report.estimatedTokens} tokens",
                    style = MiuixTheme.textStyles.footnote1,
                    fontWeight = FontWeight.Medium,
                )
            }
            if (scope != PresetScope.WORK) {
                Text(
                    text = "槽位分布：顶部 ${report.systemTokens} tok · 深度 ${report.depthTokens} tok · 末尾 ${report.postHistoryTokens} tok",
                    style = MiuixTheme.textStyles.footnote2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
            }
            if (report.warnings.isEmpty()) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Icon(
                        imageVector = Icons.Rounded.CheckCircle,
                        contentDescription = null,
                        tint = MiuixTheme.colorScheme.primary,
                        modifier = Modifier.size(14.dp),
                    )
                    Text(
                        text = "未发现规则冲突或明显冗余",
                        style = MiuixTheme.textStyles.footnote2,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                }
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    report.warnings.forEach { warn ->
                        Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Icon(
                                imageVector = Icons.Rounded.Warning,
                                contentDescription = null,
                                tint = MiuixTheme.colorScheme.error,
                                modifier = Modifier.size(14.dp).padding(top = 2.dp),
                            )
                            Text(
                                text = warn,
                                style = MiuixTheme.textStyles.footnote2,
                                color = MiuixTheme.colorScheme.error,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ProbeResultView(result: PromptProbeResult) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(MiuixTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f))
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        val ttft = result.ttftMs?.let { "首字 ${it}ms · " }.orEmpty()
        Text(
            text = "${result.modelLabel}（${result.detectedFamily.shortLabel}） · ${ttft}总耗时 ${result.totalMs}ms · ${result.outputChars} 字（约 ${result.estimatedOutputTokens} tok）",
            style = MiuixTheme.textStyles.footnote2,
            fontWeight = FontWeight.Medium,
        )
        result.checks.forEach { check ->
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Icon(
                    imageVector = if (check.passed) Icons.Rounded.CheckCircle else Icons.Rounded.Error,
                    contentDescription = null,
                    tint = if (check.passed) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.error,
                    modifier = Modifier.size(14.dp),
                )
                Text(
                    text = "${check.name}：${check.detail}",
                    style = MiuixTheme.textStyles.footnote2,
                    color = if (check.passed) MiuixTheme.colorScheme.onSurface else MiuixTheme.colorScheme.error,
                )
            }
        }
        if (result.previewText.isNotBlank()) {
            GattaPreferenceDivider(hasLeading = false)
            Text(
                text = result.previewText,
                style = MiuixTheme.textStyles.footnote2.copy(lineHeight = 18.sp),
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CompactChoiceRow(
    choice: PresetChoice,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            text = choice.title,
            style = MiuixTheme.textStyles.footnote2,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            choice.options.forEachIndexed { idx, opt ->
                SelectablePill(
                    label = opt.label,
                    selected = selectedIndex == idx + 1,
                    onClick = { onSelect(idx + 1) },
                )
            }
        }
    }
}

@Composable
private fun SelectablePill(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val bg = if (selected) MiuixTheme.colorScheme.primary.copy(alpha = 0.16f)
    else MiuixTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
    val borderColor = if (selected) MiuixTheme.colorScheme.primary
    else MiuixTheme.colorScheme.outline.copy(alpha = 0.25f)
    val textColor = if (selected) MiuixTheme.colorScheme.primary
    else MiuixTheme.colorScheme.onSurface
    Box(
        modifier = Modifier
            .clip(CircleShape)
            .background(bg)
            .border(0.75.dp, borderColor, CircleShape)
            .clickable(onClick = onClick)
            .padding(horizontal = 11.dp, vertical = 6.dp),
    ) {
        Text(
            text = label,
            style = MiuixTheme.textStyles.footnote2,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            color = textColor,
            maxLines = 1,
        )
    }
}

@Composable
private fun CollapsibleHeader(
    title: String,
    subtitle: String,
    expanded: Boolean,
    onToggle: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onToggle)
            .padding(vertical = 2.dp),
    ) {
        Text(
            text = title,
            style = MiuixTheme.textStyles.footnote1,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = subtitle,
            style = MiuixTheme.textStyles.footnote2,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            modifier = Modifier.padding(end = 4.dp),
        )
        Icon(
            imageVector = if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
            contentDescription = null,
            tint = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            modifier = Modifier.size(18.dp),
        )
    }
}

@Composable
private fun SwitchRow(
    title: String,
    summary: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
            Text(text = title, style = MiuixTheme.textStyles.footnote1)
            if (summary.isNotBlank()) {
                Text(
                    text = summary,
                    style = MiuixTheme.textStyles.footnote2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
            }
        }
        GattaSwitch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

private fun scopeHint(scope: PresetScope, context: android.content.Context): String = when (scope) {
    PresetScope.DIALOG -> context.getString(R.string.pps_043)
    PresetScope.WORK -> context.getString(R.string.pps_044)
    PresetScope.ALL -> context.getString(R.string.pps_045)
}

private fun mergeApply(existing: String, incoming: String, append: Boolean): String {
    val cleanIncoming = incoming.trim()
    val cleanExisting = existing.trim()
    if (!append) return cleanIncoming
    if (cleanIncoming.isEmpty()) return cleanExisting
    if (cleanExisting.isEmpty()) return cleanIncoming
    if (cleanExisting.contains(cleanIncoming)) return cleanExisting
    return "$cleanExisting\n\n$cleanIncoming"
}

private fun ProviderSetting.withSystemPrompt(prompt: String): ProviderSetting = when (this) {
    is OpenAiCompatibleProviderSetting -> copy(systemPrompt = prompt)
    is AnthropicProviderSetting -> copy(systemPrompt = prompt)
    is GeminiProviderSetting -> copy(systemPrompt = prompt)
    is CustomProviderSetting -> copy(systemPrompt = prompt)
}

private val SlotChoices: List<Pair<String, String>> = listOf(
    "" to "自动",
    "prefix" to "顶部",
    "depth" to "深度",
    "suffix" to "末尾",
)
