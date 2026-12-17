package io.gatta.core.ui.components

import io.gatta.core.AppStrings
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Contrast
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Flag
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.gatta.core.R
import io.gatta.core.agent.model.AgentFileReferencePromptCodec
import io.gatta.core.agent.overlay.toolDisplayName
import io.gatta.core.data.model.ReasoningEffort
import io.gatta.core.data.repository.SpeechSettingsRepository
import io.gatta.core.ui.markdown.MarkdownTone
import io.gatta.core.ui.markdown.StaticMarkdown
import io.gatta.core.ui.markdown.StreamingMarkdown
import io.gatta.core.ui.markdown.StreamingMarkdownState
import io.gatta.core.ui.model.AgentChatMessageUi
import io.gatta.core.ui.model.AgentContextUsageUi
import io.gatta.core.ui.model.AgentMessageUi
import io.gatta.core.ui.model.AgentModelPickerUiState
import io.gatta.core.ui.model.PendingFileReferenceUi
import io.gatta.core.ui.model.PendingImageUi
import io.gatta.core.ui.model.QueuedMessageUi
import io.gatta.core.ui.model.ThinkingMessageUi
import io.gatta.core.ui.model.ToolActivityMessageUi
import io.gatta.core.ui.model.ToolActivityStatusUi
import io.gatta.core.ui.model.ToolSummaryMessageUi
import io.gatta.core.ui.model.UserMessageUi
import io.gatta.core.ui.voice.SpeechDictationButton
import io.gatta.core.ui.voice.SpeechInputFeedback
import io.gatta.core.ui.voice.SpeechReadAloudButton
import io.gatta.core.ui.voice.rememberSpeechInput
import kotlin.math.roundToInt
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.DropdownImpl
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.ListPopupColumn
import top.yukonga.miuix.kmp.basic.ListPopupDefaults
import top.yukonga.miuix.kmp.basic.PopupPositionProvider
import top.yukonga.miuix.kmp.basic.RichTooltip
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TooltipAnchorPosition
import top.yukonga.miuix.kmp.basic.TooltipBox
import top.yukonga.miuix.kmp.basic.TooltipDefaults
import top.yukonga.miuix.kmp.basic.rememberTooltipState
import top.yukonga.miuix.kmp.theme.LocalDismissState
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.window.WindowListPopup

// =============================================================================
// 1. 精密仪器设计令牌（三套克制表皮：曜黑 INK / 素纸 PAPER / 壁纸轻纱 VEIL）
// =============================================================================

enum class InstrumentSurfaceMode {
    INK,
    PAPER,
    VEIL,
}

data class InstrumentPalette(
    val mode: InstrumentSurfaceMode,
    val canvas: Color,
    val surface: Color,
    val elevated: Color,
    val code: Color,
    val headerBg: Color,
    val dockBg: Color,
    val lineSubtle: Color,
    val lineStrong: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    val textMuted: Color,
    val accent: Color,
    val accentSoft: Color,
    val ok: Color,
    val veilOverlay: Color,
)

object InstrumentPalettes {
    val Ink = InstrumentPalette(
        mode = InstrumentSurfaceMode.INK,
        canvas = Color(0xFF0C0D0F),
        surface = Color(0xFF14161A),
        elevated = Color(0xFF1B1E24),
        code = Color(0xFF090A0C),
        headerBg = Color(0xD60C0D0F),
        dockBg = Color(0xE814161A),
        lineSubtle = Color(0x14FFFFFF),
        lineStrong = Color(0x2BFFFFFF),
        textPrimary = Color(0xFFF2F3F5),
        textSecondary = Color(0xFF989EA8),
        textMuted = Color(0xFF5C626D),
        accent = Color(0xFFFF4D2D),
        accentSoft = Color(0x24FF4D2D),
        ok = Color(0xFF28C878),
        veilOverlay = Color.Transparent,
    )

    val Paper = InstrumentPalette(
        mode = InstrumentSurfaceMode.PAPER,
        canvas = Color(0xFFF5F3EE),
        surface = Color(0xFFECE9E1),
        elevated = Color(0xFFFFFFFF),
        code = Color(0xFFE5E1D8),
        headerBg = Color(0xDCF5F3EE),
        dockBg = Color(0xEBFFFFFF),
        lineSubtle = Color(0x17141413),
        lineStrong = Color(0x2E141413),
        textPrimary = Color(0xFF151618),
        textSecondary = Color(0xFF5A5D64),
        textMuted = Color(0xFF93969E),
        accent = Color(0xFFE03E1A),
        accentSoft = Color(0x1AE03E1A),
        ok = Color(0xFF159957),
        veilOverlay = Color.Transparent,
    )

    val Veil = InstrumentPalette(
        mode = InstrumentSurfaceMode.VEIL,
        canvas = Color.Transparent,
        surface = Color(0xB312151C),
        elevated = Color(0xDB181C25),
        code = Color(0xBF0A0C10),
        headerBg = Color(0xAB0C0F15),
        dockBg = Color(0xCC12151C),
        lineSubtle = Color(0x22FFFFFF),
        lineStrong = Color(0x3BFFFFFF),
        textPrimary = Color(0xFFF7F8FA),
        textSecondary = Color(0xFFC1C7D2),
        textMuted = Color(0xFF828A99),
        accent = Color(0xFFFF5738),
        accentSoft = Color(0x2EFF5738),
        ok = Color(0xFF34D399),
        veilOverlay = Color(0xBD0B0D12),
    )

    fun forMode(mode: InstrumentSurfaceMode): InstrumentPalette = when (mode) {
        InstrumentSurfaceMode.INK -> Ink
        InstrumentSurfaceMode.PAPER -> Paper
        InstrumentSurfaceMode.VEIL -> Veil
    }
}

val LocalInstrumentPalette = compositionLocalOf { InstrumentPalettes.Ink }

private val MonoMetaStyle = TextStyle(
    fontFamily = FontFamily.Monospace,
    fontSize = 10.sp,
    fontWeight = FontWeight.Medium,
    letterSpacing = 1.1.sp,
    fontFeatureSettings = "tnum",
)

private val MonoLabelStyle = TextStyle(
    fontFamily = FontFamily.Monospace,
    fontSize = 11.sp,
    fontWeight = FontWeight.Medium,
    fontFeatureSettings = "tnum",
)

@Composable
internal fun InstrumentThemeHost(
    mode: InstrumentSurfaceMode,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val palette = remember(mode) { InstrumentPalettes.forMode(mode) }
    CompositionLocalProvider(LocalInstrumentPalette provides palette) {
        Box(
            modifier = modifier
                .fillMaxSize()
                .background(if (mode == InstrumentSurfaceMode.VEIL) palette.veilOverlay else palette.canvas),
        ) {
            content()
        }
    }
}

// =============================================================================
// 2. 高精 16×16 实时语义点阵与 GIF 工坊已迁移至同包 InstrumentDotMatrixEngine.kt
// =============================================================================

// =============================================================================
// 3. 极简仪器顶栏（内置 statusBarsPadding 防止与状态栏重叠）
// =============================================================================

@Composable
internal fun InstrumentChatTopBar(
    agentTitle: String,
    modelSubtitle: String,
    isStreaming: Boolean,
    surfaceMode: InstrumentSurfaceMode,
    onCycleSurfaceMode: () -> Unit,
    onOpenConversationPane: () -> Unit,
    modifier: Modifier = Modifier,
    homeCharacter: RoleplayChatUi? = null,
    onOpenCharacter: () -> Unit = {},
    actions: @Composable RowScope.() -> Unit,
) {
    val palette = LocalInstrumentPalette.current
    val context = LocalContext.current
    // 仅顶栏副标题放大到 11sp：MonoMetaStyle 在别处仍按 10sp 使用，不改全局定义。
    val topBarMetaStyle = remember { MonoMetaStyle.copy(fontSize = 11.sp) }
    var showMatrixStudio by remember { mutableStateOf(false) }
    LaunchedEffect(context) { DotMatrixStore.init(context) }
    val liveMatrixState = DotMatrixStore.liveState
    val effectiveMatrixState = when {
        liveMatrixState != DotMatrixState.IDLE -> liveMatrixState
        isStreaming -> DotMatrixState.RUNNING
        else -> DotMatrixState.IDLE
    }
    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(palette.headerBg)
            .statusBarsPadding(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(58.dp)
                .padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            LiveDotMatrixCore(
                state = effectiveMatrixState,
                onPulseClick = { showMatrixStudio = true },
            )
            Spacer(Modifier.width(8.dp))

            Row(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(10.dp))
                    .clickable(onClick = if (homeCharacter != null) onOpenCharacter else onOpenConversationPane)
                    .padding(horizontal = 4.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (homeCharacter != null) {
                    CharacterAvatar(
                        name = homeCharacter.characterName,
                        avatarPath = homeCharacter.avatarPath,
                        size = 26.dp,
                        shape = CircleShape,
                    )
                    Spacer(Modifier.width(8.dp))
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = (homeCharacter?.characterName ?: agentTitle).uppercase(),
                        style = TextStyle(
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 0.8.sp,
                        ),
                        color = palette.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        Text(
                            text = modelSubtitle,
                            style = topBarMetaStyle,
                            color = palette.textSecondary,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        Text(
                            text = "/",
                            style = topBarMetaStyle,
                            color = palette.textMuted,
                            maxLines = 1,
                            softWrap = false,
                        )
                        Text(
                            text = when {
                                effectiveMatrixState != DotMatrixState.IDLE -> effectiveMatrixState.tag
                                isStreaming -> "RUNNING"
                                else -> "READY"
                            },
                            style = topBarMetaStyle,
                            maxLines = 1,
                            softWrap = false,
                            color = when (effectiveMatrixState) {
                                DotMatrixState.IDLE, DotMatrixState.SUCCESS -> palette.ok
                                else -> palette.accent
                            },
                        )
                    }
                }
            }

            IconButton(
                onClick = onCycleSurfaceMode,
                minWidth = 40.dp,
                minHeight = 40.dp,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Contrast,
                    contentDescription = stringResource(R.string.chat_topbar_action_switch_surface, surfaceMode.name),
                    modifier = Modifier.size(18.dp),
                    tint = palette.textSecondary,
                )
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                content = actions,
            )
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(0.5.dp)
                .background(palette.lineSubtle),
        )
    }
    DotMatrixStudioDialog(
        visible = showMatrixStudio,
        currentState = effectiveMatrixState,
        onDismiss = { showMatrixStudio = false },
    )
}

// =============================================================================
// 4. 编年体手稿消息条目（无气泡 · 全高贯通左侧引导竖线）
// =============================================================================

@Composable
internal fun InstrumentUserEntry(
    turnIndex: Int,
    message: UserMessageUi,
    actionsEnabled: Boolean,
    isEditing: Boolean,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalInstrumentPalette.current
    @Suppress("DEPRECATION")
    val clipboardManager = LocalClipboardManager.current
    val haptic = LocalHapticFeedback.current
    val tooltipState = rememberTooltipState(isPersistent = true)
    val visiblePrompt = remember(message.content) {
        AgentFileReferencePromptCodec.parse(message.content)
    }
    val ordinal = remember(turnIndex) { turnIndex.toString().padStart(2, '0') }
    val guideColor = if (isEditing) palette.accent else palette.lineStrong

    LaunchedEffect(actionsEnabled) {
        if (!actionsEnabled) tooltipState.dismiss()
    }

    TooltipBox(
        positionProvider = TooltipDefaults.rememberTooltipPositionProvider(
            positioning = TooltipAnchorPosition.Below,
        ),
        tooltip = {
            RichTooltip(insideMargin = PaddingValues(horizontal = 8.dp, vertical = 6.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    InstrumentTooltipAction(Icons.Rounded.ContentCopy, stringResource(R.string.ui_copy_4edd1d)) {
                        @Suppress("DEPRECATION")
                        clipboardManager.setText(AnnotatedString(message.content))
                        haptic.performHapticFeedback(HapticFeedbackType.Confirm)
                        tooltipState.dismiss()
                    }
                    InstrumentTooltipAction(Icons.Rounded.Edit, stringResource(R.string.ui_edit_a7f814)) {
                        tooltipState.dismiss()
                        onEdit()
                    }
                    InstrumentTooltipAction(Icons.Rounded.Delete, stringResource(R.string.ui_delete_3755f5)) {
                        tooltipState.dismiss()
                        onDelete()
                    }
                }
            }
        },
        state = tooltipState,
        focusable = true,
        enableUserInput = actionsEnabled,
    ) {
        Column(
            modifier = modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = ordinal,
                        style = MonoMetaStyle.copy(fontWeight = FontWeight.Bold),
                        color = if (isEditing) palette.accent else palette.textPrimary,
                    )
                    Text(
                        text = if (isEditing) "OPERATOR · EDITING" else "OPERATOR",
                        style = MonoMetaStyle,
                        color = if (isEditing) palette.accent else palette.textMuted,
                    )
                }
                if (message.isEdited) {
                    Text(
                        text = "EDITED",
                        style = MonoMetaStyle,
                        color = palette.textMuted,
                    )
                }
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .drawBehind {
                        val strokePx = 2.dp.toPx()
                        drawLine(
                            color = guideColor,
                            start = Offset(strokePx / 2f, 2.dp.toPx()),
                            end = Offset(strokePx / 2f, size.height - 2.dp.toPx()),
                            strokeWidth = strokePx,
                        )
                    }
                    .padding(start = 16.dp),
            ) {
                if (message.images.isNotEmpty()) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.padding(bottom = 8.dp),
                    ) {
                        message.images.forEach { dataUrl ->
                            val bitmap = rememberDataUrlBitmap(dataUrl)
                            if (bitmap != null) {
                                Image(
                                    bitmap = bitmap,
                                    contentDescription = stringResource(R.string.chat_image_attachment),
                                    modifier = Modifier
                                        .size(88.dp)
                                        .clip(RoundedCornerShape(10.dp))
                                        .border(0.5.dp, palette.lineStrong, RoundedCornerShape(10.dp)),
                                    contentScale = ContentScale.Crop,
                                )
                            }
                        }
                    }
                }
                if (visiblePrompt.references.isNotEmpty()) {
                    SentFileReferenceFlow(
                        references = visiblePrompt.references,
                        modifier = Modifier.padding(
                            bottom = if (visiblePrompt.request.isNotBlank()) 8.dp else 0.dp,
                        ),
                    )
                }
                if (visiblePrompt.request.isNotBlank()) {
                    SelectionContainer {
                        Text(
                            text = visiblePrompt.request,
                            style = MiuixTheme.textStyles.body1.copy(
                                fontWeight = FontWeight.Medium,
                                lineHeight = 23.sp,
                            ),
                            color = palette.textPrimary,
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun InstrumentAgentEntry(
    turnIndex: Int,
    agentLabel: String,
    message: AgentMessageUi,
    retainedStreamingState: StreamingMarkdownState?,
    showCopyAction: Boolean,
    showMessageActions: Boolean,
    messageActionsEnabled: Boolean,
    onDelete: () -> Unit,
    onRegenerate: () -> Unit,
    onEdit: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val palette = LocalInstrumentPalette.current
    @Suppress("DEPRECATION")
    val clipboardManager = LocalClipboardManager.current
    val haptic = LocalHapticFeedback.current
    var copied by remember(message.id) { mutableStateOf(false) }

    val keepStreamingMarkdown = remember(message.id) { message.isStreaming }
    DisposableEffect(retainedStreamingState) {
        retainedStreamingState?.attachContent()
        onDispose { retainedStreamingState?.detachContent() }
    }
    var streamingRevealComplete by remember(message.id) {
        mutableStateOf(!keepStreamingMarkdown)
    }
    val streamingState = if (keepStreamingMarkdown) {
        retainedStreamingState ?: remember(message.id) { StreamingMarkdownState() }
    } else {
        null
    }
    val completedDocument = (streamingState ?: retainedStreamingState)
        ?.snapshot?.completedDocumentFor(message.content)
    val revealComplete = streamingRevealComplete && !message.isStreaming &&
        (streamingState == null || completedDocument != null)

    LaunchedEffect(retainedStreamingState, revealComplete, message.content) {
        retainedStreamingState?.revealedContent = message.content.takeIf { revealComplete }
    }
    LaunchedEffect(copied) {
        if (copied) {
            delay(1_400)
            copied = false
        }
    }

    val usageBadge = remember(message.isStreaming, message.usage, message.elapsedMs) {
        if (message.isStreaming) {
            "STREAMING"
        } else {
            val tokens = message.usage?.outputTokens
            val elapsedMs = message.elapsedMs
            if (tokens != null && elapsedMs != null && elapsedMs > 0L) {
                val sec = elapsedMs / 1000.0
                val tps = message.usage?.tokensPerSecond ?: if (sec > 0) tokens / sec else 0.0
                "$tokens TOK · ${"%.1f".format(tps)} T/S"
            } else {
                null
            }
        }
    }

    val ordinal = remember(turnIndex) { turnIndex.toString().padStart(2, '0') }
    val character = LocalRoleplayChat.current
    val roomSpeaker = remember(message.content) {
        io.gatta.core.agent.subagent.AgentRoomSpeakerCodec.parseHeader(message.content)
    }
    val speakerAccent = remember(roomSpeaker, palette.accent, palette.ok) {
        when (roomSpeaker?.slotIndex) {
            1 -> Color(0xFF38BDF8)
            2 -> palette.ok
            3 -> Color(0xFFF5A524)
            4 -> Color(0xFFC084FC)
            else -> palette.accent
        }
    }
    val displayLabel = roomSpeaker?.displayBadge ?: (character?.characterName ?: agentLabel).uppercase()

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(7.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = ordinal,
                    style = MonoMetaStyle.copy(fontWeight = FontWeight.Bold),
                    color = palette.accent,
                )
                Text(
                    text = displayLabel,
                    style = MonoMetaStyle.copy(
                        fontWeight = if (roomSpeaker != null) FontWeight.Bold else FontWeight.Normal,
                    ),
                    color = if (roomSpeaker != null) speakerAccent else palette.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.widthIn(max = 210.dp),
                )
            }
            if (usageBadge != null) {
                Text(
                    text = usageBadge,
                    style = MonoMetaStyle,
                    color = if (message.isStreaming) palette.accent else palette.textMuted,
                )
            }
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .drawBehind {
                    val strokePx = 1.dp.toPx()
                    drawLine(
                        color = palette.lineSubtle,
                        start = Offset(strokePx / 2f, 2.dp.toPx()),
                        end = Offset(strokePx / 2f, size.height - 2.dp.toPx()),
                        strokeWidth = strokePx,
                    )
                }
                .padding(start = 16.dp),
        ) {
            when {
                message.content.isBlank() && message.isStreaming -> {
                    InstrumentHairlineSweep(
                        active = true,
                        modifier = Modifier
                            .fillMaxWidth(0.45f)
                            .padding(vertical = 8.dp),
                    )
                }
                streamingState != null && !revealComplete -> {
                    StreamingMarkdown(
                        state = streamingState,
                        content = message.content,
                        isStreaming = message.isStreaming,
                        tone = MarkdownTone.Answer,
                        onRevealCompleteChange = { streamingRevealComplete = it },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                message.renderMarkdown -> {
                    SelectionContainer {
                        StaticMarkdown(
                            content = message.content,
                            tone = MarkdownTone.Answer,
                            parsed = completedDocument,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
                else -> {
                    SelectionContainer {
                        Text(
                            text = message.content,
                            style = MiuixTheme.textStyles.body1.copy(lineHeight = 24.sp),
                            color = palette.textPrimary,
                        )
                    }
                }
            }

            AnimatedVisibility(
                visible = showCopyAction && !message.isStreaming && message.content.isNotBlank() && revealComplete,
                enter = fadeIn(tween(160)) + expandVertically(tween(160)),
                exit = fadeOut(tween(120)) + shrinkVertically(tween(120)),
            ) {
                Row(
                    modifier = Modifier.padding(top = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    InstrumentActionButton(
                        icon = if (copied) Icons.Rounded.Check else Icons.Rounded.ContentCopy,
                        contentDescription = stringResource(if (copied) R.string.copy_copied else R.string.copy_answer),
                        tint = if (copied) palette.ok else palette.textMuted,
                        onClick = {
                            @Suppress("DEPRECATION")
                            clipboardManager.setText(AnnotatedString(message.content))
                            haptic.performHapticFeedback(HapticFeedbackType.Confirm)
                            copied = true
                        },
                    )
                    SpeechReadAloudButton(message.id, message.content)
                    if (showMessageActions) {
                        if (message.characterEditable) {
                            InstrumentActionButton(
                                icon = Icons.Rounded.Edit,
                                contentDescription = stringResource(R.string.chat_edit_character_reply),
                                enabled = messageActionsEnabled,
                                onClick = onEdit,
                            )
                        }
                        InstrumentActionButton(
                            icon = Icons.Rounded.Refresh,
                            contentDescription = stringResource(R.string.ui_regenerate_reply_84a7d9),
                            enabled = messageActionsEnabled,
                            onClick = onRegenerate,
                        )
                        InstrumentActionButton(
                            icon = Icons.Rounded.Delete,
                            contentDescription = stringResource(R.string.ui_delete_this_conversation_3f351b),
                            enabled = messageActionsEnabled,
                            onClick = onDelete,
                        )
                    }
                }
            }
        }
    }
}

// =============================================================================
// 5. 精密执行磁带（思考披露磁带 + 工具终端磁带 + 1.5px 扫描发丝线）
// =============================================================================

@Composable
internal fun InstrumentHairlineSweep(
    active: Boolean,
    modifier: Modifier = Modifier,
) {
    val palette = LocalInstrumentPalette.current
    if (!active) return
    val transition = rememberInfiniteTransition(label = "hairline_sweep")
    val progress by transition.animateFloat(
        initialValue = -0.35f,
        targetValue = 1.35f,
        animationSpec = infiniteRepeatable(
            animation = tween(1650, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "sweep_progress",
    )
    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(2.dp)
            .clipToBounds()
            .background(palette.accentSoft),
    ) {
        val barWidth = size.width * 0.36f
        val startX = progress * size.width - barWidth / 2f
        drawRect(
            brush = Brush.horizontalGradient(
                colors = listOf(Color.Transparent, palette.accent, Color.Transparent),
                startX = startX,
                endX = startX + barWidth,
            ),
            topLeft = Offset(startX, 0f),
            size = Size(barWidth, size.height),
        )
    }
}

@Composable
internal fun InstrumentThinkingTape(
    message: ThinkingMessageUi,
    retainedStreamingState: StreamingMarkdownState?,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
) {
    val palette = LocalInstrumentPalette.current
    var manualExpanded by rememberSaveable(message.id) { mutableStateOf<Boolean?>(null) }
    val expanded = manualExpanded ?: message.isStreaming
    val tailCapped = manualExpanded == null && message.isStreaming
    val chevronRotation by animateFloatAsState(
        targetValue = if (expanded) 90f else 0f,
        animationSpec = tween(200),
        label = "think_chevron",
    )

    val containerModifier = if (compact) {
        modifier.fillMaxWidth()
    } else {
        modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 4.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(palette.surface)
            .border(
                width = 0.75.dp,
                color = if (message.isStreaming) palette.accent.copy(alpha = 0.65f) else palette.lineSubtle,
                shape = RoundedCornerShape(14.dp),
            )
    }

    Column(modifier = containerModifier) {
        if (!compact) {
            InstrumentHairlineSweep(active = message.isStreaming)
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { manualExpanded = (tailCapped && expanded) || !expanded }
                .padding(
                    horizontal = if (compact) 4.dp else 12.dp,
                    vertical = if (compact) 6.dp else 9.dp,
                ),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.weight(1f),
            ) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(4.dp))
                        .background(if (message.isStreaming) palette.accent else palette.code)
                        .padding(horizontal = 5.dp, vertical = 2.dp),
                ) {
                    Text(
                        text = "THINK",
                        style = MonoMetaStyle.copy(fontSize = 9.sp, fontWeight = FontWeight.Bold),
                        color = if (message.isStreaming) Color.White else palette.textSecondary,
                    )
                }
                Text(
                    text = if (message.isStreaming) {
                        stringResource(R.string.chat_thinking_streaming)
                    } else {
                        val sec = message.elapsedSeconds
                        if (sec != null && sec > 0) {
                            stringResource(R.string.chat_thinking_elapsed, sec)
                        } else {
                            stringResource(R.string.chat_thinking_done)
                        }
                    },
                    style = MonoLabelStyle,
                    color = if (message.isStreaming) palette.textPrimary else palette.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Icon(
                imageVector = Icons.Rounded.ChevronRight,
                contentDescription = null,
                tint = palette.textMuted,
                modifier = Modifier
                    .size(15.dp)
                    .graphicsLayer { rotationZ = chevronRotation },
            )
        }

        AnimatedVisibility(
            visible = expanded && message.content.isNotBlank(),
            enter = expandVertically(tween(220)) + fadeIn(tween(180)),
            exit = shrinkVertically(tween(180)) + fadeOut(tween(120)),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .then(if (tailCapped) Modifier.heightIn(max = 132.dp).clipToBounds() else Modifier)
                    .background(if (compact) Color.Transparent else palette.code)
                    .padding(
                        horizontal = if (compact) 4.dp else 12.dp,
                        vertical = if (compact) 6.dp else 10.dp,
                    ),
            ) {
                val state = retainedStreamingState
                if (state != null && message.isStreaming) {
                    StreamingMarkdown(
                        state = state,
                        content = message.content,
                        isStreaming = true,
                        tone = MarkdownTone.Thinking,
                    )
                } else {
                    StaticMarkdown(
                        content = message.content,
                        tone = MarkdownTone.Thinking,
                    )
                }
            }
        }
    }
}

@Composable
internal fun InstrumentToolTape(
    badge: String,
    commandPreview: String,
    statusLabel: String,
    isRunning: Boolean,
    isSuccess: Boolean,
    outputDetail: String?,
    modifier: Modifier = Modifier,
) {
    val palette = LocalInstrumentPalette.current
    var expanded by rememberSaveable(badge, commandPreview) { mutableStateOf(false) }
    val rotation by animateFloatAsState(if (expanded) 90f else 0f, tween(200), label = "tool_chevron")

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(palette.surface)
            .border(
                width = 0.75.dp,
                color = if (isRunning) palette.accent else palette.lineSubtle,
                shape = RoundedCornerShape(14.dp),
            ),
    ) {
        InstrumentHairlineSweep(active = isRunning)

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(enabled = !outputDetail.isNullOrBlank()) { expanded = !expanded }
                .padding(horizontal = 12.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(4.dp))
                    .background(if (isRunning) palette.accent else palette.code)
                    .border(0.5.dp, palette.lineSubtle, RoundedCornerShape(4.dp))
                    .padding(horizontal = 6.dp, vertical = 2.dp),
            ) {
                Text(
                    text = badge.uppercase(),
                    style = MonoMetaStyle.copy(fontSize = 9.sp, fontWeight = FontWeight.Bold),
                    color = if (isRunning) Color.White else palette.textPrimary,
                )
            }
            Text(
                text = commandPreview,
                style = MonoLabelStyle,
                color = palette.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = statusLabel,
                style = MonoMetaStyle.copy(fontWeight = FontWeight.SemiBold),
                color = when {
                    isRunning -> palette.accent
                    isSuccess -> palette.ok
                    else -> palette.textMuted
                },
            )
            if (!outputDetail.isNullOrBlank()) {
                Icon(
                    imageVector = Icons.Rounded.ChevronRight,
                    contentDescription = null,
                    tint = palette.textMuted,
                    modifier = Modifier
                        .size(14.dp)
                        .graphicsLayer { rotationZ = rotation },
                )
            }
        }

        AnimatedVisibility(visible = expanded && !outputDetail.isNullOrBlank()) {
            SelectionContainer {
                Text(
                    text = outputDetail.orEmpty(),
                    style = MonoLabelStyle.copy(fontSize = 11.sp, lineHeight = 17.sp),
                    color = palette.textSecondary,
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(palette.code)
                        .padding(12.dp),
                )
            }
        }
    }
}

// =============================================================================
// 6. 独创交互：按住 0.6s 物理授权门控（可直接用于 Root / 高危命令确认）
// =============================================================================

@Composable
internal fun InstrumentHoldToAuthorizeGate(
    title: String,
    subtitle: String,
    onAuthorize: () -> Unit,
    onReject: () -> Unit,
    modifier: Modifier = Modifier,
    holdDurationMs: Long = 600L,
) {
    val palette = LocalInstrumentPalette.current
    val haptic = LocalHapticFeedback.current
    var progress by remember { mutableFloatStateOf(0f) }
    var holding by remember { mutableStateOf(false) }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(palette.code)
            .border(0.75.dp, palette.accent.copy(alpha = 0.55f), RoundedCornerShape(14.dp))
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title.uppercase(),
                style = MonoMetaStyle.copy(fontWeight = FontWeight.Bold),
                color = palette.accent,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = subtitle,
                style = MonoLabelStyle,
                color = palette.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(10.dp))
                .border(0.75.dp, palette.lineStrong, RoundedCornerShape(10.dp))
                .clickable {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    onReject()
                }
                .padding(horizontal = 10.dp, vertical = 7.dp),
        ) {
            Text(
                text = stringResource(R.string.chat_auth_gate_reject),
                style = MonoLabelStyle,
                color = palette.textSecondary,
            )
        }

        Row(
            modifier = Modifier
                .clip(RoundedCornerShape(10.dp))
                .background(palette.accentSoft)
                .border(0.9.dp, palette.accent, RoundedCornerShape(10.dp))
                .pointerInput(holdDurationMs) {
                    coroutineScope {
                        while (true) {
                            awaitPointerEventScope {
                                awaitFirstDown(requireUnconsumed = false)
                            }
                            holding = true
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            val holdJob = launch {
                                val start = System.nanoTime()
                                while (progress < 1f) {
                                    val elapsedMs = (System.nanoTime() - start) / 1_000_000f
                                    progress = (elapsedMs / holdDurationMs).coerceIn(0f, 1f)
                                    if (progress >= 1f) {
                                        haptic.performHapticFeedback(HapticFeedbackType.Confirm)
                                        onAuthorize()
                                        break
                                    }
                                    delay(16L)
                                }
                            }
                            awaitPointerEventScope {
                                waitForUpOrCancellation()
                            }
                            holdJob.cancel()
                            holding = false
                            if (progress < 1f) progress = 0f
                        }
                    }
                }
                .padding(start = 8.dp, end = 11.dp, top = 7.dp, bottom = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Canvas(modifier = Modifier.size(16.dp)) {
                val stroke = Stroke(width = 2.4.dp.toPx(), cap = StrokeCap.Round)
                drawCircle(color = palette.textPrimary.copy(alpha = 0.2f), style = stroke)
                drawArc(
                    color = palette.accent,
                    startAngle = -90f,
                    sweepAngle = 360f * progress,
                    useCenter = false,
                    style = stroke,
                )
            }
            Text(
                text = if (holding) {
                    stringResource(R.string.chat_auth_gate_holding)
                } else {
                    stringResource(R.string.chat_auth_gate_hold)
                },
                style = MonoLabelStyle.copy(fontWeight = FontWeight.SemiBold),
                color = palette.textPrimary,
            )
        }
    }
}

// =============================================================================
// 7. 无缝接管 AgentWorkProcess：精密仪器折叠磁带时间线
// =============================================================================

@Composable
internal fun InstrumentWorkProcess(
    id: String,
    messages: List<AgentChatMessageUi>,
    assistantOverlay: Boolean = false,
    onOpenBrowser: () -> Unit,
    currentBrowserMessageId: String?,
    retainedStreamingStates: Map<String, StreamingMarkdownState>,
    modifier: Modifier = Modifier,
    active: Boolean = false,
) {
    val palette = LocalInstrumentPalette.current
    val running = messages.any { message ->
        (message is ThinkingMessageUi && message.isStreaming) ||
            (message is ToolActivityMessageUi && message.status == ToolActivityStatusUi.Running)
    }
    val working = active || running
    val steps = remember(messages) { messages.toWorkSteps() }
    val summary = remember(messages) { messages.workSummary() }
    var manualExpanded by rememberSaveable(id) { mutableStateOf<Boolean?>(null) }
    val bodyVisible = manualExpanded ?: (active && !assistantOverlay)
    val chevronRotation by animateFloatAsState(
        targetValue = if (bodyVisible) 90f else 0f,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "instrument_work_chevron",
    )

    val runningTool = messages.lastOrNull { message ->
        message is ToolActivityMessageUi && message.status == ToolActivityStatusUi.Running
    } as? ToolActivityMessageUi

    val badgeText = when {
        runningTool != null -> toolDomainBadge(runningTool.toolName, runningTool.command)
        working -> "TRACE"
        summary.failedCount > 0 -> "WARN"
        else -> "TRACE"
    }
    val headerText = when {
        runningTool != null -> runningTool.argumentsSummary.ifBlank { toolDisplayName(runningTool.toolName) }
        working -> stringResource(R.string.work_analyzing)
        else -> buildInstrumentWorkSummary(summary)
    }
    val totalToolDurationMs = remember(messages) {
        messages.filterIsInstance<ToolActivityMessageUi>()
            .mapNotNull { it.durationMs }
            .takeIf { it.isNotEmpty() }
            ?.sum()
    }
    val counterLabel = when {
        working && summary.toolCount > 0 -> "STEP ${summary.toolCount}"
        !working -> formatToolDuration(totalToolDurationMs).orEmpty()
        else -> ""
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = if (assistantOverlay) 16.dp else 20.dp, vertical = 4.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(palette.surface)
            .border(
                width = 0.75.dp,
                color = when {
                    working -> palette.accent.copy(alpha = 0.72f)
                    summary.failedCount > 0 -> palette.accent.copy(alpha = 0.45f)
                    else -> palette.lineSubtle
                },
                shape = RoundedCornerShape(16.dp),
            ),
    ) {
        InstrumentHairlineSweep(active = working)

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { manualExpanded = !bodyVisible }
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(4.dp))
                    .background(if (working) palette.accent else palette.code)
                    .border(0.5.dp, palette.lineSubtle, RoundedCornerShape(4.dp))
                    .padding(horizontal = 6.dp, vertical = 2.dp),
            ) {
                Text(
                    text = badgeText,
                    style = MonoMetaStyle.copy(fontSize = 9.sp, fontWeight = FontWeight.Bold),
                    color = if (working) Color.White else palette.textSecondary,
                )
            }

            Text(
                text = headerText,
                style = MonoLabelStyle,
                color = if (working) palette.textPrimary else palette.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )

            if (counterLabel.isNotEmpty()) {
                Text(
                    text = counterLabel,
                    style = MonoMetaStyle.copy(fontSize = 9.5.sp),
                    color = if (working) palette.accent else palette.textMuted,
                )
            }

            Icon(
                imageVector = Icons.Rounded.ChevronRight,
                contentDescription = stringResource(if (bodyVisible) R.string.work_collapse else R.string.work_expand),
                tint = palette.textMuted,
                modifier = Modifier
                    .size(15.dp)
                    .graphicsLayer { rotationZ = chevronRotation },
            )
        }

        AnimatedVisibility(
            visible = bodyVisible,
            enter = fadeIn(tween(160)) + expandVertically(
                animationSpec = spring(
                    dampingRatio = Spring.DampingRatioNoBouncy,
                    stiffness = Spring.StiffnessMediumLow,
                ),
            ),
            exit = fadeOut(tween(120)) + shrinkVertically(
                animationSpec = spring(
                    dampingRatio = Spring.DampingRatioNoBouncy,
                    stiffness = Spring.StiffnessMediumLow,
                ),
            ),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(palette.code)
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                steps.forEachIndexed { index, step ->
                    key(step.key) {
                        InstrumentWorkStepRow(
                            step = step,
                            isLast = index == steps.lastIndex,
                            onOpenBrowser = onOpenBrowser,
                            currentBrowserMessageId = currentBrowserMessageId,
                            retainedStreamingStates = retainedStreamingStates,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun buildInstrumentWorkSummary(summary: AgentWorkSummary): String {
    val parts = buildList {
        if (summary.thinkingCount > 0) {
            add(pluralStringResource(R.plurals.work_summary_thinking, summary.thinkingCount, summary.thinkingCount))
        }
        if (summary.toolCount > 0) {
            add(pluralStringResource(R.plurals.work_summary_tools, summary.toolCount, summary.toolCount))
        }
        if (summary.failedCount > 0) {
            add(pluralStringResource(R.plurals.work_summary_failed, summary.failedCount, summary.failedCount))
        }
    }
    return parts.joinToString(" · ").ifEmpty { stringResource(R.string.work_completed) }
}

@Composable
private fun InstrumentWorkStepRow(
    step: AgentWorkStep,
    isLast: Boolean,
    onOpenBrowser: () -> Unit,
    currentBrowserMessageId: String?,
    retainedStreamingStates: Map<String, StreamingMarkdownState>,
) {
    val palette = LocalInstrumentPalette.current
    val toneColor = when (step) {
        is AgentWorkStep.ToolGroup -> when {
            step.running -> palette.accent
            step.failedCount > 0 -> StatusError
            else -> palette.ok
        }
        is AgentWorkStep.Single -> when (val m = step.message) {
            is ToolActivityMessageUi -> when (m.status) {
                ToolActivityStatusUi.Running -> palette.accent
                ToolActivityStatusUi.Failed -> StatusError
                else -> palette.ok
            }
            is ThinkingMessageUi -> if (m.isStreaming) palette.accent else palette.textMuted
            else -> palette.textMuted
        }
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .drawBehind {
                if (!isLast) {
                    val x = 7.dp.toPx()
                    drawLine(
                        color = palette.lineSubtle,
                        start = Offset(x, 16.dp.toPx()),
                        end = Offset(x, size.height + 6.dp.toPx()),
                        strokeWidth = 1.dp.toPx(),
                    )
                }
            },
        verticalAlignment = Alignment.Top,
    ) {
        Box(
            modifier = Modifier
                .padding(top = 11.dp)
                .width(14.dp),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                modifier = Modifier
                    .size(5.dp)
                    .clip(CircleShape)
                    .background(toneColor),
            )
        }
        Spacer(Modifier.width(6.dp))
        Box(modifier = Modifier.weight(1f)) {
            when (step) {
                is AgentWorkStep.ToolGroup -> ToolGroupRow(group = step, onOpenBrowser = onOpenBrowser)
                is AgentWorkStep.Single -> when (val msg = step.message) {
                    is ToolActivityMessageUi -> ToolActivityRow(
                        message = msg,
                        onOpenBrowser = onOpenBrowser,
                        showBrowserShortcut = msg.id == currentBrowserMessageId,
                    )
                    is ThinkingMessageUi -> InstrumentThinkingTape(
                        message = msg,
                        retainedStreamingState = retainedStreamingStates[msg.id],
                        modifier = Modifier.padding(horizontal = 0.dp),
                        compact = true,
                    )
                    is ToolSummaryMessageUi -> ChatMessageItem(
                        message = msg,
                        onSuggestionClick = {},
                        onRunTraceClick = {},
                        onOpenBrowser = onOpenBrowser,
                        showBrowserShortcut = false,
                        compact = true,
                    )
                    else -> Unit
                }
            }
        }
    }
}

// =============================================================================
// 8. 无缝接管 AgentGoalBar + AgentChatInputBar：真正双态合一雕塑指令坞
// =============================================================================

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun InstrumentUnifiedChatDock(
    conversationId: String?,
    input: String,
    modelPickerState: AgentModelPickerUiState,
    isCompacting: Boolean,
    contextUsage: AgentContextUsageUi,
    showContextUsage: Boolean,
    isStreaming: Boolean,
    reasoningEffort: ReasoningEffort,
    availableReasoningEfforts: List<ReasoningEffort>,
    pendingImages: List<PendingImageUi>,
    pendingFileReferences: List<PendingFileReferenceUi>,
    queuedMessages: List<QueuedMessageUi> = emptyList(),
    inputSyncVersion: Int = 0,
    isEditingMessage: Boolean,
    editHasLaterTurns: Boolean,
    preserveFollowingMessages: Boolean,
    onReasoningEffortChange: (ReasoningEffort) -> Unit,
    onCompactContext: () -> Unit,
    canCompactContext: Boolean,
    onModelSelected: (String) -> Unit,
    onOpenModelProviders: () -> Unit = {},
    onSubmit: (String) -> Unit,
    onInterruptAndSubmit: (String) -> Unit = onSubmit,
    onAdvanceGoal: (String) -> Unit = {},
    onSteerQueuedMessage: (String) -> Unit = {},
    onRecallQueuedMessage: (String, String) -> Unit = { _, _ -> },
    onRemoveQueuedMessage: (String) -> Unit = {},
    onStop: () -> Unit,
    onAttachImage: (String) -> Unit,
    onRemoveImage: (String) -> Unit,
    onAttachFiles: (List<String>) -> Unit,
    onAttachFolder: (String) -> Unit,
    onAttachFilePath: (String) -> Unit,
    onRemoveFileReference: (String) -> Unit,
    onCancelMessageEdit: () -> Unit,
    onQuickPrompt: (String) -> Unit = {},
    suggestions: List<String> = emptyList(),
    modifier: Modifier = Modifier,
) {
    val palette = LocalInstrumentPalette.current
    val keyboard = LocalSoftwareKeyboardController.current
    val haptic = LocalHapticFeedback.current
    val focusRequester = remember { FocusRequester() }
    val textFieldState = rememberTextFieldState(initialText = input)

    val goal = AgentGoalStore.get(conversationId)
    var isGoalLoopMode by rememberSaveable(conversationId) { mutableStateOf(goal.active) }
    val dockContext = LocalContext.current
    LaunchedEffect(dockContext) { io.gatta.core.agent.subagent.AgentCollabStore.init(dockContext) }
    val isGroupChat = io.gatta.core.agent.subagent.AgentCollabStore.isGroupOrPending(conversationId)
    val groupMode = io.gatta.core.agent.subagent.AgentCollabStore.groupModeFor(conversationId)

    LaunchedEffect(conversationId, isStreaming, goal.active) {
        if (conversationId == null) return@LaunchedEffect
        if (!goal.active || isStreaming) return@LaunchedEffect
        if (goal.rounds >= AgentGoalStore.Goal.MAX_ROUNDS) {
            AgentGoalStore.update(conversationId) { it.stop() }
            return@LaunchedEffect
        }
        delay(1500L)
        val latest = AgentGoalStore.get(conversationId)
        if (!latest.active || isStreaming) return@LaunchedEffect
        if (latest.rounds >= AgentGoalStore.Goal.MAX_ROUNDS) return@LaunchedEffect
        AgentGoalStore.update(conversationId) { it.nextRound() }
        onAdvanceGoal(buildInstrumentGoalPrompt(latest.text, latest.rounds + 1))
    }

    val speechSettings by remember { SpeechSettingsRepository.settingsFlow() }.collectAsState(initial = null)
    val recognitionEnabled = speechSettings?.recognitionEnabled == true
    val dictation = rememberSpeechInput { recognized ->
        textFieldState.edit {
            val range = selection
            replace(range.min, range.max, recognized)
            selection = TextRange(range.min + recognized.length)
        }
    }
    LaunchedEffect(isEditingMessage, recognitionEnabled) { dictation.cancel() }

    var wasEditingMessage by remember { mutableStateOf(isEditingMessage) }
    var syncedVersion by remember { mutableIntStateOf(inputSyncVersion) }
    LaunchedEffect(isEditingMessage, inputSyncVersion) {
        val versionChanged = inputSyncVersion != syncedVersion
        if (isEditingMessage || wasEditingMessage || versionChanged) {
            textFieldState.setTextAndPlaceCursorAtEnd(input)
        }
        if (isEditingMessage || (versionChanged && input.isNotEmpty())) {
            isGoalLoopMode = false
            focusRequester.requestFocus()
            keyboard?.show()
        }
        wasEditingMessage = isEditingMessage
        syncedVersion = inputSyncVersion
    }

    val density = LocalDensity.current
    val statusBarTopPx = WindowInsets.statusBars.getTop(density)
    var inputContainerTopPx by remember { mutableIntStateOf(0) }
    val popupMaxHeight = with(density) {
        (inputContainerTopPx - statusBarTopPx).coerceAtLeast(0).toDp()
    }.minus(ChatInputPopupMargin * 2)
        .coerceAtLeast(ListPopupDefaults.MinPopupHeight)

    val canSend = textFieldState.text.isNotBlank() ||
        pendingImages.isNotEmpty() || pendingFileReferences.isNotEmpty()

    val dockBorderColor by animateColorAsState(
        targetValue = when {
            isGoalLoopMode || goal.active -> palette.accent
            isStreaming -> palette.accent.copy(alpha = 0.72f)
            else -> palette.lineStrong
        },
        animationSpec = tween(220),
        label = "unified_dock_border",
    )

    Column(modifier = modifier.fillMaxWidth()) {
        AnimatedVisibility(
            visible = suggestions.isNotEmpty() &&
                textFieldState.text.isBlank() &&
                !isStreaming &&
                !isEditingMessage &&
                pendingImages.isEmpty() &&
                pendingFileReferences.isEmpty(),
            enter = fadeIn(tween(180)) + expandVertically(tween(200)),
            exit = fadeOut(tween(120)) + shrinkVertically(tween(160)),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(bottom = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(7.dp),
            ) {
                suggestions.forEach { prompt ->
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(palette.surface)
                            .border(0.75.dp, palette.lineSubtle, CircleShape)
                            .clickable { onQuickPrompt(prompt) }
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                    ) {
                        Text(
                            text = prompt,
                            style = MonoLabelStyle,
                            color = palette.textSecondary,
                            maxLines = 1,
                        )
                    }
                }
            }
        }

        if (recognitionEnabled) SpeechInputFeedback(dictation)

        AnimatedVisibility(
            visible = queuedMessages.isNotEmpty(),
            enter = fadeIn(tween(160)),
            exit = fadeOut(tween(100)) + shrinkVertically(tween(150)),
        ) {
            AgentChatQueueStrip(
                queuedMessages = queuedMessages,
                isStreaming = isStreaming,
                onSteer = onSteerQueuedMessage,
                onRecall = { id -> onRecallQueuedMessage(id, textFieldState.text.toString()) },
                onRemove = onRemoveQueuedMessage,
                modifier = Modifier.padding(bottom = 8.dp),
            )
        }

        AnimatedVisibility(
            visible = pendingFileReferences.isNotEmpty(),
            enter = fadeIn(tween(160)),
            exit = fadeOut(tween(100)) + shrinkVertically(tween(160)),
        ) {
            PendingFileReferenceStrip(
                references = pendingFileReferences,
                onRemoveReference = onRemoveFileReference,
                modifier = Modifier.padding(bottom = 8.dp),
            )
        }

        AnimatedVisibility(
            visible = pendingImages.isNotEmpty(),
            enter = fadeIn(tween(160)),
            exit = fadeOut(tween(100)) + shrinkVertically(tween(160)),
        ) {
            InstrumentPendingImageStrip(
                images = pendingImages,
                onRemoveImage = onRemoveImage,
                modifier = Modifier.padding(bottom = 8.dp),
            )
        }

        AnimatedVisibility(
            visible = isEditingMessage,
            enter = fadeIn(tween(160)),
            exit = fadeOut(tween(100)) + shrinkVertically(tween(140)),
        ) {
            Text(
                text = when {
                    preserveFollowingMessages -> stringResource(R.string.chat_edit_preserve_following)
                    editHasLaterTurns -> stringResource(R.string.chat_edit_replace_later)
                    else -> stringResource(R.string.chat_edit_replace_message)
                },
                style = MonoLabelStyle,
                color = palette.accent,
                modifier = Modifier.padding(start = 14.dp, end = 14.dp, bottom = 6.dp),
            )
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .onGloballyPositioned { coordinates ->
                    inputContainerTopPx = coordinates.positionInWindow().y.roundToInt()
                }
                .clip(RoundedCornerShape(24.dp))
                .background(palette.dockBg)
                .border(1.dp, dockBorderColor, RoundedCornerShape(24.dp)),
        ) {
            val showOledStrip = goal.text.isNotBlank()
            AnimatedVisibility(
                visible = showOledStrip,
                enter = expandVertically(tween(200)) + fadeIn(tween(160)),
                exit = shrinkVertically(tween(160)) + fadeOut(tween(120)),
            ) {
                Column {
                    InstrumentHairlineSweep(active = isStreaming || goal.active)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(6.dp)
                                .clip(CircleShape)
                                .background(
                                    when {
                                        goal.active || isStreaming -> palette.accent
                                        else -> palette.ok
                                    },
                                ),
                        )
                        Text(
                            text = when {
                                goal.text.isNotBlank() && goal.active ->
                                    "LOOP R${goal.rounds.coerceAtLeast(1)} · ${goal.text}"
                                goal.text.isNotBlank() ->
                                    "HOLD · ${goal.text}"
                                else ->
                                    stringResource(R.string.chat_dock_exec_streaming)
                            },
                            style = MonoLabelStyle,
                            color = palette.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )

                        if (goal.text.isNotBlank()) {
                            Text(
                                text = if (goal.active) {
                                    stringResource(R.string.chat_pause)
                                } else {
                                    stringResource(R.string.chat_resume)
                                },
                                style = MonoLabelStyle.copy(fontWeight = FontWeight.SemiBold),
                                color = palette.accent,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .clickable {
                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        if (goal.active) {
                                            AgentGoalStore.update(conversationId) { it.stop() }
                                            if (isStreaming) onStop()
                                        } else {
                                            val target = AgentGoalStore.get(conversationId).text
                                            if (target.isNotBlank()) {
                                                AgentGoalStore.update(conversationId) { it.start() }
                                                onAdvanceGoal(buildInstrumentGoalPrompt(target, 1))
                                            }
                                        }
                                    }
                                    .padding(horizontal = 6.dp, vertical = 2.dp),
                            )
                            Text(
                                text = "✕",
                                style = MonoLabelStyle,
                                color = palette.textMuted,
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .clickable {
                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        AgentGoalStore.clear(conversationId)
                                    }
                                    .padding(horizontal = 5.dp, vertical = 2.dp),
                            )
                        } else if (isStreaming) {
                            Text(
                                text = stringResource(R.string.chat_pause),
                                style = MonoLabelStyle.copy(fontWeight = FontWeight.SemiBold),
                                color = palette.accent,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .clickable {
                                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                        onStop()
                                    }
                                    .padding(horizontal = 6.dp, vertical = 2.dp),
                            )
                        }
                    }
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(0.5.dp)
                            .background(palette.lineSubtle),
                    )
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 12.dp, end = 14.dp, top = 10.dp, bottom = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(palette.code)
                        .border(0.5.dp, palette.lineSubtle, CircleShape)
                        .padding(2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    ModePillTab(
                        label = stringResource(R.string.chat_dock_mode_chat),
                        selected = !isGoalLoopMode,
                        accentSelected = false,
                        onClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            isGoalLoopMode = false
                        },
                    )
                    ModePillTab(
                        label = stringResource(R.string.chat_dock_mode_goal),
                        selected = isGoalLoopMode,
                        accentSelected = true,
                        onClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            isGoalLoopMode = true
                        },
                    )
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    if (isGoalLoopMode) {
                        Icon(
                            imageVector = Icons.Rounded.Flag,
                            contentDescription = null,
                            modifier = Modifier.size(11.dp),
                            tint = palette.accent,
                        )
                    }
                    if (isGroupChat) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            Text(
                                text = if (groupMode == io.gatta.core.agent.subagent.GroupChatMode.LEAD) {
                                    stringResource(R.string.chat_dock_group_lead)
                                } else {
                                    stringResource(
                                    R.string.chat_dock_group_peer,
                                    io.gatta.core.agent.subagent.AgentCollabStore.defaultPeerCountState,
                                )
                                },
                                style = MonoMetaStyle.copy(fontWeight = FontWeight.SemiBold),
                                color = palette.accent,
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .background(palette.accentSoft)
                                    .border(0.5.dp, palette.accent, CircleShape)
                                    .clickable {
                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        io.gatta.core.agent.subagent.AgentCollabStore
                                            .toggleGroupModeFor(dockContext, conversationId)
                                    }
                                    .padding(horizontal = 8.dp, vertical = 3.dp),
                            )
                        }
                    }
                }
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 42.dp)
                    .padding(horizontal = 14.dp, vertical = 8.dp),
                contentAlignment = Alignment.TopStart,
            ) {
                val inputTextStyle = MiuixTheme.textStyles.body1.copy(lineHeight = 22.sp)
                val character = LocalRoleplayChat.current
                if (textFieldState.text.isBlank()) {
                    Text(
                        text = when {
                            isGoalLoopMode -> stringResource(R.string.chat_dock_goal_hint)
                            character != null && isStreaming ->
                                stringResource(R.string.chat_character_typing, character.characterName)
                            character != null ->
                                stringResource(R.string.chat_character_input_hint, character.characterName)
                            isStreaming -> stringResource(R.string.chat_gatta_working)
                            else -> stringResource(R.string.chat_input_hint)
                        },
                        style = inputTextStyle,
                        color = palette.textMuted,
                    )
                }
                BasicTextField(
                    state = textFieldState,
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusRequester(focusRequester),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Default),
                    textStyle = inputTextStyle.copy(color = palette.textPrimary),
                    cursorBrush = SolidColor(palette.accent),
                    lineLimits = TextFieldLineLimits.MultiLine(
                        minHeightInLines = 1,
                        maxHeightInLines = 6,
                    ),
                )
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp)
                    .height(0.5.dp)
                    .background(palette.lineSubtle),
            )

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 6.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (isEditingMessage) {
                    IconButton(
                        onClick = onCancelMessageEdit,
                        minWidth = ChatInputActionSize,
                        minHeight = ChatInputActionSize,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = stringResource(R.string.ui_cancel_edit_c698df),
                            modifier = Modifier.size(ChatInputActionIconSize),
                            tint = palette.textPrimary,
                        )
                    }
                } else {
                    AgentAttachmentPickerButton(
                        popupAnchorTopPx = inputContainerTopPx,
                        popupMaxHeight = popupMaxHeight,
                        onAttachImage = onAttachImage,
                        onAttachFiles = onAttachFiles,
                        onAttachFolder = onAttachFolder,
                        onAttachFilePath = onAttachFilePath,
                    )
                    Spacer(Modifier.width(2.dp))
                    if (availableReasoningEfforts.isNotEmpty()) {
                        InstrumentThinkingEffortChip(
                            effort = reasoningEffort,
                            options = availableReasoningEfforts,
                            enabled = !isStreaming,
                            popupAnchorTopPx = inputContainerTopPx,
                            popupMaxHeight = popupMaxHeight,
                            onEffortChange = onReasoningEffortChange,
                        )
                    }
                }

                Spacer(Modifier.width(2.dp))

                if (showContextUsage) {
                    AgentContextUsageButton(
                        usage = contextUsage,
                        onCompact = onCompactContext,
                        canCompact = canCompactContext && !isStreaming,
                    )
                    Spacer(Modifier.width(2.dp))
                }

                if (recognitionEnabled) {
                    SpeechDictationButton(dictation, enabled = !isCompacting)
                    Spacer(Modifier.width(2.dp))
                }

                AgentModelPickerButton(
                    state = modelPickerState,
                    isStreaming = isStreaming,
                    onModelSelected = onModelSelected,
                    onManageProviders = onOpenModelProviders,
                    modifier = Modifier.weight(1f),
                )

                val showStreamingSend = isStreaming && !isCompacting && canSend
                val submitCurrentDraft: (Boolean) -> Unit = { interrupt ->
                    if (canSend) {
                        dictation.cancel()
                        val submittedText = textFieldState.text.toString().trim()
                        textFieldState.clearText()
                        if (isGoalLoopMode && submittedText.isNotEmpty() && conversationId != null) {
                            AgentGoalStore.update(conversationId) {
                                it.copy(text = submittedText).start()
                            }
                            onAdvanceGoal(buildInstrumentGoalPrompt(submittedText, 1))
                        } else if (interrupt) {
                            onInterruptAndSubmit(submittedText)
                        } else {
                            onSubmit(submittedText)
                        }
                    }
                }

                AnimatedVisibility(
                    visible = showStreamingSend,
                    enter = fadeIn(tween(140)) + scaleIn(tween(160), initialScale = 0.78f) + expandHorizontally(tween(160)),
                    exit = fadeOut(tween(100)) + scaleOut(tween(120), targetScale = 0.78f) + shrinkHorizontally(tween(140)),
                ) {
                    IconButton(
                        onClick = onStop,
                        minWidth = ChatInputActionSize,
                        minHeight = ChatInputActionSize,
                    ) {
                        Box(
                            modifier = Modifier
                                .size(ChatInputActionIconSize)
                                .clip(CircleShape)
                                .background(palette.elevated)
                                .border(0.75.dp, palette.lineStrong, CircleShape),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Stop,
                                contentDescription = stringResource(R.string.chat_stop),
                                modifier = Modifier.size(10.dp),
                                tint = palette.accent,
                            )
                        }
                    }
                }

                val showPrimaryStop = isStreaming && !showStreamingSend
                val primaryBtnBg by animateColorAsState(
                    targetValue = when {
                        showPrimaryStop -> palette.elevated
                        canSend -> palette.accent
                        else -> palette.surface
                    },
                    animationSpec = tween(160),
                    label = "instrument_send_bg",
                )
                Box(
                    modifier = Modifier
                        .size(ChatInputActionSize)
                        .clip(CircleShape)
                        .combinedClickable(
                            enabled = isStreaming || canSend,
                            onClick = {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                if (showPrimaryStop) {
                                    onStop()
                                } else {
                                    submitCurrentDraft(false)
                                }
                            },
                            onLongClick = if (showStreamingSend) {
                                {
                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    submitCurrentDraft(true)
                                }
                            } else {
                                null
                            },
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        modifier = Modifier
                            .size(ChatInputActionIconSize + 4.dp)
                            .clip(CircleShape)
                            .background(primaryBtnBg)
                            .border(
                                width = 0.75.dp,
                                color = if (canSend && !showPrimaryStop) palette.accent else palette.lineStrong,
                                shape = CircleShape,
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        AnimatedContent(
                            targetState = showPrimaryStop,
                            transitionSpec = {
                                (fadeIn(tween(130)) + scaleIn(tween(160), initialScale = 0.72f))
                                    .togetherWith(fadeOut(tween(90)) + scaleOut(tween(110), targetScale = 0.72f))
                            },
                            label = "instrument_send_icon",
                        ) { stopIcon ->
                            Icon(
                                imageVector = if (stopIcon) Icons.Rounded.Stop else Icons.Rounded.ArrowUpward,
                                contentDescription = when {
                                    stopIcon -> stringResource(R.string.chat_stop)
                                    isGoalLoopMode -> stringResource(R.string.chat_dock_goal_send_desc)
                                    else -> stringResource(R.string.chat_send)
                                },
                                modifier = Modifier.size(if (stopIcon) 10.dp else 15.dp),
                                tint = when {
                                    stopIcon -> palette.accent
                                    canSend -> Color.White
                                    else -> palette.textMuted
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun InstrumentThinkingEffortChip(
    effort: ReasoningEffort,
    options: List<ReasoningEffort>,
    enabled: Boolean,
    popupAnchorTopPx: Int,
    popupMaxHeight: Dp,
    onEffortChange: (ReasoningEffort) -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalInstrumentPalette.current
    var showPopup by remember { mutableStateOf(false) }
    val active = effort != ReasoningEffort.OFF
    val menuEnabled = enabled && options.size > 1
    LaunchedEffect(menuEnabled) {
        if (!menuEnabled) showPopup = false
    }
    val popupPositionProvider = remember(popupAnchorTopPx) {
        InputPopupPositionProvider(popupAnchorTopPx)
    }
    val contentColor by animateColorAsState(
        targetValue = if (active) palette.accent else palette.textSecondary,
        animationSpec = tween(160),
        label = "instrument_thinking_tint",
    )
    Box(modifier = modifier) {
        IconButton(
            onClick = { showPopup = true },
            enabled = menuEnabled,
            minWidth = ChatInputActionSize,
            minHeight = ChatInputActionSize,
        ) {
            Icon(
                imageVector = ImageVector.vectorResource(R.drawable.ic_atom),
                contentDescription = stringResource(R.string.chat_reasoning_effort, effort.displayName),
                modifier = Modifier.size(20.dp),
                tint = contentColor,
            )
        }
        WindowListPopup(
            show = showPopup && menuEnabled && popupAnchorTopPx > 0,
            popupPositionProvider = popupPositionProvider,
            alignment = PopupPositionProvider.Align.TopStart,
            onDismissRequest = { showPopup = false },
            maxHeight = popupMaxHeight,
        ) {
            val dismiss = LocalDismissState.current
            ListPopupColumn {
                options.forEachIndexed { index, option ->
                    DropdownImpl(
                        text = option.displayName,
                        optionSize = options.size,
                        isSelected = option == effort,
                        index = index,
                        onSelectedIndexChange = {
                            onEffortChange(option)
                            dismiss?.invoke()
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun InstrumentPendingImageStrip(
    images: List<PendingImageUi>,
    onRemoveImage: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalInstrumentPalette.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        images.forEach { image ->
            Box(
                modifier = Modifier
                    .size(58.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(palette.surface)
                    .border(0.75.dp, palette.lineStrong, RoundedCornerShape(12.dp)),
            ) {
                rememberDataUrlBitmap(image.dataUrl)?.let { bitmap ->
                    Image(
                        bitmap = bitmap,
                        contentDescription = null,
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Crop,
                    )
                }
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .size(28.dp)
                        .clickable(interactionSource = null, indication = null) { onRemoveImage(image.id) },
                    contentAlignment = Alignment.TopEnd,
                ) {
                    Box(
                        modifier = Modifier
                            .padding(3.dp)
                            .size(17.dp)
                            .clip(CircleShape)
                            .background(Color.Black.copy(alpha = 0.68f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = stringResource(R.string.ui_remove_image_089db3),
                            modifier = Modifier.size(10.dp),
                            tint = Color.White,
                        )
                    }
                }
            }
        }
    }
}

private fun buildInstrumentGoalPrompt(goal: String, round: Int): String = buildString {
    append(AppStrings.get(R.string.icr_000)).append(goal).append("\n\n")
    append(AppStrings.get(R.string.icr_001)).append(round).append(AppStrings.get(R.string.icr_002))
    append(AppStrings.get(R.string.icr_003))
    append(AppStrings.get(R.string.icr_004))
    append(AppStrings.get(R.string.icr_005))
    append(AppStrings.get(R.string.icr_006))
    append(AppStrings.get(R.string.icr_007))
    append(AppStrings.get(R.string.icr_008))
    append(AppStrings.get(R.string.icr_009))
    append(AppStrings.get(R.string.icr_010))
    append(AppStrings.get(R.string.icr_011))
}

// =============================================================================
// 9. 内部轻量操作按钮与模式拨片
// =============================================================================

@Composable
private fun ModePillTab(
    label: String,
    selected: Boolean,
    accentSelected: Boolean,
    onClick: () -> Unit,
) {
    val palette = LocalInstrumentPalette.current
    val bg by animateColorAsState(
        targetValue = when {
            selected && accentSelected -> palette.accent
            selected -> palette.elevated
            else -> Color.Transparent
        },
        animationSpec = tween(160),
        label = "mode_pill_bg",
    )
    Text(
        text = label,
        style = MonoMetaStyle.copy(fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium),
        color = when {
            selected && accentSelected -> Color.White
            selected -> palette.textPrimary
            else -> palette.textSecondary
        },
        modifier = Modifier
            .clip(CircleShape)
            .background(bg)
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 4.dp),
    )
}

@Composable
private fun InstrumentActionButton(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    enabled: Boolean = true,
    tint: Color? = null,
) {
    val palette = LocalInstrumentPalette.current
    IconButton(
        onClick = onClick,
        enabled = enabled,
        minWidth = 32.dp,
        minHeight = 32.dp,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            modifier = Modifier.size(15.dp),
            tint = when {
                !enabled -> palette.textMuted.copy(alpha = 0.4f)
                tint != null -> tint
                else -> palette.textMuted
            },
        )
    }
}

@Composable
private fun InstrumentTooltipAction(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            modifier = Modifier.size(15.dp),
            tint = MiuixTheme.colorScheme.onSurface,
        )
        Text(
            text = label,
            style = MiuixTheme.textStyles.body2,
            color = MiuixTheme.colorScheme.onSurface,
        )
    }
}
