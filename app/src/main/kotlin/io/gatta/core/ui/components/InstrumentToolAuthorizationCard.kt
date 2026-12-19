package io.gatta.core.ui.components

import io.gatta.core.R
import androidx.compose.ui.res.stringResource
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.gatta.core.agent.tool.PendingToolAuthorization
import io.gatta.core.agent.tool.ToolRiskSeverity
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text

/**
 * 对话模式专属 · 高危系统命令 0.6s 物理蓄力放行门控卡：
 * - 位于输入坞正上方，采用精密仪器红框 + 2dp 顶部扫描发丝线；
 * - 清晰呈现风险标题、原因、目标路径与原始命令；
 * - 左侧一键「驳回」，右侧需物理按住 0.6s 环形蓄力满格方才放行，防误触毁机。
 */
@Composable
internal fun InstrumentToolAuthorizationCard(
    pending: PendingToolAuthorization?,
    onAuthorize: (String) -> Unit,
    onReject: (String) -> Unit,
    modifier: Modifier = Modifier,
    holdDurationMs: Long = 600L,
) {
    AnimatedVisibility(
        visible = pending != null,
        enter = slideInVertically(InstrumentMotion.soft()) { it / 3 } + fadeIn(tween(220, easing = InstrumentMotion.Emphasized)),
        exit = slideOutVertically(tween(200, easing = InstrumentMotion.EmphasizedAccelerate)) { it / 3 } + fadeOut(tween(150)),
        modifier = modifier.fillMaxWidth(),
    ) {
        val current = pending ?: return@AnimatedVisibility
        val palette = LocalInstrumentPalette.current
        val haptic = LocalHapticFeedback.current
        var progress by remember(current.requestId) { mutableFloatStateOf(0f) }
        var holding by remember(current.requestId) { mutableStateOf(false) }
        var dispatched by remember(current.requestId) { mutableStateOf(false) }
        var rejectArmed by remember(current.requestId) { mutableStateOf(false) }
        LaunchedEffect(current.requestId, rejectArmed) {
            if (rejectArmed) {
                kotlinx.coroutines.delay(3_000L)
                rejectArmed = false
            }
        }
        var commandExpanded by remember(current.requestId) { mutableStateOf(false) }

        val shape = RoundedCornerShape(22.dp)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 6.dp)
                .instrumentSurface(
                    shape = shape,
                    elevation = InstrumentElevation.Overlay,
                    borderColor = palette.accent.copy(alpha = 0.65f),
                ),
        ) {
            // 顶部 2dp 朱红警戒扫描发丝线
            InstrumentHairlineSweep(active = true)

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(9.dp),
            ) {
                // 标头：安全盾牌 + 风险等级 + 工具名
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Shield,
                            contentDescription = null,
                            modifier = Modifier.size(15.dp),
                            tint = palette.accent,
                        )
                        Text(
                            text = "SYSTEM SAFETY GATE · ${current.assessment.severity.badge}",
                            style = InstrumentType.monoBadge.copy(fontSize = 9.5.sp),
                            color = palette.accent,
                        )
                    }
                    InstrumentStatusBadge(
                        text = current.toolName.uppercase().take(12),
                        accent = current.assessment.severity == ToolRiskSeverity.CRITICAL,
                    )
                }

                // 风险主标题与原因
                Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(
                        text = current.assessment.riskTitle,
                        style = InstrumentType.cardTitle.copy(fontSize = 14.5.sp),
                        color = palette.textPrimary,
                    )
                    Text(
                        text = current.assessment.reason,
                        style = InstrumentType.monoCaption.copy(
                            fontSize = 11.sp,
                            lineHeight = 16.sp,
                        ),
                        color = palette.textSecondary,
                    )
                }

                // 拦截命令原文预览块（点击可展开完整多行命令）
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(palette.code)
                        .border(0.75.dp, palette.lineStrong, RoundedCornerShape(12.dp))
                        .clickable { commandExpanded = !commandExpanded }
                        .padding(horizontal = 11.dp, vertical = 9.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "TARGET · ${current.assessment.targetSummary}",
                            style = InstrumentType.monoBadge.copy(fontSize = 9.sp),
                            color = palette.accent,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            text = if (commandExpanded) {
                                stringResource(R.string.instrument_action_collapse)
                            } else {
                                stringResource(R.string.instrument_action_expand)
                            },
                            style = InstrumentType.monoCaption.copy(fontSize = 9.5.sp),
                            color = palette.textMuted,
                        )
                    }
                    SelectionContainer {
                        Text(
                            text = "$ ${current.assessment.commandPreview}",
                            style = InstrumentType.monoBody.copy(
                                fontSize = 11.sp,
                                lineHeight = 16.sp,
                            ),
                            color = palette.textPrimary,
                            maxLines = if (commandExpanded) 12 else 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }

                // 底部物理决策行：驳回 vs 按住 0.6s 蓄力放行
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    // 一键驳回
                    Box(
                        modifier = Modifier
                            .weight(0.65f)
                            .clip(RoundedCornerShape(12.dp))
                            .background(palette.surface)
                            .border(0.75.dp, palette.lineStrong, RoundedCornerShape(12.dp))
                            .clickable(enabled = !dispatched) {
                                if (!rejectArmed) {
                                    rejectArmed = true
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                } else {
                                    dispatched = true
                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    onReject(current.requestId)
                                }
                            }
                            .padding(vertical = 10.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = if (rejectArmed) {
                                stringResource(R.string.chat_auth_gate_reject_confirm)
                            } else {
                                stringResource(R.string.chat_auth_gate_reject_block)
                            },
                            style = InstrumentType.monoBody.copy(fontWeight = FontWeight.SemiBold),
                            color = if (rejectArmed) palette.accent else palette.textSecondary,
                        )
                    }

                    // 长按 0.6s 环形蓄力放行按钮
                    Row(
                        modifier = Modifier
                            .weight(1.75f)
                            .clip(RoundedCornerShape(12.dp))
                            .background(
                                if (holding) palette.accent.copy(alpha = 0.28f) else palette.accentSoft,
                            )
                            .border(1.dp, palette.accent, RoundedCornerShape(12.dp))
                            .pointerInput(current.requestId, holdDurationMs) {
                                coroutineScope {
                                    while (true) {
                                        awaitPointerEventScope {
                                            awaitFirstDown(requireUnconsumed = false)
                                        }
                                        if (dispatched) continue
                                        holding = true
                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        val holdJob = launch {
                                            val start = System.nanoTime()
                                            var tickedMid = false
                                            while (progress < 1f && !dispatched) {
                                                val elapsedMs = (System.nanoTime() - start) / 1_000_000f
                                                progress = (elapsedMs / holdDurationMs).coerceIn(0f, 1f)
                                                if (!tickedMid && progress >= 0.5f) {
                                                    tickedMid = true
                                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                }
                                                if (progress >= 1f && !dispatched) {
                                                    dispatched = true
                                                    haptic.performHapticFeedback(HapticFeedbackType.Confirm)
                                                    onAuthorize(current.requestId)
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
                                        if (!dispatched) progress = 0f
                                    }
                                }
                            }
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center,
                    ) {
                        Canvas(modifier = Modifier.size(17.dp)) {
                            val stroke = Stroke(width = 2.4.dp.toPx(), cap = StrokeCap.Round)
                            drawCircle(color = palette.textPrimary.copy(alpha = 0.22f), style = stroke)
                            drawArc(
                                color = palette.accent,
                                startAngle = -90f,
                                sweepAngle = 360f * progress,
                                useCenter = false,
                                style = stroke,
                            )
                        }
                        Spacer(Modifier.size(8.dp))
                        Text(
                            text = when {
                                dispatched -> stringResource(R.string.chat_auth_gate_authorized)
                                holding -> stringResource(
                                    R.string.chat_auth_gate_holding_pct,
                                    (progress * 100).toInt(),
                                )
                                else -> stringResource(R.string.chat_auth_gate_hold_06s)
                            },
                            style = InstrumentType.monoBody.copy(fontWeight = FontWeight.Bold),
                            color = if (holding) Color.White else palette.textPrimary,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}
