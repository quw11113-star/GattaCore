package io.gatta.core.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.gatta.core.R
import io.gatta.core.agent.overlay.toolDisplayName
import io.gatta.core.ui.markdown.MarkdownTone
import io.gatta.core.ui.markdown.StaticMarkdown
import io.gatta.core.ui.markdown.StreamingMarkdown
import io.gatta.core.ui.markdown.StreamingMarkdownState
import io.gatta.core.ui.model.AgentChatMessageUi
import io.gatta.core.ui.model.ThinkingMessageUi
import io.gatta.core.ui.model.ToolActivityMessageUi
import io.gatta.core.ui.model.ToolActivityStatusUi
import io.gatta.core.ui.model.ToolSummaryMessageUi
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text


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
    DisposableEffect(retainedStreamingState) {
        retainedStreamingState?.attachContent()
        onDispose { retainedStreamingState?.detachContent() }
    }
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
                    val completedDocument = state?.snapshot?.completedDocumentFor(message.content)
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
                            parsed = completedDocument,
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

