package io.gatta.core.agent.voice

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.Text

/** 模型建议缺席时的兜底文案：唤醒首屏与生成失败都走这里。 */
internal val GattaAssistantDefaultSuggestions = listOf(
    "帮我总结当前屏幕内容",
    "这个页面怎么操作",
    "屏幕上有什么值得注意的信息",
)

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun GattaAssistantSuggestions(
    onSuggestionClick: (String) -> Unit,
    colors: GattaVoicePanelColors,
    suggestions: List<String> = GattaAssistantDefaultSuggestions,
    modifier: Modifier = Modifier,
    visible: Boolean = true,
    initialDelayMs: Long = 900L,
    onSuggestionLongClick: ((String) -> Unit)? = null,
) {
    if (suggestions.isEmpty()) return
    val haptic = LocalHapticFeedback.current
    AnimatedVisibility(
        visible = visible,
        modifier = modifier,
        enter = EnterTransition.None,
        exit = shrinkVertically(
            shrinkTowards = Alignment.Bottom,
            animationSpec = tween(180, easing = FastOutSlowInEasing),
        ) + fadeOut(tween(140)),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 16.dp, bottom = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            suggestions.forEachIndexed { index, suggestion ->
                val transform = remember(suggestion) { Animatable(0f) }
                val opacity = remember(suggestion) { Animatable(0f) }
                LaunchedEffect(visible, suggestion, initialDelayMs) {
                    if (visible) {
                        transform.snapTo(0f)
                        opacity.snapTo(0f)
                        // 首屏保留入场节奏；回答后动态建议到达即刻浮现。
                        delay(initialDelayMs + (suggestions.lastIndex - index).coerceAtLeast(0) * 80L)
                        coroutineScope {
                            launch {
                                transform.animateTo(
                                    targetValue = 1f,
                                    animationSpec = spring(dampingRatio = 0.7f, stiffness = 109.66f),
                                )
                            }
                            launch { opacity.animateTo(1f, tween(300)) }
                        }
                    } else {
                        coroutineScope {
                            launch { transform.animateTo(0f, tween(140)) }
                            launch { opacity.animateTo(0f, tween(140)) }
                        }
                    }
                }
                Box(
                    modifier = Modifier
                        .height(34.dp)
                        .graphicsLayer {
                            alpha = opacity.value
                            scaleX = transform.value
                            scaleY = transform.value
                            translationY = (1f - transform.value) * 18.dp.toPx()
                        }
                        .clip(CircleShape)
                        .background(colors.input)
                        .border(0.75.dp, colors.chipStroke, CircleShape)
                        .combinedClickable(
                            enabled = visible,
                            onClick = { onSuggestionClick(suggestion) },
                            onLongClick = onSuggestionLongClick?.let { handler ->
                                {
                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    handler(suggestion)
                                }
                            },
                        )
                        .padding(horizontal = 14.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = suggestion,
                        color = colors.inputPrimary,
                        fontSize = 13.sp,
                        lineHeight = 18.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}
