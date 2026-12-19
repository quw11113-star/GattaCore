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
        animationSpec = tween(200, easing = InstrumentMotion.Emphasized),
        label = "think_chevron",
    )

    val containerModifier = if (compact) {
        modifier.fillMaxWidth()
    } else {
        modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 4.dp)
            .instrumentSurface(
                shape = RoundedCornerShape(16.dp),
                elevation = InstrumentElevation.Raised,
            )
    }

    Box(modifier = containerModifier) {
        Column(modifier = Modifier.fillMaxWidth()) {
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
                enter = InstrumentMotion.expandVertical(),
                exit = InstrumentMotion.collapseVertical(),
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
        if (!compact) {
            InstrumentHairlineSweep(
                active = message.isStreaming,
                modifier = Modifier.align(Alignment.TopCenter),
            )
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
    val rotation by animateFloatAsState(
        if (expanded) 90f else 0f,
        tween(200, easing = InstrumentMotion.Emphasized),
        label = "tool_chevron",
    )

    Box(
        modifier = modifier
            .fillMaxWidth()
            .instrumentSurface(
                shape = RoundedCornerShape(16.dp),
                elevation = InstrumentElevation.Raised,
            ),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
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

            AnimatedVisibility(
                visible = expanded && !outputDetail.isNullOrBlank(),
                enter = InstrumentMotion.expandVertical(),
                exit = InstrumentMotion.collapseVertical(),
            ) {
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
        InstrumentHairlineSweep(
            active = isRunning,
            modifier = Modifier.align(Alignment.TopCenter),
        )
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
        animationSpec = tween(200, easing = InstrumentMotion.Emphasized),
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

    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = if (assistantOverlay) 16.dp else 20.dp, vertical = 4.dp)
            .instrumentSurface(
                shape = RoundedCornerShape(16.dp),
                elevation = InstrumentElevation.Raised,
            ),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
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
                enter = InstrumentMotion.expandVertical(),
                exit = InstrumentMotion.collapseVertical(),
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
        InstrumentHairlineSweep(
            active = working,
            modifier = Modifier.align(Alignment.TopCenter),
        )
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

