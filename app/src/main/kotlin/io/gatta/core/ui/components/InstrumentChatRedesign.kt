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
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.graphics.shadow.Shadow
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.unit.DpOffset
import top.yukonga.miuix.kmp.blur.BlendColorEntry
import top.yukonga.miuix.kmp.blur.BlurColors
import top.yukonga.miuix.kmp.blur.textureBlur
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.isUnspecified
import androidx.compose.ui.graphics.takeOrElse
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
    val surfaceTop: Color = Color.Unspecified,
    val elevatedTop: Color = Color.Unspecified,
    val highlight: Color = Color(0x14FFFFFF),
    val shadow: Color = Color.Black,
    val shadowAlpha: Float = 0.4f,
    val canvasTop: Color = Color.Unspecified,
    val canvasBottom: Color = Color.Unspecified,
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
        accent = Color(0xFFF0583A),
        accentSoft = Color(0x20F0583A),
        ok = Color(0xFF28C878),
        veilOverlay = Color.Transparent,
        surfaceTop = Color(0xFF191B20),
        elevatedTop = Color(0xFF23262D),
        highlight = Color(0x1AFFFFFF),
        shadow = Color.Black,
        shadowAlpha = 0.55f,
        canvasTop = Color(0xFF111216),
        canvasBottom = Color(0xFF0A0B0D),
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
        accent = Color(0xFFD4462A),
        accentSoft = Color(0x18D4462A),
        ok = Color(0xFF159957),
        veilOverlay = Color.Transparent,
        surfaceTop = Color(0xFFF1EEE7),
        elevatedTop = Color(0xFFFFFFFF),
        highlight = Color(0xD9FFFFFF),
        shadow = Color(0xFF3B2F20),
        shadowAlpha = 0.10f,
        canvasTop = Color(0xFFF8F6F1),
        canvasBottom = Color(0xFFF1EEE6),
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
        accent = Color(0xFFF26446),
        accentSoft = Color(0x2AF26446),
        ok = Color(0xFF34D399),
        veilOverlay = Color(0xBD0B0D12),
        surfaceTop = Color(0xB81B1F28),
        elevatedTop = Color(0xE0222631),
        highlight = Color(0x26FFFFFF),
        shadow = Color.Black,
        shadowAlpha = 0.35f,
        canvasTop = Color.Transparent,
        canvasBottom = Color.Transparent,
    )

    fun forMode(mode: InstrumentSurfaceMode): InstrumentPalette = when (mode) {
        InstrumentSurfaceMode.INK -> Ink
        InstrumentSurfaceMode.PAPER -> Paper
        InstrumentSurfaceMode.VEIL -> Veil
    }
}

val LocalInstrumentPalette = compositionLocalOf { InstrumentPalettes.Ink }

internal val MonoMetaStyle = TextStyle(
    fontFamily = FontFamily.Monospace,
    fontSize = 10.sp,
    fontWeight = FontWeight.Medium,
    letterSpacing = 1.1.sp,
    fontFeatureSettings = "tnum",
)

internal val MonoLabelStyle = TextStyle(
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
    val inherited = LocalInstrumentPalette.current
    val palette = if (inherited.mode == mode) inherited else InstrumentPalettes.forMode(mode)
    val bgModifier = when {
        mode == InstrumentSurfaceMode.VEIL -> Modifier.background(palette.veilOverlay)
        else -> palette.canvasBrush()?.let { Modifier.background(it) } ?: Modifier.background(palette.canvas)
    }
    CompositionLocalProvider(LocalInstrumentPalette provides palette) {
        Box(
            modifier = modifier
                .fillMaxSize()
                .then(bgModifier),
        ) {
            content()
        }
    }
}

// =============================================================================
// 2. 高精 16×16 实时语义点阵与 GIF 工坊已迁移至同包 InstrumentDotMatrixEngine.kt
// =============================================================================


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
    val wallpaperBackdrop = LocalWallpaperBackdrop.current
    var inputFocused by remember { mutableStateOf(false) }

    val dockBorderColor by animateColorAsState(
        targetValue = when {
            isGoalLoopMode || goal.active -> palette.accent.copy(alpha = 0.7f)
            inputFocused -> palette.lineStrong
            else -> palette.lineSubtle
        },
        animationSpec = tween(220, easing = InstrumentMotion.Emphasized),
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
                    val chipInteraction = remember { MutableInteractionSource() }
                    Box(
                        modifier = Modifier
                            .pressScale(chipInteraction)
                            .instrumentSurface(
                                shape = CircleShape,
                                elevation = InstrumentElevation.Raised,
                            )
                            .clickable(interactionSource = chipInteraction, indication = null) {
                                onQuickPrompt(prompt)
                            }
                            .padding(horizontal = 13.dp, vertical = 7.dp),
                    ) {
                        Text(
                            text = prompt,
                            style = TextStyle(fontSize = 12.5.sp, fontWeight = FontWeight.Medium),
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

        val dockShape = RoundedCornerShape(26.dp)
        val dockSurfaceModifier = if (wallpaperBackdrop != null) {
            Modifier
                .dropShadow(
                    dockShape,
                    Shadow(radius = 28.dp, color = palette.shadow, offset = DpOffset(0.dp, 10.dp), alpha = palette.shadowAlpha),
                )
                .textureBlur(
                    backdrop = wallpaperBackdrop,
                    shape = dockShape,
                    blurRadius = 28f,
                    colors = BlurColors(
                        blendColors = listOf(BlendColorEntry(palette.dockBg)),
                    ),
                )
                .border(0.75.dp, Brush.verticalGradient(listOf(palette.highlight, dockBorderColor)), dockShape)
        } else {
            Modifier.instrumentSurface(
                shape = dockShape,
                elevation = InstrumentElevation.Floating,
                borderColor = dockBorderColor,
            )
        }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .onGloballyPositioned { coordinates ->
                    inputContainerTopPx = coordinates.positionInWindow().y.roundToInt()
                }
                .then(dockSurfaceModifier),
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
                                    goal.statusText.takeIf { it.isNotBlank() }?.let { "$it · ${goal.text}" }
                                        ?: "LOOP R${goal.rounds.coerceAtLeast(1)} · ${goal.text}"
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
                                        val cid = conversationId ?: return@clickable
                                        if (goal.active) {
                                            io.gatta.core.agent.taskqueue.LongTaskOrchestrator.stopGoal(cid)
                                            if (isStreaming) onStop()
                                        } else {
                                            val target = AgentGoalStore.get(cid).text
                                            if (target.isNotBlank()) {
                                                io.gatta.core.agent.taskqueue.LongTaskOrchestrator.startGoal(cid, target)
                                            }
                                        }
                                    }
                                    .padding(horizontal = 6.dp, vertical = 2.dp),
                            )
                            Box(
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .clickable {
                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        val cid = conversationId ?: return@clickable
                                        io.gatta.core.agent.taskqueue.LongTaskOrchestrator.clearGoal(cid)
                                    }
                                    .padding(4.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Close,
                                    contentDescription = stringResource(R.string.action_close),
                                    modifier = Modifier.size(12.dp),
                                    tint = palette.textMuted,
                                )
                            }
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
                        .focusRequester(focusRequester)
                        .onFocusChanged { inputFocused = it.isFocused },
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
                            io.gatta.core.agent.taskqueue.LongTaskOrchestrator.startGoal(conversationId, submittedText)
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
                val sendInteraction = remember { MutableInteractionSource() }
                val primaryBtnBg by animateColorAsState(
                    targetValue = when {
                        showPrimaryStop -> palette.elevated
                        canSend -> palette.accent
                        else -> palette.surface
                    },
                    animationSpec = tween(160, easing = InstrumentMotion.Emphasized),
                    label = "instrument_send_bg",
                )
                val primaryBtnBrush = if (canSend && !showPrimaryStop) {
                    Brush.verticalGradient(
                        listOf(lerp(palette.accent, Color.White, 0.14f), palette.accent),
                    )
                } else {
                    SolidColor(primaryBtnBg)
                }
                val btnSize = ChatInputActionIconSize + 4.dp
                Box(
                    modifier = Modifier
                        .size(ChatInputActionSize)
                        .pressScale(sendInteraction)
                        .clip(CircleShape)
                        .combinedClickable(
                            interactionSource = sendInteraction,
                            indication = null,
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
                    if (showPrimaryStop) {
                        val spinTransition = rememberInfiniteTransition(label = "stop_ring")
                        val spinAngle by spinTransition.animateFloat(
                            initialValue = 0f,
                            targetValue = 360f,
                            animationSpec = infiniteRepeatable(
                                animation = tween(1100, easing = LinearEasing),
                                repeatMode = RepeatMode.Restart,
                            ),
                            label = "stop_ring_angle",
                        )
                        Canvas(modifier = Modifier.size(btnSize + 6.dp)) {
                            drawArc(
                                color = palette.accent,
                                startAngle = spinAngle,
                                sweepAngle = 90f,
                                useCenter = false,
                                style = Stroke(width = 1.5.dp.toPx(), cap = StrokeCap.Round),
                            )
                        }
                    }
                    Box(
                        modifier = Modifier
                            .size(btnSize)
                            .then(
                                if (canSend && !showPrimaryStop) {
                                    Modifier.dropShadow(
                                        CircleShape,
                                        Shadow(radius = 10.dp, color = palette.accent, alpha = 0.35f),
                                    )
                                } else {
                                    Modifier
                                },
                            )
                            .clip(CircleShape)
                            .background(primaryBtnBrush)
                            .border(
                                width = 0.75.dp,
                                color = if (canSend && !showPrimaryStop) palette.accent.copy(alpha = 0.6f) else palette.lineStrong,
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
    val interactionSource = remember { MutableInteractionSource() }
    val bg by animateColorAsState(
        targetValue = when {
            selected && accentSelected -> palette.accent
            selected -> palette.elevated
            else -> Color.Transparent
        },
        animationSpec = InstrumentMotion.soft(),
        label = "mode_pill_bg",
    )
    Text(
        text = label,
        style = TextStyle(
            fontSize = 12.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
        ),
        color = when {
            selected && accentSelected -> Color.White
            selected -> palette.textPrimary
            else -> palette.textSecondary
        },
        modifier = Modifier
            .pressScale(interactionSource)
            .clip(CircleShape)
            .background(bg)
            .clickable(interactionSource = interactionSource, indication = null, onClick = onClick)
            .padding(horizontal = 11.dp, vertical = 4.dp),
    )
}

@Composable
internal fun InstrumentActionButton(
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
internal fun InstrumentTooltipAction(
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
