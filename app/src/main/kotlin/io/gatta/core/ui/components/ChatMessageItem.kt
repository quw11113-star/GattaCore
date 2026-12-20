package io.gatta.core.ui.components

import android.graphics.BitmapFactory
import android.util.Base64
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Compress
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.gatta.core.R
import io.gatta.core.agent.overlay.toolDisplayName
import io.gatta.core.ui.markdown.StreamingMarkdownState
import io.gatta.core.ui.model.AgentChatMessageUi
import io.gatta.core.ui.model.AgentMessageUi
import io.gatta.core.ui.model.RunTraceMessageUi
import io.gatta.core.ui.model.SuggestionChipsMessageUi
import io.gatta.core.ui.model.SystemNoticeCode
import io.gatta.core.ui.model.SystemNoticeMessageUi
import io.gatta.core.ui.model.ThinkingMessageUi
import io.gatta.core.ui.model.ToolActivityMessageUi
import io.gatta.core.ui.model.ToolSummaryMessageUi
import io.gatta.core.ui.model.UserMessageUi
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.squircle.squircleBorder
import top.yukonga.miuix.kmp.squircle.squircleSurface
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
internal fun rememberDataUrlBitmap(dataUrl: String) = remember(dataUrl) {
    decodeDataUrlBitmap(dataUrl)
}

internal fun decodeDataUrlBitmap(dataUrl: String): ImageBitmap? {
    val base64 = dataUrl.substringAfter("base64,", "")
    if (base64.isBlank()) return null
    return runCatching {
        val bytes = Base64.decode(base64, Base64.NO_WRAP)
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
    }.getOrNull()
}

/**
 * 只有正在执行的状态才持有无限动画。历史思考和工具条目保持静态，避免长会话里
 * 每个已完成节点都持续产生帧时钟与状态更新。
 */
@Composable
internal fun rememberActivePulse(
    active: Boolean,
    label: String,
): Float {
    if (!active) return 1f
    val transition = rememberInfiniteTransition(label = label)
    val alpha by transition.animateFloat(
        initialValue = 0.58f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(820, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "${label}_alpha",
    )
    return alpha
}

@Composable
internal fun ChatMessageItem(
    turnIndex: Int = 1,
    message: AgentChatMessageUi,
    onSuggestionClick: (String) -> Unit,
    onRunTraceClick: () -> Unit,
    onOpenBrowser: () -> Unit,
    showBrowserShortcut: Boolean,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
    assistantOverlay: Boolean = false,
    retainedStreamingState: StreamingMarkdownState? = null,
    showCopyAction: Boolean = true,
    showMessageActions: Boolean = false,
    messageActionsEnabled: Boolean = true,
    isEditing: Boolean = false,
    onEditMessage: (String) -> Unit = {},
    onDeleteMessage: (String) -> Unit = {},
    onRegenerateMessage: (String) -> Unit = {},
    onSelectReplyCandidate: (String, Int) -> Unit = { _, _ -> },
) {
    // 入场动画：新消息淡入并轻微上浮，给内容一点“落地”的重量感。
    // 在 graphicsLayer lambda 内读取 State.value，避免每帧触发消息子树重组。
    var appeared by remember(message.id) { mutableStateOf(false) }
    LaunchedEffect(message.id) { appeared = true }
    val entranceAlpha = animateFloatAsState(
        targetValue = if (appeared) 1f else 0f,
        animationSpec = tween(durationMillis = 280, easing = InstrumentMotion.Emphasized),
        label = "message-entrance-alpha",
    )
    val entranceOffset = animateDpAsState(
        targetValue = if (appeared) 0.dp else 8.dp,
        animationSpec = tween(durationMillis = 280, easing = InstrumentMotion.Emphasized),
        label = "message-entrance-offset",
    )

    Box(
        modifier = Modifier.graphicsLayer {
            alpha = entranceAlpha.value
            translationY = entranceOffset.value.toPx()
        },
    ) {
        when (message) {
            // 目标推进的隐藏边界：不画气泡，但保留在列表里划分轮次。
            is UserMessageUi -> if (!message.hidden) InstrumentUserEntry(
                turnIndex = turnIndex,
                message = message,
                actionsEnabled = messageActionsEnabled,
                isEditing = isEditing,
                onEdit = { onEditMessage(message.id) },
                onDelete = { onDeleteMessage(message.id) },
                modifier = modifier,
            )
            is AgentMessageUi -> Column {
                InstrumentAgentEntry(
                    turnIndex = turnIndex,
                    agentLabel = "GATTA CORE",
                    message = message,
                    retainedStreamingState = retainedStreamingState,
                    showCopyAction = showCopyAction,
                    showMessageActions = showMessageActions,
                    messageActionsEnabled = messageActionsEnabled,
                    onDelete = { onDeleteMessage(message.id) },
                    onRegenerate = { onRegenerateMessage(message.id) },
                    onEdit = { onEditMessage(message.id) },
                    onSelectCandidate = { idx -> onSelectReplyCandidate(message.id, idx) },
                    onActionClick = onSuggestionClick,
                    modifier = modifier,
                )
            }
            is SystemNoticeMessageUi -> if (message.code == SystemNoticeCode.ContextCompaction) {
                ContextCompactionMarker(message = message, modifier = modifier)
            } else {
                InstrumentAgentEntry(
                    turnIndex = turnIndex,
                    agentLabel = "SYSTEM NOTICE",
                    message = AgentMessageUi(
                        id = message.id,
                        content = buildString {
                            append(
                                stringResource(
                                    when (message.code) {
                                        SystemNoticeCode.Stopped -> R.string.system_notice_stopped
                                        SystemNoticeCode.EmptyResult -> R.string.system_notice_empty_result
                                        SystemNoticeCode.ContextCompaction -> R.string.context_compaction
                                        SystemNoticeCode.ModelRetry -> R.string.system_notice_model_retry
                                        SystemNoticeCode.RuntimeFailed -> R.string.system_notice_runtime_failed
                                        SystemNoticeCode.Interrupted -> R.string.system_notice_interrupted
                                    },
                                ),
                            )
                            message.detail?.takeIf(String::isNotBlank)?.let { detail ->
                                append("\n\n")
                                append(detail)
                            }
                        },
                        renderMarkdown = false,
                    ),
                    retainedStreamingState = null,
                    showCopyAction = showCopyAction,
                    showMessageActions = showMessageActions,
                    messageActionsEnabled = messageActionsEnabled,
                    onDelete = { onDeleteMessage(message.id) },
                    onRegenerate = { onRegenerateMessage(message.id) },
                    modifier = modifier,
                )
            }
            is ThinkingMessageUi -> InstrumentThinkingTape(
                message = message,
                retainedStreamingState = retainedStreamingState,
                modifier = modifier,
            )
            is RunTraceMessageUi -> RunTraceRow(message = message, onClick = onRunTraceClick, modifier = modifier)
            is ToolActivityMessageUi -> ToolActivityInline(
                message = message,
                onOpenBrowser = onOpenBrowser,
                showBrowserShortcut = showBrowserShortcut,
                modifier = modifier,
                compact = compact,
            )
            is ToolSummaryMessageUi -> ToolSummaryInline(message = message, modifier = modifier, compact = compact)
            is SuggestionChipsMessageUi -> SuggestionChipsRow(message = message, onSuggestionClick = onSuggestionClick, modifier = modifier)
        }
    }
}

// ── 上下文压缩：时间线中的轻量胶囊标记 ─────────────────────────────────

/**
 * 压缩不是一轮对话结果，而是上下文维护事件；用居中胶囊标记与助手正文区分，
 * 进行中通过图标脉冲反馈，结束后保留压缩前后的 token 信息。
 */
@Composable
private fun ContextCompactionMarker(
    message: SystemNoticeMessageUi,
    modifier: Modifier = Modifier,
) {
    val chatUiTokens = LocalChatUiTokens.current
    val pulseAlpha = rememberActivePulse(active = message.running, label = "compaction_pulse")
    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            modifier = Modifier
                .clip(RoundedCornerShape(percent = 50))
                .background(chatUiTokens.glassSurface)
                .padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Rounded.Compress,
                contentDescription = null,
                modifier = Modifier
                    .size(12.dp)
                    .graphicsLayer(alpha = if (message.running) pulseAlpha else 1f),
                tint = if (message.running) {
                    MiuixTheme.colorScheme.primary
                } else {
                    MiuixTheme.colorScheme.onSurfaceVariantSummary
                },
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = message.detail?.takeIf(String::isNotBlank)
                    ?: stringResource(R.string.context_compaction),
                style = MiuixTheme.textStyles.footnote1,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                maxLines = 1,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
            )
        }
    }
}

/** 思考卡片与运行记录等全宽描边卡片共用的圆角与描边强度，相邻时轮廓一致。 */
private val ChatCardCorner = 14.dp

/** 回答操作按钮的触控尺寸。 */
internal val AnswerActionSize = 36.dp

// ── Run trace：轻量入口行 ─────────────────────────────────────────────

@Composable
private fun RunTraceRow(
    message: RunTraceMessageUi,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val chatUiTokens = LocalChatUiTokens.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 4.dp)
            .squircleSurface(color = chatUiTokens.glassSurface, cornerRadius = ChatCardCorner)
            .squircleBorder(
                width = 0.5.dp,
                color = chatUiTokens.glassBorder.copy(alpha = 0.4f),
                cornerRadius = ChatCardCorner,
            )
            .clickable(onClick = onClick)
            .padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = Icons.Rounded.Check,
            contentDescription = null,
            modifier = Modifier.size(15.dp),
            tint = MiuixTheme.colorScheme.primary,
        )
        Spacer(modifier = Modifier.width(8.dp))
        Text(
            text = stringResource(R.string.ui_available_capacity_743337),
            style = MiuixTheme.textStyles.body2,
            color = MiuixTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f),
        )
        Icon(
            imageVector = Icons.Rounded.ChevronRight,
            contentDescription = null,
            modifier = Modifier.size(14.dp),
            tint = MiuixTheme.colorScheme.onSurfaceVariantSummary.copy(alpha = 0.7f),
        )
    }
}

// ── 工具摘要 ──────────────────────────────────────────────────────────

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ToolSummaryInline(
    message: ToolSummaryMessageUi,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
) {
    FlowRow(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = if (compact) 10.dp else 20.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        message.tools.forEach { tool ->
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .background(LocalChatUiTokens.current.glassSurface)
                    .border(
                        0.5.dp,
                        LocalChatUiTokens.current.glassBorder.copy(alpha = 0.4f),
                        RoundedCornerShape(10.dp),
                    )
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = iconForTool(tool),
                    contentDescription = null,
                    modifier = Modifier.size(12.dp),
                    tint = MiuixTheme.colorScheme.onSurfaceVariantSummary
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = toolDisplayName(tool),
                    style = MiuixTheme.textStyles.footnote2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                )
            }
        }
    }
}

// ── 建议语 ────────────────────────────────────────────────────────────

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SuggestionChipsRow(
    message: SuggestionChipsMessageUi,
    onSuggestionClick: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    FlowRow(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        message.prompts.forEach { prompt ->
            Text(
                text = prompt,
                style = MiuixTheme.textStyles.footnote1,
                color = MiuixTheme.colorScheme.onSurface,
                modifier = Modifier
                    .clip(RoundedCornerShape(percent = 50))
                    .background(LocalChatUiTokens.current.glassSurface)
                    .clickable { onSuggestionClick(prompt) }
                    .padding(horizontal = 14.dp, vertical = 8.dp),
            )
        }
    }
}

