package io.gatta.core.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.delay
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.gatta.core.R
import java.util.Calendar
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.Text

/**
 * 极简留白新开对话主视觉：
 * - 零多余卡片与快捷提示，保留纯粹的呼吸感留白；
 * - 居中呈现原创「折纸猫耳」白猫徽章 + 清冷月光呼吸光晕，轻点可触发灵动晃耳；
 * - 角色扮演对话仍自动回退展示角色头像与开场引导。
 */
@Composable
internal fun InstrumentMinimalEmptyStage(
    conversationId: String?,
    isKeyboardOpen: Boolean,
    modifier: Modifier = Modifier,
) {
    val palette = LocalInstrumentPalette.current
    val character = LocalRoleplayChat.current
    val isGroupChat = remember(conversationId, io.gatta.core.agent.subagent.AgentCollabStore.pendingNextGroupChatState) {
        io.gatta.core.agent.subagent.AgentCollabStore.isGroupOrPending(conversationId)
    }

    val groupReadyText = stringResource(R.string.chat_empty_group_ready)
    val morningText = stringResource(R.string.chat_empty_greeting_morning)
    val afternoonText = stringResource(R.string.chat_empty_greeting_afternoon)
    val eveningText = stringResource(R.string.chat_empty_greeting_evening)
    val greeting = remember(isGroupChat, groupReadyText, morningText, afternoonText, eveningText) {
        if (isGroupChat) {
            groupReadyText
        } else {
            val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
            when (hour) {
                in 5..11 -> morningText
                in 12..17 -> afternoonText
                else -> eveningText
            }
        }
    }

    val caption = if (isGroupChat) {
        "ROOM · MULTI-AGENT READY"
    } else {
        "GATTA CORE · READY"
    }

    val emblemEnter = remember(conversationId) { Animatable(0f) }
    val greetingEnter = remember(conversationId) { Animatable(0f) }
    val captionEnter = remember(conversationId) { Animatable(0f) }
    LaunchedEffect(conversationId) {
        launch {
            emblemEnter.animateTo(1f, tween(420, easing = InstrumentMotion.Emphasized))
        }
        launch {
            delay(80)
            greetingEnter.animateTo(1f, tween(420, easing = InstrumentMotion.Emphasized))
        }
        launch {
            delay(160)
            captionEnter.animateTo(1f, tween(420, easing = InstrumentMotion.Emphasized))
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 28.dp),
        contentAlignment = Alignment.BottomCenter,
    ) {
        Column(
            modifier = Modifier.padding(bottom = if (isKeyboardOpen) 20.dp else 28.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            if (character != null) {
                CharacterAvatar(
                    name = character.characterName,
                    avatarPath = character.avatarPath,
                    size = 76.dp,
                    shape = CircleShape,
                    modifier = Modifier.graphicsLayer {
                        val v = emblemEnter.value
                        alpha = v
                        val s = 0.92f + 0.08f * v
                        scaleX = s
                        scaleY = s
                        translationY = (1f - v) * 6.dp.toPx()
                    },
                )
                Spacer(Modifier.height(14.dp))
                Text(
                    text = character.characterName,
                    fontSize = 21.sp,
                    fontWeight = FontWeight.Medium,
                    color = palette.textPrimary,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.graphicsLayer {
                        val v = greetingEnter.value
                        alpha = v
                        translationY = (1f - v) * 6.dp.toPx()
                    },
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    text = stringResource(R.string.chat_character_story_start),
                    fontSize = 13.sp,
                    color = palette.textSecondary,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.graphicsLayer {
                        val v = captionEnter.value
                        alpha = v
                        translationY = (1f - v) * 6.dp.toPx()
                    },
                )
            } else {
                OrigamiCatEarsEmblem(
                    primaryColor = palette.textPrimary,
                    secondaryColor = palette.textSecondary.copy(alpha = 0.55f),
                    haloColor = if (palette.mode == InstrumentSurfaceMode.PAPER) {
                        Color(0xFFB6A27E).copy(alpha = 0.22f)
                    } else {
                        Color(0xFF91AFFF).copy(alpha = 0.22f)
                    },
                    modifier = Modifier.graphicsLayer {
                        val v = emblemEnter.value
                        alpha = v
                        val s = 0.92f + 0.08f * v
                        scaleX = s
                        scaleY = s
                        translationY = (1f - v) * 6.dp.toPx()
                    },
                )
                Spacer(Modifier.height(14.dp))
                Text(
                    text = greeting,
                    fontSize = 22.sp,
                    fontWeight = FontWeight.Medium,
                    letterSpacing = 0.3.sp,
                    color = palette.textPrimary,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.graphicsLayer {
                        val v = greetingEnter.value
                        alpha = v
                        translationY = (1f - v) * 6.dp.toPx()
                    },
                )
                Spacer(Modifier.height(7.dp))
                Text(
                    text = caption,
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.Medium,
                    fontFamily = FontFamily.Monospace,
                    letterSpacing = 1.2.sp,
                    color = palette.textMuted,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.graphicsLayer {
                        val v = captionEnter.value
                        alpha = v
                        translationY = (1f - v) * 6.dp.toPx()
                    },
                )
            }
        }
    }
}

/**
 * 原创「折纸猫耳」白猫徽章：
 * 柔和月光呼吸底晕 + 珍珠白渐变折纸双耳轮廓，轻点触发弹性抖耳与触觉反馈。
 */
@Composable
private fun OrigamiCatEarsEmblem(
    primaryColor: Color,
    secondaryColor: Color,
    haloColor: Color,
    modifier: Modifier = Modifier,
) {
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val perkRotation = remember { Animatable(0f) }

    val transition = rememberInfiniteTransition(label = "origami_cat_halo")
    val haloScale by transition.animateFloat(
        initialValue = 0.90f,
        targetValue = 1.14f,
        animationSpec = infiniteRepeatable(
            animation = tween(4_600, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "halo_scale",
    )

    Box(
        modifier = modifier
            .size(64.dp)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
            ) {
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                scope.launch {
                    perkRotation.snapTo(0f)
                    perkRotation.animateTo(-7f, tween(110, easing = FastOutSlowInEasing))
                    perkRotation.animateTo(5f, tween(130, easing = FastOutSlowInEasing))
                    perkRotation.animateTo(-2f, tween(100, easing = FastOutSlowInEasing))
                    perkRotation.animateTo(0f, tween(100, easing = FastOutSlowInEasing))
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val radius = (size.minDimension / 2f) * haloScale
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(haloColor, Color.Transparent),
                    center = center,
                    radius = radius,
                ),
                radius = radius,
                center = center,
            )
        }

        Canvas(
            modifier = Modifier
                .size(54.dp)
                .graphicsLayer { rotationZ = perkRotation.value },
        ) {
            val sx = size.width / 56f
            val sy = size.height / 56f
            fun pt(x: Float, y: Float) = Offset(x * sx, y * sy)

            val fillPath = Path().apply {
                moveTo(11.5f * sx, 39f * sy)
                lineTo(16f * sx, 13.5f * sy)
                lineTo(25.2f * sx, 24f * sy)
                cubicTo(27f * sx, 23.3f * sy, 29f * sx, 23.3f * sy, 30.8f * sx, 24f * sy)
                lineTo(40f * sx, 13.5f * sy)
                lineTo(44.5f * sx, 39f * sy)
                cubicTo(40f * sx, 43.4f * sy, 34.4f * sx, 45.2f * sy, 28f * sx, 45.2f * sy)
                cubicTo(21.6f * sx, 45.2f * sy, 16f * sx, 43.4f * sy, 11.5f * sx, 39f * sy)
                close()
            }
            drawPath(
                path = fillPath,
                brush = Brush.linearGradient(
                    colors = listOf(primaryColor.copy(alpha = 0.14f), haloColor.copy(alpha = 0.08f)),
                    start = pt(12f, 10f),
                    end = pt(44f, 46f),
                ),
            )

            val outlinePath = Path().apply {
                moveTo(11.5f * sx, 39f * sy)
                lineTo(16f * sx, 13.5f * sy)
                lineTo(25.2f * sx, 24f * sy)
                cubicTo(27f * sx, 23.3f * sy, 29f * sx, 23.3f * sy, 30.8f * sx, 24f * sy)
                lineTo(40f * sx, 13.5f * sy)
                lineTo(44.5f * sx, 39f * sy)
            }
            drawPath(
                path = outlinePath,
                color = primaryColor,
                style = Stroke(
                    width = 2.dp.toPx(),
                    cap = StrokeCap.Round,
                    join = StrokeJoin.Round,
                ),
            )

            // 内耳极简折痕
            drawLine(
                color = secondaryColor,
                start = pt(17.6f, 22.5f),
                end = pt(21f, 26.2f),
                strokeWidth = 1.4.dp.toPx(),
                cap = StrokeCap.Round,
            )
            drawLine(
                color = secondaryColor,
                start = pt(38.4f, 22.5f),
                end = pt(35f, 26.2f),
                strokeWidth = 1.4.dp.toPx(),
                cap = StrokeCap.Round,
            )

            // 底部柔和弧线
            val chinPath = Path().apply {
                moveTo(18f * sx, 42.6f * sy)
                cubicTo(21.2f * sx, 44.5f * sy, 24.5f * sx, 45.4f * sy, 28f * sx, 45.4f * sy)
                cubicTo(31.5f * sx, 45.4f * sy, 34.8f * sx, 44.5f * sy, 38f * sx, 42.6f * sy)
            }
            drawPath(
                path = chinPath,
                color = secondaryColor,
                style = Stroke(width = 1.6.dp.toPx(), cap = StrokeCap.Round),
            )
        }
    }
}
