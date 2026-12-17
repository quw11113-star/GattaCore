package io.gatta.core.ui.app

import androidx.compose.animation.core.spring
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.AnchoredDraggableState
import androidx.compose.foundation.gestures.DraggableAnchors
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.animateTo
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.runtime.collectAsState
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

/**
 * 首页横向三层：对话侧栏 / 主聊天 / Agent 社区。
 *
 * 位置以像素计：0 = 主聊天；正值向右推开对话侧栏；负值向左推开 Agent 社区。
 * 手势由整个容器持有，聊天列表的纵向滚动仍由子级优先消费；
 * 侧栏与社区都是同一份组合，避免每次滑动重建列表或重新拉取会话。
 */
internal enum class AgentDeckAnchor { Conversations, Chat, Community }

private object AgentDeckMetrics {
    const val ScrimAlpha = 0.16f
    const val Stiffness = 146f
    const val VisibilityThresholdPx = 0.5f
}

@Composable
internal fun AgentSwipeDeck(
    isHome: Boolean,
    isCurrentRoute: Boolean,
    conversationVisible: Boolean,
    onConversationPaneVisibilityChange: (Boolean) -> Unit,
    conversation: (@Composable () -> Unit)?,
    agentCommunity: (@Composable (onBack: () -> Unit) -> Unit)?,
    chrome: @Composable (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (!isHome || conversation == null || agentCommunity == null) {
        Box(modifier = modifier.fillMaxSize()) { chrome(true) }
        return
    }

    val sceneLifecycle by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()
    val interactive = isCurrentRoute && sceneLifecycle == Lifecycle.State.RESUMED

    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val density = LocalDensity.current
        val widthPx = with(density) { maxWidth.toPx() }
        val anchors = remember(widthPx) {
            DraggableAnchors {
                AgentDeckAnchor.Conversations at widthPx
                AgentDeckAnchor.Chat at 0f
                AgentDeckAnchor.Community at -widthPx
            }
        }
        var communityVisible by remember { mutableStateOf(false) }
        val deckState = remember {
            AnchoredDraggableState(
                initialValue = AgentDeckAnchor.Chat,
                anchors = anchors,
            )
        }
        val settle = remember {
            spring<Float>(
                dampingRatio = 1f,
                stiffness = AgentDeckMetrics.Stiffness,
                visibilityThreshold = AgentDeckMetrics.VisibilityThresholdPx,
            )
        }
        val scope = rememberCoroutineScope()
        val leaveCommunity: () -> Unit = {
            communityVisible = false
            onConversationPaneVisibilityChange(false)
        }

        // System predictive-back/back gesture follows the same page stack as horizontal swipes.
        // Without these handlers Home is the NavDisplay root, so Android immediately finishes the app.
        BackHandler(enabled = interactive && deckState.settledValue == AgentDeckAnchor.Community) {
            leaveCommunity()
        }
        BackHandler(enabled = interactive && conversationVisible) {
            communityVisible = false
            onConversationPaneVisibilityChange(false)
        }

        SideEffect { deckState.updateAnchors(anchors) }

        // 外部操作（左上按钮 / 返回键）与滑动落点保持同一份状态。
        LaunchedEffect(conversationVisible, communityVisible, widthPx) {
            val target = when {
                conversationVisible -> AgentDeckAnchor.Conversations
                communityVisible -> AgentDeckAnchor.Community
                else -> AgentDeckAnchor.Chat
            }
            if (deckState.targetValue != target || deckState.settledValue != target) {
                deckState.animateTo(target, settle)
            }
        }

        // 侧栏自己的开关回调只负责驱动这里的锚点，不让它再自行叠加一层横向手势。
        val conversationsPage: @Composable () -> Unit = {
            conversation()
        }

        val chatPage: @Composable () -> Unit = {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .drawWithContent {
                        drawContent()
                        val progress = if (widthPx > 0f) (kotlin.math.abs(deckState.offset) / widthPx) else 0f
                        drawRect(Color.Black, alpha = AgentDeckMetrics.ScrimAlpha * progress)
                    }
                    .background(top.yukonga.miuix.kmp.theme.MiuixTheme.colorScheme.background),
            ) {
                chrome(deckState.settledValue == AgentDeckAnchor.Chat)
            }
        }

        val communityPage: @Composable () -> Unit = {
            Box(Modifier.fillMaxSize()) { agentCommunity(leaveCommunity) }
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .clipToBounds()
                .background(top.yukonga.miuix.kmp.theme.MiuixTheme.colorScheme.background)
                .pointerInput(interactive, widthPx, conversationVisible, communityVisible) {
                    if (!interactive) return@pointerInput
                    val edgeWidthPx = 36.dp.toPx()
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        val startAnchor = deckState.settledValue
                        val startsAtAllowedEdge = when (startAnchor) {
                            AgentDeckAnchor.Chat -> when {
                                down.position.x <= edgeWidthPx -> true
                                down.position.x >= size.width - edgeWidthPx -> true
                                else -> false
                            }
                            AgentDeckAnchor.Conversations -> down.position.x >= size.width - edgeWidthPx
                            AgentDeckAnchor.Community -> down.position.x <= edgeWidthPx
                        }
                        if (!startsAtAllowedEdge) return@awaitEachGesture
                        var totalX = 0f
                        var totalY = 0f
                        var won = false
                        var change = down
                        do {
                            val event = awaitPointerEvent()
                            change = event.changes.firstOrNull { it.id == down.id } ?: break
                            if (!change.pressed) break
                            val delta = change.position - change.previousPosition
                            totalX += delta.x
                            totalY += delta.y
                            if (!won) {
                                if (kotlin.math.abs(totalX) < viewConfiguration.touchSlop &&
                                    kotlin.math.abs(totalY) < viewConfiguration.touchSlop
                                ) continue
                                if (kotlin.math.abs(totalX) <= kotlin.math.abs(totalY)) break
                                won = true
                            }
                            change.consume()
                        } while (change.pressed)

                        if (won && kotlin.math.abs(totalX) > widthPx * 0.24f) {
                            val current = deckState.settledValue
                            val next = when {
                                totalX < 0f && current == AgentDeckAnchor.Chat -> AgentDeckAnchor.Community
                                totalX > 0f && current == AgentDeckAnchor.Chat -> AgentDeckAnchor.Conversations
                                totalX > 0f && current == AgentDeckAnchor.Community -> AgentDeckAnchor.Chat
                                totalX < 0f && current == AgentDeckAnchor.Conversations -> AgentDeckAnchor.Chat
                                else -> current
                            }
                            if (next != current) {
                                if (next == AgentDeckAnchor.Community) {
                                    communityVisible = true
                                    onConversationPaneVisibilityChange(false)
                                } else if (next == AgentDeckAnchor.Conversations) {
                                    communityVisible = false
                                    onConversationPaneVisibilityChange(true)
                                } else {
                                    communityVisible = false
                                    onConversationPaneVisibilityChange(false)
                                }
                            }
                        }
                    }
                },
            contentAlignment = AbsoluteAlignment.TopLeft,
        ) {
            Layout(
                modifier = Modifier.fillMaxSize(),
                content = {
                    conversationsPage()
                    Box(Modifier.fillMaxSize()) { chatPage() }
                    communityPage()
                },
            ) { measurables, constraints ->
                val conversations = measurables[0].measure(
                    Constraints.fixed(constraints.maxWidth, constraints.maxHeight),
                )
                val chat = measurables[1].measure(
                    Constraints.fixed(constraints.maxWidth, constraints.maxHeight),
                )
                val community = measurables[2].measure(
                    Constraints.fixed(constraints.maxWidth, constraints.maxHeight),
                )
                layout(constraints.maxWidth, constraints.maxHeight) {
                    val shift = deckState.offset.takeIf { it.isFinite() } ?: 0f
                    val shiftPx = shift.roundToInt()
                    conversations.placeRelativeWithLayer(shiftPx - constraints.maxWidth, 0)
                    chat.placeRelativeWithLayer(shiftPx, 0)
                    community.placeRelativeWithLayer(shiftPx + constraints.maxWidth, 0)
                }
            }
        }
    }
}
