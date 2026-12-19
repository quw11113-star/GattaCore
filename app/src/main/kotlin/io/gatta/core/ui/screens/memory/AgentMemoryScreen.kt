package io.gatta.core.ui.screens.memory

import io.gatta.core.AppStrings
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import io.gatta.core.ui.components.InstrumentMotion
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Notes
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.gatta.core.R
import io.gatta.core.agent.memory.MemoryLayer
import io.gatta.core.agent.memory.MemoryPrunePlan
import io.gatta.core.ui.components.GattaCard
import io.gatta.core.ui.components.GattaPreference
import io.gatta.core.ui.components.GattaPreferenceDefaults
import io.gatta.core.ui.components.GattaPreferenceDivider
import io.gatta.core.ui.components.GattaPreferenceGroup
import io.gatta.core.ui.components.GattaSwitchPreference
import io.gatta.core.ui.components.GattaTextButton
import io.gatta.core.ui.components.GattaWindowDialog
import io.gatta.core.ui.components.MiuixDialogActions
import io.gatta.core.ui.components.MiuixScaffold
import io.gatta.core.ui.layout.horizontalCutoutPadding
import io.gatta.core.ui.markdown.MarkdownTone
import io.gatta.core.ui.markdown.StaticMarkdown
import io.gatta.core.ui.model.AgentMemoryAction
import io.gatta.core.ui.model.AgentMemoryUiState
import java.text.NumberFormat
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.InfiniteProgressIndicator
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.squircle.squircleSurface
import top.yukonga.miuix.kmp.theme.MiuixTheme

private enum class MemoryViewMode { Preview, Edit }

/**
 * 记忆页：顶部是开关与预算，下方 MEMORY.md 以“文档”形式占满剩余高度。
 * 默认渲染 Markdown 便于阅读，切到编辑后是无边框的整页编辑区；只有存在未保存修改时才浮出保存栏。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AgentMemoryScreen(
    state: AgentMemoryUiState,
    onAction: (AgentMemoryAction) -> Unit,
) {
    var showClearDialog by remember { mutableStateOf(false) }
    var mode by rememberSaveable { mutableStateOf<MemoryViewMode?>(null) }
    // 首次读到内容前不决定模式：空记忆直接进入编辑，已有内容先给出可读的预览。
    LaunchedEffect(state.isLoading) {
        if (!state.isLoading && mode == null) {
            mode = if (state.savedContent.isBlank()) MemoryViewMode.Edit else MemoryViewMode.Preview
        }
    }
    val currentMode = mode ?: MemoryViewMode.Preview
    val imeVisible = WindowInsets.isImeVisible

    MiuixScaffold(
        title = stringResource(R.string.ui_memory_b55ff5),
        onBack = { onAction(AgentMemoryAction.NavigateBack) },
        actions = {
            IconButton(
                onClick = { showClearDialog = true },
                enabled = !state.isLoading && !state.isSaving && state.draft.isNotEmpty(),
            ) {
                Icon(
                    imageVector = Icons.Rounded.DeleteOutline,
                    contentDescription = stringResource(R.string.ui_clear_all_memory_a43bd3),
                    tint = if (!state.isLoading && state.draft.isNotEmpty()) {
                        MiuixTheme.colorScheme.onSurface
                    } else {
                        MiuixTheme.colorScheme.disabledOnSurface
                    },
                )
            }
        },
    ) { paddingValues, scrollBehavior, sidePadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .horizontalCutoutPadding()
                .padding(top = paddingValues.calculateTopPadding())
                .padding(horizontal = sidePadding)
                .imePadding()
                .navigationBarsPadding(),
        ) {
            // 键盘弹出时收起设置区，把有限高度全部让给正在编辑的文档。
            AnimatedVisibility(
                visible = !imeVisible,
                enter = fadeIn(tween(180, easing = InstrumentMotion.Emphasized)) + expandVertically(tween(220, easing = InstrumentMotion.Emphasized)),
                exit = fadeOut(tween(120, easing = InstrumentMotion.EmphasizedAccelerate)) + shrinkVertically(tween(180, easing = InstrumentMotion.EmphasizedAccelerate)),
            ) {
                // 设置区封顶在屏幕高度的 42%：内容再多也自己滚，绝不挤掉下面的文档卡片。
                // 之前这里不限高又不滚动，分层卡片一加就让 weight(1f) 的文档区被压成 0。
                val settingsScroll = rememberScrollState()
                val settingsMaxHeight = LocalConfiguration.current.screenHeightDp.dp * 0.42f
                Column(
                    modifier = Modifier
                        .heightIn(max = settingsMaxHeight)
                        .verticalScroll(settingsScroll),
                ) {
                    MemorySettingsGroup(state = state, onAction = onAction)
                    MemoryLayersCard(state = state, onAction = onAction)
                }
            }
            MemoryDocumentCard(
                state = state,
                mode = currentMode,
                onModeChange = { mode = it },
                onDraftChange = { onAction(AgentMemoryAction.DraftChanged(it)) },
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = GattaPreferenceDefaults.SidePadding),
            )
            MemorySaveBar(
                state = state,
                onDiscard = { onAction(AgentMemoryAction.DraftChanged(state.savedContent)) },
                onSave = { onAction(AgentMemoryAction.Save) },
            )
            Spacer(Modifier.height(12.dp))
        }
    }

    if (showClearDialog) {
        GattaWindowDialog(
            show = true,
            title = stringResource(R.string.ui_clear_all_memory_a43bd3),
            summary = stringResource(R.string.ui_the_entire_contents_of_memory_md_will_be_deleted_and_83a8ac),
            onDismissRequest = { showClearDialog = false },
        ) {
            MiuixDialogActions(
                confirmText = stringResource(R.string.memory_clear),
                destructive = true,
                confirmEnabled = !state.isSaving,
                onCancel = { showClearDialog = false },
                onConfirm = {
                    showClearDialog = false
                    onAction(AgentMemoryAction.Clear)
                },
            )
        }
    }

    state.notice?.let { notice ->
        GattaWindowDialog(
            show = true,
            title = stringResource(R.string.ui_memory_b55ff5),
            summary = notice,
            onDismissRequest = { onAction(AgentMemoryAction.DismissNotice) },
        ) {
            GattaTextButton(
                text = stringResource(R.string.ui_knew_cb63c6),
                onClick = { onAction(AgentMemoryAction.DismissNotice) },
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun MemorySettingsGroup(
    state: AgentMemoryUiState,
    onAction: (AgentMemoryAction) -> Unit,
) {
    GattaPreferenceGroup(
        modifier = Modifier
            .padding(horizontal = GattaPreferenceDefaults.SidePadding)
            .padding(top = 8.dp, bottom = GattaPreferenceDefaults.GroupSpacing),
    ) {
        GattaSwitchPreference(
            title = stringResource(R.string.ui_enable_memory_4b69b7),
            summary = stringResource(R.string.ui_after_closing_no_memory_will_be_injected_and_the_mod_db3d23),
            checked = state.enabled,
            enabled = !state.isLoading,
            onCheckedChange = { onAction(AgentMemoryAction.ToggleEnabled(it)) },
        )
        GattaPreferenceDivider(hasLeading = false)
        GattaPreference(
            title = stringResource(R.string.ui_core_memory_injection_budget_48b5d5),
            summary = stringResource(R.string.memory_budget_summary, formatNumber(state.coreBudgetChars)),
        )
    }
}

/**
 * 分层卡片：四层的条目数与字符数 + 容量策略状态。
 *
 * 记忆文件不是一个整体字符串：核心层会被注入、不能自动淘汰；情境记忆与检索档案按需召回、
 * 超限时最旧先淘汰。这里把这件事显式画出来，用户才知道「哪些内容会被清理」。
 */
@Composable
private fun MemoryLayersCard(
    state: AgentMemoryUiState,
    onAction: (AgentMemoryAction) -> Unit,
) {
    var showPruneDialog by remember { mutableStateOf(false) }
    val colors = MiuixTheme.colorScheme
    val layout = state.layout
    val plan = state.prunePlan

    GattaPreferenceGroup(
        modifier = Modifier
            .padding(horizontal = GattaPreferenceDefaults.SidePadding)
            .padding(bottom = GattaPreferenceDefaults.GroupSpacing),
    ) {
        MemoryLayerRow(
            title = AppStrings.get(R.string.ams_000),
            summary = AppStrings.get(R.string.ams_001),
            entries = layout?.entriesOf(MemoryLayer.CORE)?.size ?: 0,
            chars = layout?.chars(MemoryLayer.CORE) ?: 0,
            highlighted = true,
        )
        GattaPreferenceDivider(hasLeading = false)
        MemoryLayerRow(
            title = AppStrings.get(R.string.ams_002),
            summary = AppStrings.get(R.string.ams_003),
            entries = layout?.entriesOf(MemoryLayer.EPISODIC)?.size ?: 0,
            chars = layout?.chars(MemoryLayer.EPISODIC) ?: 0,
        )
        GattaPreferenceDivider(hasLeading = false)
        MemoryLayerRow(
            title = AppStrings.get(R.string.ams_004),
            summary = AppStrings.get(R.string.ams_005),
            entries = layout?.entriesOf(MemoryLayer.REFERENCE)?.size ?: 0,
            chars = layout?.chars(MemoryLayer.REFERENCE) ?: 0,
        )
        GattaPreferenceDivider(hasLeading = false)
        MemoryLayerRow(
            title = AppStrings.get(R.string.ams_006),
            summary = AppStrings.get(R.string.ams_007),
            entries = layout?.entriesOf(MemoryLayer.OTHER)?.size ?: 0,
            chars = layout?.chars(MemoryLayer.OTHER) ?: 0,
        )
        GattaPreferenceDivider(hasLeading = false)
        GattaPreference(
            title = AppStrings.get(R.string.ams_008),
            summary = when {
                state.isLoading -> AppStrings.get(R.string.ams_009)
                plan == null || !plan.changed -> AppStrings.get(R.string.ams_010)
                else -> AppStrings.get(R.string.ams_011, plan.steps.size, plan.charsBefore - plan.charsAfter)
            },
        )
        if (plan != null && plan.changed && !state.hasUnsavedChanges) {
            GattaPreferenceDivider(hasLeading = false)
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(enabled = state.canPrune) { showPruneDialog = true }
                    .padding(horizontal = 16.dp, vertical = 14.dp),
            ) {
                Text(
                    text = if (state.isSaving) AppStrings.get(R.string.ams_012) else AppStrings.get(R.string.ams_013),
                    style = MiuixTheme.textStyles.body2,
                    fontWeight = FontWeight.Medium,
                    color = if (state.canPrune) colors.primary else colors.disabledOnSurface,
                )
            }
        }
    }

    if (showPruneDialog && plan != null) {
        GattaWindowDialog(
            show = true,
            title = AppStrings.get(R.string.ams_014),
            summary = pruneSummary(plan),
            onDismissRequest = { showPruneDialog = false },
        ) {
            MiuixDialogActions(
                confirmText = AppStrings.get(R.string.ams_015),
                destructive = true,
                confirmEnabled = !state.isSaving,
                onCancel = { showPruneDialog = false },
                onConfirm = {
                    showPruneDialog = false
                    onAction(AgentMemoryAction.Prune)
                },
            )
        }
    }
}

/** 一行「层名 + 条目数/字符数」；核心层用主色以示不可淘汰。 */
@Composable
private fun MemoryLayerRow(
    title: String,
    summary: String,
    entries: Int,
    chars: Int,
    highlighted: Boolean = false,
) {
    val colors = MiuixTheme.colorScheme
    GattaPreference(
        title = title,
        summary = summary,
        endActions = {
            Text(
                text = AppStrings.get(R.string.ams_016, entries, formatNumber(chars)),
                style = MiuixTheme.textStyles.footnote2,
                color = if (highlighted) colors.primary else colors.onSurfaceVariantSummary,
            )
        },
    )
}

/** 弹窗里逐条列出将被删除的条目，并把「核心记忆一条不动」写清楚。 */
private fun pruneSummary(plan: MemoryPrunePlan): String {
    val head = AppStrings.get(R.string.ams_017, plan.steps.size, plan.charsBefore - plan.charsAfter) +
        AppStrings.get(R.string.ams_018, plan.charsAfter)
    val listed = plan.steps.take(6).joinToString("\n") { step ->
        AppStrings.get(R.string.ams_019, step.heading, step.charCount)
    }
    val more = if (plan.steps.size > 6) AppStrings.get(R.string.ams_020, plan.steps.size - 6) else ""
    return head + "\n\n" + listed + more
}

/** 文档卡片：标题栏承载文件名、体积与预览/编辑切换，正文区占满卡片剩余高度并独立滚动。 */
@Composable
private fun MemoryDocumentCard(
    state: AgentMemoryUiState,
    mode: MemoryViewMode,
    onModeChange: (MemoryViewMode) -> Unit,
    onDraftChange: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MiuixTheme.colorScheme
    val overLimit = state.draftBytes > state.maxBytes
    GattaCard(modifier = modifier.fillMaxWidth(), insideMargin = PaddingValues(0.dp)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 10.dp, top = 12.dp, bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.Notes,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
                tint = colors.primary,
            )
            Spacer(Modifier.width(8.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "MEMORY.md",
                    style = MiuixTheme.textStyles.body2,
                    fontWeight = FontWeight.Medium,
                    color = colors.onSurface,
                )
                Text(
                    text = "${formatBytes(state.draftBytes)} / ${formatBytes(state.maxBytes)}",
                    style = MiuixTheme.textStyles.footnote2,
                    color = if (overLimit) colors.error else colors.onSurfaceVariantSummary,
                )
            }
            MemoryModeSwitch(mode = mode, enabled = !state.isLoading, onModeChange = onModeChange)
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(0.5.dp)
                .background(colors.dividerLine),
        )
        Box(modifier = Modifier.fillMaxWidth().weight(1f)) {
            when {
                state.isLoading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    InfiniteProgressIndicator(size = 24.dp)
                }
                else -> Crossfade(targetState = mode, label = "memory_mode") { current ->
                    when (current) {
                        MemoryViewMode.Preview -> MemoryPreview(
                            content = state.draft,
                            onStartEditing = { onModeChange(MemoryViewMode.Edit) },
                        )
                        MemoryViewMode.Edit -> MemoryEditor(
                            value = state.draft,
                            enabled = !state.isSaving,
                            onValueChange = onDraftChange,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun MemoryPreview(content: String, onStartEditing: () -> Unit) {
    if (content.isBlank()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .clickable(onClick = onStartEditing)
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Text(
                text = stringResource(R.string.memory_empty_title),
                style = MiuixTheme.textStyles.body1,
                fontWeight = FontWeight.Medium,
                color = MiuixTheme.colorScheme.onSurface,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = stringResource(R.string.ui_core_memory_user_name_long_term_preferences_aa6ff9),
                style = MiuixTheme.textStyles.body2,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
        }
        return
    }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 14.dp),
    ) {
        StaticMarkdown(content = content, tone = MarkdownTone.Answer, modifier = Modifier.fillMaxWidth())
    }
}

/** 无边框整页编辑：与卡片同色，不再嵌一层灰色输入框；点到空白处也能把光标落进正文。 */
@Composable
private fun MemoryEditor(
    value: String,
    enabled: Boolean,
    onValueChange: (String) -> Unit,
) {
    val colors = MiuixTheme.colorScheme
    val focusRequester = remember { FocusRequester() }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .clickable(interactionSource = null, indication = null) { focusRequester.requestFocus() }
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 14.dp),
    ) {
        if (value.isEmpty()) {
            Text(
                text = stringResource(R.string.ui_core_memory_user_name_long_term_preferences_aa6ff9),
                style = MemoryTextStyle(),
                color = colors.onSurfaceVariantSummary,
            )
        }
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            enabled = enabled,
            textStyle = MemoryTextStyle().copy(color = colors.onSurface),
            cursorBrush = SolidColor(colors.primary),
            modifier = Modifier
                .fillMaxWidth()
                .focusRequester(focusRequester),
        )
    }
}

@Composable
private fun MemoryTextStyle() = MiuixTheme.textStyles.body2.copy(lineHeight = 22.sp)

/** 轻量分段切换：两个选项常驻可见，选中项用浮起的胶囊表示，比整行 TabRow 更贴合卡片标题栏。 */
@Composable
private fun MemoryModeSwitch(
    mode: MemoryViewMode,
    enabled: Boolean,
    onModeChange: (MemoryViewMode) -> Unit,
) {
    val colors = MiuixTheme.colorScheme
    Row(
        modifier = Modifier
            .squircleSurface(color = colors.surfaceContainerHigh, cornerRadius = 12.dp)
            .padding(3.dp),
    ) {
        MemoryViewMode.entries.forEach { option ->
            val selected = option == mode
            val background by animateColorAsState(
                if (selected) colors.surface else colors.surfaceContainerHigh,
                animationSpec = InstrumentMotion.soft(),
                label = "memory_mode_tab",
            )
            Box(
                modifier = Modifier
                    .squircleSurface(color = background, cornerRadius = 9.dp)
                    .clickable(enabled = enabled && !selected) { onModeChange(option) }
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = stringResource(
                        if (option == MemoryViewMode.Preview) R.string.memory_mode_preview else R.string.memory_mode_edit,
                    ),
                    style = MiuixTheme.textStyles.footnote1,
                    fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal,
                    color = if (selected) colors.onSurface else colors.onSurfaceVariantSummary,
                )
            }
        }
    }
}

/** 有未保存修改或超限时才出现：左侧说明状态，右侧放弃与保存，避免常驻一个灰掉的保存按钮。 */
@Composable
private fun MemorySaveBar(
    state: AgentMemoryUiState,
    onDiscard: () -> Unit,
    onSave: () -> Unit,
) {
    val overLimit = state.draftBytes > state.maxBytes
    AnimatedVisibility(
        visible = !state.isLoading && (state.hasUnsavedChanges || state.isSaving),
        enter = fadeIn(tween(180, easing = InstrumentMotion.Emphasized)) + expandVertically(tween(220, easing = InstrumentMotion.Emphasized), expandFrom = Alignment.Top),
        exit = fadeOut(tween(120, easing = InstrumentMotion.EmphasizedAccelerate)) + shrinkVertically(tween(180, easing = InstrumentMotion.EmphasizedAccelerate), shrinkTowards = Alignment.Top),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = GattaPreferenceDefaults.SidePadding)
                .padding(top = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(modifier = Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(6.dp)
                        .background(
                            if (overLimit) MiuixTheme.colorScheme.error else MiuixTheme.colorScheme.primary,
                            CircleShape,
                        ),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = stringResource(if (overLimit) R.string.memory_over_limit else R.string.memory_unsaved_changes),
                    style = MiuixTheme.textStyles.footnote1,
                    color = if (overLimit) MiuixTheme.colorScheme.error else MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    maxLines = 2,
                )
            }
            GattaTextButton(
                text = stringResource(R.string.memory_discard),
                enabled = !state.isSaving,
                onClick = onDiscard,
                minHeight = 40.dp,
                cornerRadius = 20.dp,
                insideMargin = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            )
            GattaTextButton(
                text = stringResource(if (state.isSaving) R.string.memory_saving else R.string.memory_save),
                enabled = state.canSave,
                onClick = onSave,
                minHeight = 40.dp,
                cornerRadius = 20.dp,
                insideMargin = PaddingValues(horizontal = 20.dp, vertical = 8.dp),
                colors = ButtonDefaults.textButtonColorsPrimary(),
            )
        }
    }
}

private fun formatBytes(bytes: Int): String = when {
    bytes < 1_024 -> "$bytes B"
    bytes < 1_024 * 1_024 -> "%.1f KiB".format(bytes / 1_024.0)
    bytes % (1_024 * 1_024) == 0 -> "${bytes / (1_024 * 1_024)} MiB"
    else -> "%.2f MiB".format(bytes / (1_024.0 * 1_024.0))
}

private fun formatNumber(value: Int): String = NumberFormat.getIntegerInstance().format(value)
