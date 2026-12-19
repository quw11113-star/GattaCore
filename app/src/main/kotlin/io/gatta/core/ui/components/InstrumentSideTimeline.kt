package io.gatta.core.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.gatta.core.agent.model.AgentFileReferencePromptCodec
import io.gatta.core.ui.model.UserMessageUi
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.withTimeoutOrNull
import top.yukonga.miuix.kmp.basic.Text
import androidx.compose.ui.res.stringResource
import io.gatta.core.R

@Immutable
internal data class SideTimelineTopic(
    val ordinal: Int,
    val preview: String,
    val lazyListIndex: Int,
)

/**
 * 独创侧边极细时间线：
 * - 静止态：紧贴屏幕右缘的一根 2dp 极细脊线 + 当前阅读位置朱红微点，几乎零视觉干扰。
 * - 长按态（按住右侧细线 ≥ 160ms）：平滑展开为「阶梯状钟形起伏刻度」，手指上下滑动时
 *   相邻刻度逐级凹凸起伏并伴随轻微触觉反馈，同时在手指左侧浮现当前指向轮次的主题预览胶囊；
 * - 松手立即平滑滚动跳转到对应对话主题。
 */
@Composable
internal fun InstrumentSideTimelineOverlay(
    timelineEntries: List<AgentTimelineEntry>,
    hasEarlierMessages: Boolean,
    scrollState: LazyListState,
    onJumpToLazyIndex: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val roundTemplate = stringResource(R.string.gatta_timeline_round_placeholder)
    val topics = remember(timelineEntries, hasEarlierMessages, roundTemplate) {
        val offset = if (hasEarlierMessages) 1 else 0
        var seq = 0
        buildList {
            timelineEntries.forEachIndexed { idx, entry ->
                val msg = (entry as? AgentTimelineEntry.Message)?.message
                if (msg is UserMessageUi && !msg.hidden) {
                    seq += 1
                    val roundFallback = roundTemplate.format(seq)
                    val parsed = AgentFileReferencePromptCodec.parse(msg.content)
                    val clean = parsed.request
                        .ifBlank { msg.content }
                        .replace(TIMELINE_WHITESPACE_REGEX, " ")
                        .trim()
                        .ifBlank { roundFallback }
                    add(
                        SideTimelineTopic(
                            ordinal = seq,
                            preview = clean.take(64),
                            lazyListIndex = idx + offset,
                        ),
                    )
                }
            }
        }
    }

    // 至少有 2 个对话主题时才展示侧边快速跳转时间线
    if (topics.size < 2) return

    val palette = LocalInstrumentPalette.current
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current

    var expanded by remember { mutableStateOf(false) }
    var focusedIndex by remember { mutableIntStateOf(topics.lastIndex) }
    var fingerYRatio by remember { mutableFloatStateOf(1f) }

    // 静止态下根据列表首可见条目计算进度微点位置
    val restingRatio by remember(scrollState, topics) {
        derivedStateOf {
            val total = scrollState.layoutInfo.totalItemsCount.coerceAtLeast(1)
            val first = scrollState.firstVisibleItemIndex
            (first.toFloat() / (total - 1).coerceAtLeast(1).toFloat()).coerceIn(0f, 1f)
        }
    }

    val hairlineAlpha by animateFloatAsState(
        targetValue = if (expanded) 0f else 1f,
        animationSpec = tween(160, easing = InstrumentMotion.Emphasized),
        label = "timeline_hairline_alpha",
    )
    val staircaseAlpha by animateFloatAsState(
        targetValue = if (expanded) 1f else 0f,
        animationSpec = tween(180, easing = InstrumentMotion.Emphasized),
        label = "timeline_staircase_alpha",
    )

    // 限制屏幕上同时绘制的阶梯刻度最多 24 根，超长对话自动均匀映射采样
    val visibleTopics = remember(topics) {
        if (topics.size <= 24) {
            topics
        } else {
            val stride = (topics.size - 1).toFloat() / 23f
            List(24) { i ->
                topics[(i * stride).roundToInt().coerceIn(0, topics.lastIndex)]
            }
        }
    }
    val safeFocusIdx = focusedIndex.coerceIn(0, visibleTopics.lastIndex)

    BoxWithConstraints(
        modifier = modifier
            .fillMaxHeight()
            .width(268.dp),
        contentAlignment = Alignment.CenterEnd,
    ) {
        val trackHeightPx = with(density) { maxHeight.toPx() }.coerceAtLeast(1f)

        // 1. 左侧浮动主题预览胶囊（仅长按展开时浮现，紧贴当前手指纵坐标）
        val capsuleHeightDp = 76.dp
        val capsuleOffsetY = with(density) {
            val rawY = fingerYRatio * trackHeightPx - (capsuleHeightDp.toPx() / 2f)
            rawY.coerceIn(8.dp.toPx(), (trackHeightPx - capsuleHeightDp.toPx() - 8.dp.toPx()).coerceAtLeast(8.dp.toPx()))
                .roundToInt()
        }

        AnimatedVisibility(
            visible = expanded,
            enter = fadeIn(tween(160, easing = InstrumentMotion.Emphasized)) + scaleIn(tween(180, easing = InstrumentMotion.Emphasized), initialScale = 0.92f),
            exit = fadeOut(tween(120, easing = InstrumentMotion.EmphasizedAccelerate)) + scaleOut(tween(140, easing = InstrumentMotion.EmphasizedAccelerate), targetScale = 0.94f),
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(end = 46.dp)
                .offset { IntOffset(0, capsuleOffsetY) },
        ) {
            val current = visibleTopics[safeFocusIdx]
            Column(
                modifier = Modifier
                    .width(214.dp)
                    .instrumentSurface(
                        shape = RoundedCornerShape(16.dp),
                        elevation = InstrumentElevation.Floating,
                        borderColor = palette.accent.copy(alpha = 0.55f),
                    )
                    .padding(horizontal = 13.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "TURN ${current.ordinal.toString().padStart(2, '0')}",
                        style = InstrumentType.monoBadge.copy(fontSize = 9.5.sp),
                        color = palette.accent,
                    )
                    Text(
                        text = "${current.ordinal} / ${topics.size}",
                        style = InstrumentType.monoCaption,
                        color = palette.textMuted,
                    )
                }
                Text(
                    text = current.preview,
                    style = InstrumentType.rowTitle.copy(
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        lineHeight = 17.sp,
                    ),
                    color = palette.textPrimary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = stringResource(R.string.gatta_timeline_release_jump),
                    style = InstrumentType.caption.copy(fontSize = 10.sp),
                    color = palette.textMuted,
                )
            }
        }

        // 2. 右侧 38dp 隐形长按触控热区（静止态只显 2dp 细线，长按瞬间弹出阶梯起伏刻度）
        Box(
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .fillMaxHeight()
                .width(38.dp)
                .pointerInput(visibleTopics) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        val downId = down.id
                        var isExpandedNow = false
                        var lastIdx = -1

                        fun updateSelectionFromY(yPx: Float) {
                            val ratio = (yPx / size.height.coerceAtLeast(1)).coerceIn(0f, 1f)
                            fingerYRatio = ratio
                            val idx = (ratio * (visibleTopics.size - 1)).roundToInt()
                                .coerceIn(0, visibleTopics.lastIndex)
                            if (idx != lastIdx) {
                                lastIdx = idx
                                focusedIndex = idx
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            }
                        }

                        // 等待 165ms 长按触发；若期间抬起或横向明显滑动则放行给聊天列表正常滚动
                        val releasedBeforeLongPress = withTimeoutOrNull(165L) {
                            while (true) {
                                val ev = awaitPointerEvent()
                                val ch = ev.changes.firstOrNull { it.id == downId } ?: return@withTimeoutOrNull true
                                if (!ch.pressed) return@withTimeoutOrNull true
                                if (abs(ch.position.x - down.position.x) > 18f ||
                                    abs(ch.position.y - down.position.y) > 28f
                                ) {
                                    return@withTimeoutOrNull true
                                }
                            }
                        }

                        if (releasedBeforeLongPress == true) {
                            return@awaitEachGesture
                        }

                        // 长按生效：弹出阶梯波纹
                        isExpandedNow = true
                        expanded = true
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        updateSelectionFromY(down.position.y)

                        var committed = false
                        while (true) {
                            val ev = awaitPointerEvent()
                            val ch = ev.changes.firstOrNull { it.id == downId } ?: break
                            ch.consume()
                            if (!ch.pressed) {
                                committed = true
                                break
                            }
                            updateSelectionFromY(ch.position.y)
                        }

                        if (isExpandedNow) {
                            expanded = false
                            if (committed && lastIdx in visibleTopics.indices) {
                                haptic.performHapticFeedback(HapticFeedbackType.Confirm)
                                onJumpToLazyIndex(visibleTopics[lastIdx].lazyListIndex)
                            }
                        }
                    }
                }
                .padding(end = 6.dp),
            contentAlignment = Alignment.CenterEnd,
        ) {
            // A. 静止态：2dp 极细竖线 + 朱红阅读进度微点
            Box(
                modifier = Modifier
                    .fillMaxHeight()
                    .width(5.dp)
                    .graphicsLayer { alpha = hairlineAlpha },
                contentAlignment = Alignment.TopCenter,
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxHeight()
                        .width(2.dp)
                        .clip(CircleShape)
                        .background(palette.lineStrong.copy(alpha = 0.72f)),
                )
                val thumbOffsetPx = ((trackHeightPx - with(density) { 22.dp.toPx() }) * restingRatio)
                    .coerceAtLeast(0f)
                    .roundToInt()
                Box(
                    modifier = Modifier
                        .offset { IntOffset(0, thumbOffsetPx) }
                        .width(4.dp)
                        .height(22.dp)
                        .clip(CircleShape)
                        .background(palette.accent),
                )
            }

            // B. 长按展开态：阶梯状钟形起伏刻度轨道
            Column(
                modifier = Modifier
                    .fillMaxHeight()
                    .graphicsLayer { alpha = staircaseAlpha }
                    .padding(vertical = 4.dp),
                verticalArrangement = Arrangement.SpaceBetween,
                horizontalAlignment = Alignment.End,
            ) {
                visibleTopics.forEachIndexed { idx, _ ->
                    val dist = abs(idx - safeFocusIdx)
                    val targetWidth = when (dist) {
                        0 -> 28.dp
                        1 -> 20.dp
                        2 -> 14.dp
                        3 -> 9.dp
                        else -> 6.dp
                    }
                    val targetHeight = when (dist) {
                        0 -> 4.dp
                        1 -> 3.dp
                        else -> 2.dp
                    }
                    val animatedWidth by animateDpAsState(
                        targetValue = if (expanded) targetWidth else 4.dp,
                        animationSpec = spring(
                            dampingRatio = Spring.DampingRatioNoBouncy,
                            stiffness = Spring.StiffnessMedium,
                        ),
                        label = "stair_w_$idx",
                    )
                    val barColor = when (dist) {
                        0 -> palette.accent
                        1 -> palette.textPrimary
                        2 -> palette.textSecondary
                        else -> palette.lineStrong
                    }
                    Box(
                        modifier = Modifier
                            .width(animatedWidth)
                            .height(targetHeight)
                            .clip(CircleShape)
                            .background(barColor),
                    )
                }
            }
        }
    }
}

private val TIMELINE_WHITESPACE_REGEX = Regex("\\s+")
