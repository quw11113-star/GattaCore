package io.gatta.core.ui.screens.settings

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Contrast
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.annotation.StringRes
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.gatta.core.GattaApp
import io.gatta.core.R
import io.gatta.core.agent.tool.ToolSafetyGatePrefs
import io.gatta.core.agent.tool.ToolSafetyPolicy
import io.gatta.core.config.Prefs
import io.gatta.core.data.model.MAX_BODY_FONT_SIZE
import io.gatta.core.data.model.MIN_BODY_FONT_SIZE
import io.gatta.core.data.model.ReadingPreset
import io.gatta.core.data.model.ReadingSettings
import io.gatta.core.data.repository.ReadingSettingsRepository
import io.gatta.core.ui.components.GattaPreferenceDivider
import io.gatta.core.ui.components.GattaPreferenceGroup
import io.gatta.core.ui.components.GattaPreferenceGroupTitle
import io.gatta.core.ui.components.GattaWindowDialog
import io.gatta.core.ui.components.DotMatrixState
import io.gatta.core.ui.components.DotMatrixStore
import io.gatta.core.ui.components.DotMatrixStudioDialog
import io.gatta.core.ui.components.HighResDotMatrixCanvas
import io.gatta.core.ui.components.InstrumentCard
import io.gatta.core.ui.components.InstrumentElevation
import io.gatta.core.ui.components.InstrumentHairlineDivider
import io.gatta.core.ui.components.InstrumentHairlineSweep
import io.gatta.core.ui.components.InstrumentSurfaceMode
import io.gatta.core.ui.components.InstrumentSurfaceStore
import io.gatta.core.ui.components.InstrumentTextFieldBox
import io.gatta.core.ui.components.InstrumentToggleSwitch
import io.gatta.core.ui.components.InstrumentType
import io.gatta.core.ui.components.LocalInstrumentPalette
import io.gatta.core.ui.components.MiuixScaffoldPage
import io.gatta.core.ui.components.NavigationSearchField
import io.gatta.core.ui.components.instrumentSurface
import io.gatta.core.ui.components.navigationSearchMatches
import kotlin.math.roundToInt
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Slider
import top.yukonga.miuix.kmp.basic.Text

internal enum class SettingsNavSection(val titleRes: Int, val summaryRes: Int = 0) {
    Pinned(R.string.nav_frequent),
    Conversation(R.string.nav_chat_group, R.string.nav_chat_group_hint),
    Appearance(R.string.nav_language_group, R.string.nav_language_group_hint),
    Tools(R.string.nav_tools_group, R.string.nav_tools_group_hint),
    Safety(R.string.nav_safety_group, R.string.nav_safety_group_hint),
    Device(R.string.nav_device_group, R.string.nav_device_group_hint),
    Advanced(R.string.nav_advanced_group, R.string.nav_advanced_group_hint),
    Extras(R.string.nav_extras_group, R.string.nav_extras_group_hint),
    Support(R.string.nav_support_group, R.string.nav_support_group_hint),
}

internal class SettingsNavEntry(
    val id: String,
    val section: SettingsNavSection,
    val title: String,
    val keywords: String,
    val content: @Composable () -> Unit,
)

/**
 * SettingsScreen 传入的实时仪器概览数据（均具默认值，保持调用方零破坏兼容）。
 */
internal data class SettingsDeckHeroState(
    val providerSummary: String = "",
    val rootGranted: Boolean = false,
    val accessibilityGranted: Boolean = false,
    val overlayGranted: Boolean = false,
    val onOpenModels: () -> Unit = {},
    val onOpenImageGen: () -> Unit = {},
    val onOpenAppearance: () -> Unit = {},
    val onOpenReading: () -> Unit = {},
    val onOpenVoice: () -> Unit = {},
    val onOpenPrivilege: () -> Unit = {},
    val onOpenAccessibility: () -> Unit = {},
    val onOpenOverlay: () -> Unit = {},
)

/**
 * 无抽屉直觉 Bento 仪表台设置中心：
 * - 零折叠抽屉：全部设置项按领域平铺呈现，一眼扫清；
 * - 顶部横向领域切片 + 全局秒搜，支持在「全部平铺」与「单领域聚焦」间一触切换；
 * - 顶部 Bento 直控区直接调节三态表皮、16×16 点阵工坊、高危 0.6s 物理门控与试测台、
 *   默认深度思考、自动上下文压缩以及阅读正文字号。
 */
@Composable
internal fun SettingsNavigation(
    entries: List<SettingsNavEntry>,
    onBack: () -> Unit,
    listState: LazyListState,
    heroState: SettingsDeckHeroState = SettingsDeckHeroState(),
) {
    val context = LocalContext.current
    val palette = LocalInstrumentPalette.current
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()

    LaunchedEffect(context) {
        DotMatrixStore.init(context)
        ToolSafetyGatePrefs.isDialogGateEnabled(context)
        io.gatta.core.agent.subagent.AgentCollabStore.init(context)
    }

    var query by rememberSaveable { mutableStateOf("") }
    // null 表示「全部」平铺展开；非空表示只聚焦该领域
    var activeDomainName by rememberSaveable { mutableStateOf<String?>(null) }
    var showMatrixStudio by remember { mutableStateOf(false) }
    var showSafetyTester by remember { mutableStateOf(false) }

    val activeDomain = remember(activeDomainName) {
        SettingsNavSection.entries.firstOrNull { it.name == activeDomainName }
    }
    val searching = query.isNotBlank()

    // 真实本地偏好与阅读设置（原地直调即时同步）
    val agentPrefs = remember { Prefs.localAgentPreferences() }
    val defaultThinking = Prefs.Keys.BOOLEAN_DEFAULTS[Prefs.Keys.AGENT_THINKING_ENABLED] ?: true
    val defaultCompact = Prefs.Keys.BOOLEAN_DEFAULTS[Prefs.Keys.AGENT_AUTO_COMPACTION_ENABLED] ?: true
    var thinkingEnabled by remember(agentPrefs) {
        mutableStateOf(agentPrefs?.getBoolean(Prefs.Keys.AGENT_THINKING_ENABLED, defaultThinking) ?: defaultThinking)
    }
    var autoCompactionEnabled by remember(agentPrefs) {
        mutableStateOf(agentPrefs?.getBoolean(Prefs.Keys.AGENT_AUTO_COMPACTION_ENABLED, defaultCompact) ?: defaultCompact)
    }
    DisposableEffect(agentPrefs) {
        val target = agentPrefs ?: return@DisposableEffect onDispose {}
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { sp, key ->
            when (key) {
                Prefs.Keys.AGENT_THINKING_ENABLED ->
                    thinkingEnabled = sp.getBoolean(Prefs.Keys.AGENT_THINKING_ENABLED, defaultThinking)
                Prefs.Keys.AGENT_AUTO_COMPACTION_ENABLED ->
                    autoCompactionEnabled = sp.getBoolean(Prefs.Keys.AGENT_AUTO_COMPACTION_ENABLED, defaultCompact)
            }
        }
        target.registerOnSharedPreferenceChangeListener(listener)
        onDispose { target.unregisterOnSharedPreferenceChangeListener(listener) }
    }

    val readingSettings by ReadingSettingsRepository.settingsFlow()
        .collectAsState(initial = ReadingSettings())
    var fontSizeDraft by remember(readingSettings.bodyFontSize) {
        mutableFloatStateOf(readingSettings.bodyFontSize)
    }

    fun writeAgentBool(key: String, value: Boolean) {
        val sp = agentPrefs ?: return
        if (runCatching { sp.edit().putBoolean(key, value).commit() }.getOrDefault(false)) {
            if (key == Prefs.Keys.AGENT_THINKING_ENABLED) thinkingEnabled = value
            if (key == Prefs.Keys.AGENT_AUTO_COMPACTION_ENABLED) autoCompactionEnabled = value
            Prefs.reconcileAgentPreferences(GattaApp.serviceInstance)
        }
    }

    val pinned = remember(entries) { entries.filter { it.section == SettingsNavSection.Pinned } }
    val groups = remember(entries) {
        SettingsNavSection.entries
            .filterNot { it == SettingsNavSection.Pinned }
            .mapNotNull { section ->
                val rows = entries.filter { it.section == section }
                if (rows.isEmpty()) null else section to rows
            }
    }
    val visibleGroups = remember(groups, activeDomain) {
        if (activeDomain == null) groups else groups.filter { it.first == activeDomain }
    }
    val matches = remember(entries, query, searching) {
        if (!searching) emptyList()
        else entries
            .filter { navigationSearchMatches(query, it.title, it.keywords) }
            .sortedByDescending { it.title.contains(query.trim(), ignoreCase = true) }
    }

    val showAllOr = { target: SettingsNavSection -> activeDomain == null || activeDomain == target }

    MiuixScaffoldPage(
        title = "CONTROL DECK",
        onBack = onBack,
        listState = listState,
        compactTitle = true,
        actions = {
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(9.dp))
                    .background(palette.surface)
                    .border(0.75.dp, palette.lineSubtle, RoundedCornerShape(9.dp))
                    .clickable {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        InstrumentSurfaceStore.cycle(context)
                    }
                    .padding(horizontal = 9.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Contrast,
                    contentDescription = stringResource(R.string.instrument_switch_surface),
                    modifier = Modifier.size(14.dp),
                    tint = palette.accent,
                )
                Text(
                    text = InstrumentSurfaceStore.mode.name,
                    style = InstrumentType.monoBadge,
                    color = palette.textPrimary,
                )
            }
        },
    ) {
        // 1. 顶部秒搜框
        item(key = "deck-search") {
            NavigationSearchField(
                value = query,
                onValueChange = { query = it },
                label = stringResource(R.string.nav_settings_search),
                modifier = Modifier.padding(horizontal = 16.dp).padding(top = 4.dp, bottom = 10.dp),
            )
        }

        // 2. 横向领域切片条（零抽屉：全部默认平铺，点切片瞬间聚焦）
        if (!searching) {
            item(key = "deck-domain-rail") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp)
                        .padding(bottom = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                ) {
                    DomainChip(
                        label = stringResource(R.string.settings_domain_all),
                        selected = activeDomain == null,
                        onClick = { activeDomainName = null },
                    )
                    groups.forEach { (section, _) ->
                        DomainChip(
                            label = stringResource(section.shortLabelRes()),
                            selected = activeDomain == section,
                            onClick = {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                activeDomainName = if (activeDomain == section) null else section.name
                            },
                        )
                    }
                }
            }
        }

        if (searching) {
            item(key = "deck-search-title") {
                GattaPreferenceGroupTitle("MATCHES · ${matches.size}")
            }
            if (matches.isEmpty()) {
                item(key = "deck-search-empty") {
                    InstrumentCard(modifier = Modifier.padding(horizontal = 16.dp)) {
                        Box(
                            modifier = Modifier.fillMaxWidth().padding(vertical = 24.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = stringResource(R.string.nav_no_results),
                                style = InstrumentType.label,
                                color = palette.textMuted,
                            )
                        }
                    }
                }
            } else {
                item(key = "deck-search-results") { SettingsEntryCard(matches) }
            }
        } else {
            // =================================================================
            // 3. 主力推理引擎 Bento 大卡 + 快捷直控（全部 / 对话域）
            // =================================================================
            if (showAllOr(SettingsNavSection.Conversation)) {
                item(key = "bento-engine-hero") {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp)
                            .padding(bottom = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        // 主力模型网关卡片
                        if (heroState.providerSummary.isNotBlank()) {
                            val shape = RoundedCornerShape(20.dp)
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .instrumentSurface(
                                        shape = shape,
                                        elevation = InstrumentElevation.Raised,
                                    )
                                    .clickable(onClick = heroState.onOpenModels),
                            ) {
                                InstrumentHairlineSweep(active = true)
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 14.dp, vertical = 13.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = "ACTIVE MODEL GATEWAY",
                                            style = InstrumentType.monoBadge,
                                            color = palette.accent,
                                        )
                                        Spacer(Modifier.height(3.dp))
                                        Text(
                                            text = heroState.providerSummary,
                                            style = InstrumentType.cardTitle,
                                            color = palette.textPrimary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Spacer(Modifier.height(2.dp))
                                        Text(
                                            text = stringResource(R.string.settings_deck_gateway_hint),
                                            style = InstrumentType.caption,
                                            color = palette.textMuted,
                                            maxLines = 1,
                                        )
                                    }
                                    Spacer(Modifier.width(8.dp))
                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(10.dp))
                                            .background(palette.code)
                                            .border(0.75.dp, palette.lineSubtle, RoundedCornerShape(10.dp))
                                            .padding(horizontal = 10.dp, vertical = 6.dp),
                                    ) {
                                        Text(
                                            text = stringResource(R.string.instrument_action_manage_arrow),
                                            style = InstrumentType.caption.copy(fontWeight = FontWeight.SemiBold),
                                            color = palette.accent,
                                        )
                                    }
                                }
                            }
                        }

                        // 原地直控硬件开关：默认深度思考 + 自动上下文压缩
                        if (agentPrefs != null) {
                            InstrumentCard(contentPadding = 14.dp) {
                                BentoSwitchLine(
                                    title = stringResource(R.string.ui_deep_thinking_enabled_by_default_c032d6),
                                    subtitle = stringResource(R.string.settings_deck_thinking_summary),
                                    checked = thinkingEnabled,
                                    onCheckedChange = { writeAgentBool(Prefs.Keys.AGENT_THINKING_ENABLED, it) },
                                )
                                Spacer(Modifier.height(10.dp))
                                InstrumentHairlineDivider(horizontalInset = 0.dp)
                                Spacer(Modifier.height(10.dp))
                                BentoSwitchLine(
                                    title = stringResource(R.string.settings_auto_compaction),
                                    subtitle = stringResource(R.string.settings_deck_compaction_summary),
                                    checked = autoCompactionEnabled,
                                    onCheckedChange = { writeAgentBool(Prefs.Keys.AGENT_AUTO_COMPACTION_ENABLED, it) },
                                )
                            }
                        }
                    }
                }
            }

            // =================================================================
            // 4. 高频 2×2 Bento 入口瓷砖（仅「全部」视图展示）
            // =================================================================
            if (activeDomain == null && pinned.isNotEmpty()) {
                item(key = "bento-pinned-grid") {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp)
                            .padding(bottom = 14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            BentoShortcutTile(
                                badge = "IMG",
                                title = stringResource(R.string.settings_deck_tile_image_gen),
                                subtitle = stringResource(R.string.settings_deck_tile_image_gen_sub),
                                onClick = heroState.onOpenImageGen,
                                modifier = Modifier.weight(1f),
                            )
                            BentoShortcutTile(
                                badge = "VOICE",
                                title = stringResource(R.string.nav_voice),
                                subtitle = stringResource(R.string.settings_deck_tile_voice_sub),
                                onClick = heroState.onOpenVoice,
                                modifier = Modifier.weight(1f),
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            // 活体 16×16 点阵屏工坊直达砖
                            Row(
                                modifier = Modifier
                                    .weight(1f)
                                    .instrumentSurface(
                                        shape = RoundedCornerShape(18.dp),
                                        elevation = InstrumentElevation.Raised,
                                    )
                                    .clickable {
                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        showMatrixStudio = true
                                    }
                                    .padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(38.dp)
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(Color(0xFF07080A))
                                        .border(0.75.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(10.dp))
                                        .padding(2.dp),
                                ) {
                                    HighResDotMatrixCanvas(
                                        state = DotMatrixStore.liveState,
                                        resolution = DotMatrixStore.resolution,
                                        colorMode = DotMatrixStore.colorMode,
                                        ditherEnabled = DotMatrixStore.ditherEnabled,
                                        contrast = DotMatrixStore.contrast,
                                        customAnimation = DotMatrixStore.resolveCustomFor(DotMatrixStore.liveState),
                                        idleUseDoge = DotMatrixStore.idleUseDoge,
                                        modifier = Modifier.fillMaxSize(),
                                    )
                                }
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = stringResource(R.string.settings_deck_tile_dot_matrix),
                                        style = InstrumentType.rowTitle.copy(fontSize = 13.sp, fontWeight = FontWeight.SemiBold),
                                        color = palette.textPrimary,
                                        maxLines = 1,
                                    )
                                    Text(
                                        text = "${DotMatrixStore.resolution.label} · GIF",
                                        style = InstrumentType.monoCaption,
                                        color = palette.accent,
                                        maxLines = 1,
                                    )
                                }
                            }

                            BentoShortcutTile(
                                badge = "STYLE",
                                title = stringResource(R.string.nav_appearance),
                                subtitle = stringResource(R.string.settings_deck_tile_appearance_sub),
                                onClick = heroState.onOpenAppearance,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }
            }

            // =================================================================
            // 5. 安全放行 0.6s 物理门控卡 + 3 列权限实时健康灯（全部 / 安全域）
            // =================================================================
            if (showAllOr(SettingsNavSection.Safety)) {
                item(key = "bento-safety-deck") {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp)
                            .padding(bottom = 14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        InstrumentCard(highlighted = ToolSafetyGatePrefs.enabledState) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Shield,
                                        contentDescription = null,
                                        modifier = Modifier.size(15.dp),
                                        tint = palette.accent,
                                    )
                                    Text(
                                        text = "SYSTEM SAFETY GATE · 0.6S",
                                        style = InstrumentType.monoBadge,
                                        color = palette.accent,
                                    )
                                }
                                Text(
                                    text = stringResource(R.string.settings_deck_safety_tester_btn),
                                    style = InstrumentType.monoCaption.copy(fontWeight = FontWeight.SemiBold),
                                    color = palette.accent,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(palette.accentSoft)
                                        .clickable { showSafetyTester = true }
                                        .padding(horizontal = 8.dp, vertical = 4.dp),
                                )
                            }
                            Spacer(Modifier.height(8.dp))
                            BentoSwitchLine(
                                title = stringResource(R.string.settings_deck_safety_gate_title),
                                subtitle = stringResource(R.string.settings_deck_safety_gate_sub),
                                checked = ToolSafetyGatePrefs.enabledState,
                                onCheckedChange = { ToolSafetyGatePrefs.setDialogGateEnabled(context, it) },
                            )
                        }

                        // 3 列系统权限实时绿灯条
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            PermissionStatusTile(
                                tag = "ROOT",
                                value = if (heroState.rootGranted) "UID 0" else stringResource(R.string.status_unauthorized),
                                ok = heroState.rootGranted,
                                onClick = heroState.onOpenPrivilege,
                                modifier = Modifier.weight(1f),
                            )
                            PermissionStatusTile(
                                tag = stringResource(R.string.settings_deck_perm_accessibility),
                                value = if (heroState.accessibilityGranted) stringResource(R.string.settings_deck_perm_connected) else stringResource(R.string.settings_deck_perm_not_enabled),
                                ok = heroState.accessibilityGranted,
                                onClick = heroState.onOpenAccessibility,
                                modifier = Modifier.weight(1f),
                            )
                            PermissionStatusTile(
                                tag = stringResource(R.string.settings_deck_perm_overlay),
                                value = if (heroState.overlayGranted) stringResource(R.string.status_authorized) else stringResource(R.string.status_unauthorized),
                                ok = heroState.overlayGranted,
                                onClick = heroState.onOpenOverlay,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }
            }

            // =================================================================
            // 5.5 群聊与子智能体控制面板（显眼 Bento 卡片，位于全部 / 工具域）
            // =================================================================
            if (showAllOr(SettingsNavSection.Tools)) {
                item(key = "bento-collab-control-panel") {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp)
                            .padding(bottom = 14.dp),
                    ) {
                        InstrumentCard(highlighted = true, contentPadding = 14.dp) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                    Text(
                                        text = stringResource(R.string.settings_deck_collab_header),
                                        style = InstrumentType.sectionHeader.copy(fontSize = 11.sp),
                                        color = palette.accent,
                                    )
                                    Text(
                                        text = stringResource(R.string.settings_deck_collab_isolation),
                                        style = InstrumentType.caption,
                                        color = palette.ok,
                                    )
                            }
                            Spacer(Modifier.height(10.dp))
                            BentoSwitchLine(
                                title = stringResource(R.string.settings_deck_collab_radar_title),
                                subtitle = stringResource(R.string.settings_deck_collab_radar_sub),
                                checked = io.gatta.core.agent.subagent.AgentCollabStore.backgroundRadarState,
                                onCheckedChange = {
                                    io.gatta.core.agent.subagent.AgentCollabStore
                                        .setBackgroundRadarEnabled(context, it)
                                },
                            )
                            Spacer(Modifier.height(10.dp))
                            InstrumentHairlineDivider(horizontalInset = 0.dp)
                            Spacer(Modifier.height(10.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = stringResource(R.string.settings_deck_collab_default_mode),
                                    style = InstrumentType.rowTitle.copy(fontSize = 13.sp),
                                    color = palette.textPrimary,
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    listOf(
                                        io.gatta.core.agent.subagent.GroupChatMode.LEAD to
                                            stringResource(R.string.settings_deck_collab_mode_lead),
                                        io.gatta.core.agent.subagent.GroupChatMode.PEER to
                                            stringResource(R.string.settings_deck_collab_mode_peer),
                                    ).forEach { (mode, label) ->
                                        val sel = io.gatta.core.agent.subagent.AgentCollabStore.defaultGroupModeState == mode
                                        Text(
                                            text = label,
                                            style = InstrumentType.caption.copy(
                                                fontWeight = if (sel) FontWeight.SemiBold else FontWeight.Medium,
                                            ),
                                            color = if (sel) Color.White else palette.textSecondary,
                                            modifier = Modifier
                                                .clip(CircleShape)
                                                .background(if (sel) palette.accent else palette.code)
                                                .border(
                                                    0.75.dp,
                                                    if (sel) palette.accent else palette.lineSubtle,
                                                    CircleShape,
                                                )
                                                .clickable {
                                                    io.gatta.core.agent.subagent.AgentCollabStore
                                                        .setDefaultGroupMode(context, mode)
                                                }
                                                .padding(horizontal = 10.dp, vertical = 5.dp),
                                        )
                                    }
                                }
                            }
                            Spacer(Modifier.height(10.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = stringResource(R.string.settings_deck_collab_peer_count),
                                    style = InstrumentType.caption,
                                    color = palette.textSecondary,
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    listOf(2, 3, 4).forEach { cnt ->
                                        val sel = io.gatta.core.agent.subagent.AgentCollabStore.defaultPeerCountState == cnt
                                        Text(
                                            text = stringResource(R.string.settings_deck_collab_peer_count_item, cnt),
                                            style = InstrumentType.caption.copy(
                                                fontWeight = if (sel) FontWeight.SemiBold else FontWeight.Medium,
                                            ),
                                            color = if (sel) Color.White else palette.textSecondary,
                                            modifier = Modifier
                                                .clip(CircleShape)
                                                .background(if (sel) palette.accent else palette.code)
                                                .clickable {
                                                    io.gatta.core.agent.subagent.AgentCollabStore
                                                        .setDefaultPeerCount(context, cnt)
                                                }
                                                .padding(horizontal = 8.dp, vertical = 4.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // =================================================================
            // 6. 三态表皮直选器 + 阅读字号实时滑块（全部 / 外观域）
            // =================================================================
            if (showAllOr(SettingsNavSection.Appearance)) {
                item(key = "bento-surface-deck") {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp)
                            .padding(bottom = 14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        BentoSurfaceSwatchRow(
                            current = InstrumentSurfaceStore.mode,
                            onSelect = { mode ->
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                InstrumentSurfaceStore.set(context, mode)
                            },
                        )

                        InstrumentCard(contentPadding = 14.dp) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = stringResource(R.string.settings_deck_font_size_label),
                                    style = InstrumentType.caption,
                                    color = palette.textSecondary,
                                )
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Text(
                                        text = "${fontSizeDraft.roundToInt()} sp",
                                        style = InstrumentType.monoBody.copy(fontWeight = FontWeight.Bold),
                                        color = palette.accent,
                                    )
                                    Text(
                                        text = stringResource(R.string.instrument_action_typography_arrow),
                                        style = InstrumentType.caption.copy(fontWeight = FontWeight.SemiBold),
                                        color = palette.textMuted,
                                        modifier = Modifier.clickable(onClick = heroState.onOpenReading),
                                    )
                                }
                            }
                            Slider(
                                value = fontSizeDraft.coerceIn(MIN_BODY_FONT_SIZE, MAX_BODY_FONT_SIZE),
                                onValueChange = { fontSizeDraft = it },
                                valueRange = MIN_BODY_FONT_SIZE..MAX_BODY_FONT_SIZE,
                                onValueChangeFinished = {
                                    val committed = fontSizeDraft
                                    scope.launch {
                                        ReadingSettingsRepository.update { cur ->
                                            cur.copy(bodyFontSize = committed, preset = ReadingPreset.CUSTOM)
                                        }
                                    }
                                },
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                }
            }

            // =================================================================
            // 7. 全平铺所有设置分组（彻底移除折叠抽屉，直接直观展示全部原生项）
            // =================================================================
            visibleGroups.forEachIndexed { idx, (section, rows) ->
                val ordinal = (idx + 1).toString().padStart(2, '0')
                item(key = "flat-head-${section.name}") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 20.dp, end = 20.dp, top = 6.dp, bottom = 6.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "$ordinal · ${stringResource(section.titleRes)}",
                            style = InstrumentType.sectionHeader,
                            color = palette.textMuted,
                        )
                        Text(
                            text = "${rows.size} ITEMS",
                            style = InstrumentType.monoCaption,
                            color = palette.textMuted,
                        )
                    }
                }
                item(key = "flat-card-${section.name}") {
                    SettingsEntryCard(rows)
                }
            }
        }
    }

    // 原地打开 16×16 点阵屏工坊
    DotMatrixStudioDialog(
        visible = showMatrixStudio,
        currentState = DotMatrixStore.liveState,
        onDismiss = { showMatrixStudio = false },
    )

    // 原地打开高危命令判定规则试测台（使用安全短路空靶样本，绝不真执行）
    SafetyPolicyTesterDialog(
        visible = showSafetyTester,
        context = context,
        onDismiss = { showSafetyTester = false },
    )
}

@Composable
private fun DomainChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val palette = LocalInstrumentPalette.current
    Text(
        text = label,
        style = InstrumentType.label.copy(
            fontSize = 11.5.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
        ),
        color = if (selected) Color.White else palette.textSecondary,
        maxLines = 1,
        modifier = Modifier
            .clip(CircleShape)
            .background(if (selected) palette.accent else palette.surface)
            .border(
                width = 0.75.dp,
                color = if (selected) palette.accent else palette.lineSubtle,
                shape = CircleShape,
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 13.dp, vertical = 6.dp),
    )
}

@Composable
private fun BentoShortcutTile(
    badge: String,
    title: String,
    subtitle: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalInstrumentPalette.current
    Column(
        modifier = modifier
            .instrumentSurface(
                shape = RoundedCornerShape(18.dp),
                elevation = InstrumentElevation.Raised,
            )
            .clickable(onClick = onClick)
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(text = badge, style = InstrumentType.monoBadge, color = palette.accent)
            Icon(
                imageVector = Icons.Rounded.ChevronRight,
                contentDescription = null,
                modifier = Modifier.size(14.dp),
                tint = palette.textMuted,
            )
        }
        Text(
            text = title,
            style = InstrumentType.rowTitle.copy(fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold),
            color = palette.textPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = subtitle,
            style = InstrumentType.caption,
            color = palette.textMuted,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun PermissionStatusTile(
    tag: String,
    value: String,
    ok: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalInstrumentPalette.current
    Column(
        modifier = modifier
            .instrumentSurface(
                shape = RoundedCornerShape(16.dp),
                elevation = InstrumentElevation.Raised,
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 11.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(text = tag, style = InstrumentType.caption, color = palette.textMuted)
            Box(
                modifier = Modifier
                    .size(6.dp)
                    .clip(CircleShape)
                    .background(if (ok) palette.ok else palette.accent),
            )
        }
        Text(
            text = value,
            style = InstrumentType.monoBody.copy(fontSize = 12.sp, fontWeight = FontWeight.Bold),
            color = if (ok) palette.ok else palette.textPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun BentoSurfaceSwatchRow(
    current: InstrumentSurfaceMode,
    onSelect: (InstrumentSurfaceMode) -> Unit,
) {
    val palette = LocalInstrumentPalette.current
    val items = listOf(
        Triple(
            InstrumentSurfaceMode.INK,
            stringResource(R.string.instrument_surface_ink),
            stringResource(R.string.instrument_surface_ink_desc_deep),
        ),
        Triple(
            InstrumentSurfaceMode.PAPER,
            stringResource(R.string.instrument_surface_paper),
            stringResource(R.string.instrument_surface_paper_desc),
        ),
        Triple(
            InstrumentSurfaceMode.VEIL,
            stringResource(R.string.instrument_surface_veil_short),
            stringResource(R.string.instrument_surface_veil_desc_short),
        ),
    )
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items.forEach { (mode, title, desc) ->
            val selected = mode == current
            Column(
                modifier = Modifier
                    .weight(1f)
                    .instrumentSurface(
                        shape = RoundedCornerShape(16.dp),
                        elevation = InstrumentElevation.Raised,
                        borderColor = if (selected) palette.accent.copy(alpha = 0.65f) else null,
                    )
                    .clickable { onSelect(mode) }
                    .padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(18.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .then(
                            when (mode) {
                                InstrumentSurfaceMode.INK -> Modifier.background(Color(0xFF0C0D0F))
                                InstrumentSurfaceMode.PAPER -> Modifier.background(Color(0xFFF5F3EE))
                                InstrumentSurfaceMode.VEIL -> Modifier.background(
                                    Brush.horizontalGradient(
                                        listOf(Color(0xFF3A4F86), Color(0xFF141824)),
                                    ),
                                )
                            },
                        )
                        .border(0.5.dp, palette.lineStrong, RoundedCornerShape(6.dp)),
                )
                Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                    Text(
                        text = title,
                        style = InstrumentType.label.copy(fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold),
                        color = if (selected) palette.accent else palette.textPrimary,
                        maxLines = 1,
                    )
                    Text(
                        text = desc,
                        style = InstrumentType.caption.copy(fontSize = 10.sp),
                        color = palette.textMuted,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

@Composable
private fun BentoSwitchLine(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    val palette = LocalInstrumentPalette.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onCheckedChange(!checked) },
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
            Text(
                text = title,
                style = InstrumentType.rowTitle.copy(fontSize = 13.5.sp),
                color = palette.textPrimary,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = subtitle,
                style = InstrumentType.caption.copy(lineHeight = 15.sp),
                color = palette.textMuted,
            )
        }
        InstrumentToggleSwitch(
            checked = checked,
            onCheckedChange = onCheckedChange,
        )
    }
}

@Composable
private fun SafetyPolicyTesterDialog(
    visible: Boolean,
    context: Context,
    onDismiss: () -> Unit,
) {
    if (!visible) return
    val palette = LocalInstrumentPalette.current
    var sampleCmd by remember {
        mutableStateOf("false && dd if=/dev/zero of=/dev/block/gatta_dummy_999 bs=1 count=1")
    }
    val assessment = remember(sampleCmd) {
        ToolSafetyPolicy.assessShellCommand(sampleCmd)
    }
    val samples = listOf(
        stringResource(R.string.safety_tester_sample_root) to "su -c id && dumpsys battery",
        stringResource(R.string.safety_tester_sample_tmp) to "rm -rf /data/local/tmp/cache_test",
        stringResource(R.string.safety_tester_sample_dd_bak) to "dd if=/dev/block/by-name/boot_a of=/data/local/tmp/bak.img",
        stringResource(R.string.safety_tester_sample_rm_sys) to "false && rm -rf /system/gatta_dummy_999",
        stringResource(R.string.safety_tester_sample_dd_disk) to "false && dd if=/dev/zero of=/dev/block/gatta_dummy_999 bs=1 count=1",
    )

    GattaWindowDialog(
        show = true,
        title = stringResource(R.string.safety_tester_title),
        summary = stringResource(R.string.safety_tester_summary),
        onDismissRequest = onDismiss,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                samples.forEach { (label, cmd) ->
                    Text(
                        text = label,
                        style = InstrumentType.monoCaption,
                        color = palette.textPrimary,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(palette.code)
                            .border(0.75.dp, palette.lineSubtle, RoundedCornerShape(8.dp))
                            .clickable { sampleCmd = cmd }
                            .padding(horizontal = 9.dp, vertical = 5.dp),
                    )
                }
            }

            InstrumentTextFieldBox(
                value = sampleCmd,
                onValueChange = { sampleCmd = it },
                placeholder = stringResource(R.string.safety_tester_placeholder),
                singleLine = false,
            )

            if (assessment != null) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(palette.accentSoft)
                        .border(0.9.dp, palette.accent, RoundedCornerShape(12.dp))
                        .padding(11.dp),
                    verticalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    Text(
                        text = stringResource(R.string.safety_tester_blocked_header, assessment.severity.badge),
                        style = InstrumentType.monoBadge,
                        color = palette.accent,
                    )
                    Text(
                        text = assessment.riskTitle,
                        style = InstrumentType.rowTitle.copy(fontSize = 13.sp, fontWeight = FontWeight.SemiBold),
                        color = palette.textPrimary,
                    )
                    Text(
                        text = assessment.reason,
                        style = InstrumentType.monoCaption,
                        color = palette.textSecondary,
                    )
                }
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(palette.ok.copy(alpha = 0.14f))
                        .border(0.9.dp, palette.ok, RoundedCornerShape(12.dp))
                        .padding(11.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = stringResource(R.string.safety_tester_safe_header),
                        style = InstrumentType.monoBadge,
                        color = palette.ok,
                    )
                    Text(
                        text = stringResource(R.string.safety_tester_safe_desc),
                        style = InstrumentType.monoCaption,
                        color = palette.textSecondary,
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
            ) {
                Text(
                    text = stringResource(R.string.action_close),
                    style = InstrumentType.label.copy(fontWeight = FontWeight.SemiBold),
                    color = palette.accent,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(onClick = onDismiss)
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                )
            }
        }
    }
}

@StringRes
private fun SettingsNavSection.shortLabelRes(): Int = when (this) {
    SettingsNavSection.Pinned -> R.string.settings_domain_pinned
    SettingsNavSection.Conversation -> R.string.settings_domain_conversation
    SettingsNavSection.Appearance -> R.string.settings_domain_appearance
    SettingsNavSection.Tools -> R.string.settings_domain_tools
    SettingsNavSection.Safety -> R.string.settings_domain_safety
    SettingsNavSection.Device -> R.string.settings_domain_device
    SettingsNavSection.Advanced -> R.string.settings_domain_advanced
    SettingsNavSection.Extras -> R.string.settings_domain_extras
    SettingsNavSection.Support -> R.string.settings_domain_support
}

@Composable
private fun SettingsEntryCard(entries: List<SettingsNavEntry>) {
    GattaPreferenceGroup { SettingsEntryRows(entries) }
}

@Composable
private fun SettingsEntryRows(entries: List<SettingsNavEntry>) {
    entries.forEachIndexed { index, entry ->
        key(entry.id) {
            if (index > 0) GattaPreferenceDivider(hasLeading = false)
            entry.content()
        }
    }
}
