package io.gatta.core.ui.components

import io.gatta.core.AppStrings
import io.gatta.core.R
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Flag
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.squircle.squircleBorder
import top.yukonga.miuix.kmp.squircle.squircleSurface
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 目标状态：挂在 agent 身上，按会话隔离。
 *
 * 界面只负责显示「设了什么目标、推到第几步」，推进本身由 agent 自己驱动。
 * 切换对话不会串，因为 key 是会话 id。
 */
internal object AgentGoalStore {

    @Immutable
    data class Goal(
        val text: String = "",
        val active: Boolean = false,
        val rounds: Int = 0,
        val editing: Boolean = false,
    ) {
        fun start(): Goal = copy(active = true, rounds = 1, editing = false)
        fun stop(): Goal = copy(active = false)
        fun nextRound(): Goal = copy(rounds = rounds + 1)

        companion object {
            // 只做失控兜底：正常由模型自己判断要不要继续，平时够不到这个数。
            const val MAX_ROUNDS = 30
        }
    }

    private val store = mutableStateMapOf<String, Goal>()

    fun get(conversationId: String?): Goal =
        conversationId?.let { store[it] } ?: Goal()

    fun update(conversationId: String?, transform: (Goal) -> Goal) {
        val id = conversationId ?: return
        store[id] = transform(store[id] ?: Goal())
    }

    fun clear(conversationId: String?) {
        val id = conversationId ?: return
        store.remove(id)
    }
}

/**
 * 目标条：坐在输入框上方，只是一个观察窗口。
 *
 * 三种形态：
 * - 未设置：一行提示，点开变成输入框
 * - 推进中：目标 + 第 n 轮 + 暂停
 * - 暂停后：继续按钮
 */
@Composable
internal fun AgentGoalBar(
    conversationId: String?,
    isStreaming: Boolean,
    onAdvance: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MiuixTheme.colorScheme
    val frost = rememberFrostPalette()
    val goal = AgentGoalStore.get(conversationId)

    // 一轮结束后自动续推：只在当前会话、目标激活、未在生成时触发。
    LaunchedEffect(conversationId, isStreaming, goal.active) {
        if (conversationId == null) return@LaunchedEffect
        if (!goal.active || isStreaming) return@LaunchedEffect
        if (goal.rounds >= AgentGoalStore.Goal.MAX_ROUNDS) {
            AgentGoalStore.update(conversationId) { it.stop() }
            return@LaunchedEffect
        }
        kotlinx.coroutines.delay(1500L)
        val latest = AgentGoalStore.get(conversationId)
        if (!latest.active || isStreaming) return@LaunchedEffect
        if (latest.rounds >= AgentGoalStore.Goal.MAX_ROUNDS) return@LaunchedEffect
        AgentGoalStore.update(conversationId) { it.nextRound() }
        onAdvance(goalPrompt(latest.text, latest.rounds + 1))
    }

    if (goal.editing) {
        Column(
            modifier = modifier
                .fillMaxWidth()
                .squircleSurface(color = frost.pillFill, cornerRadius = 12.dp)
                .squircleBorder(width = 0.5.dp, color = frost.hairline, cornerRadius = 12.dp)
                .padding(horizontal = 12.dp, vertical = 10.dp),
        ) {
            Text(
                text = AppStrings.get(R.string.agb_000),
                style = MiuixTheme.textStyles.footnote1,
                color = colors.onSurfaceVariantSummary,
            )
            Spacer(Modifier.height(6.dp))
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(9.dp))
                    .background(colors.background)
                    .padding(horizontal = 10.dp, vertical = 9.dp),
            ) {
                if (goal.text.isEmpty()) {
                    Text(
                        text = AppStrings.get(R.string.agb_001),
                        style = MiuixTheme.textStyles.footnote1,
                        color = colors.onSurfaceVariantSummary,
                    )
                }
                BasicTextField(
                    value = goal.text,
                    onValueChange = { v -> AgentGoalStore.update(conversationId) { it.copy(text = v) } },
                    textStyle = TextStyle(fontSize = 14.sp, color = colors.onBackground),
                    cursorBrush = SolidColor(colors.primary),
                    maxLines = 3,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = AppStrings.get(R.string.agb_002),
                    style = MiuixTheme.textStyles.footnote1,
                    color = colors.onPrimary,
                    modifier = Modifier
                        .clip(RoundedCornerShape(9.dp))
                        .background(colors.primary)
                        .clickable {
                            val text = AgentGoalStore.get(conversationId).text
                            if (text.isNotBlank()) {
                                AgentGoalStore.update(conversationId) { it.start() }
                                onAdvance(goalPrompt(text, 1))
                            }
                        }
                        .padding(horizontal = 14.dp, vertical = 7.dp),
                )
                Text(
                    text = AppStrings.get(R.string.agb_003),
                    style = MiuixTheme.textStyles.footnote1,
                    color = colors.onSurfaceVariantSummary,
                    modifier = Modifier
                        .clip(RoundedCornerShape(9.dp))
                        .background(colors.background)
                        .clickable { AgentGoalStore.update(conversationId) { it.copy(editing = false) } }
                        .padding(horizontal = 14.dp, vertical = 7.dp),
                )
            }
        }
        return
    }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .squircleSurface(color = frost.pillFill, cornerRadius = 12.dp)
            .squircleBorder(width = 0.5.dp, color = frost.hairline, cornerRadius = 12.dp)
            .clickable { if (!goal.active) AgentGoalStore.update(conversationId) { it.copy(editing = true) } }
            .padding(horizontal = 12.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(28.dp)
                .clip(CircleShape)
                .background(colors.primary.copy(alpha = if (goal.active) 0.18f else 0.10f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Rounded.Flag,
                contentDescription = null,
                modifier = Modifier.size(15.dp),
                tint = colors.primary,
            )
        }
        Spacer(Modifier.width(9.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = if (goal.text.isBlank()) {
                    AppStrings.get(R.string.agb_004)
                } else {
                    goal.text
                },
                style = MiuixTheme.textStyles.footnote1,
                color = if (goal.text.isBlank()) {
                    colors.onSurfaceVariantSummary
                } else {
                    colors.onBackground
                },
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (goal.active) {
                Text(
                    text = if (goal.rounds <= 1) {
                        AppStrings.get(R.string.agb_005)
                    } else {
                        AppStrings.get(R.string.agb_006, goal.rounds)
                    },
                    style = MiuixTheme.textStyles.footnote2,
                    color = colors.onSurfaceVariantSummary,
                )
            }
        }
        if (goal.text.isNotBlank()) {
            Text(
                text = if (goal.active) AppStrings.get(R.string.agb_007) else AppStrings.get(R.string.agb_008),
                style = MiuixTheme.textStyles.footnote1,
                color = colors.primary,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .clickable {
                        if (goal.active) {
                            AgentGoalStore.update(conversationId) { it.stop() }
                        } else {
                            val text = AgentGoalStore.get(conversationId).text
                            AgentGoalStore.update(conversationId) { it.start() }
                            onAdvance(goalPrompt(text, 1))
                        }
                    }
                    .padding(horizontal = 8.dp, vertical = 4.dp),
            )
            Text(
                text = "✕",
                style = MiuixTheme.textStyles.footnote1,
                color = colors.onSurfaceVariantSummary,
                modifier = Modifier
                    .clip(CircleShape)
                    .clickable { AgentGoalStore.clear(conversationId) }
                    .padding(horizontal = 6.dp, vertical = 4.dp),
            )
        }
    }
}

/** 每轮发给模型的目标说明。 */
private fun goalPrompt(goal: String, round: Int): String = buildString {
    append(AppStrings.get(R.string.agb_009)).append(goal).append("\n\n")
    append(AppStrings.get(R.string.agb_010)).append(round).append(AppStrings.get(R.string.agb_011))
    append(AppStrings.get(R.string.agb_012))
    append(AppStrings.get(R.string.agb_013))
    append(AppStrings.get(R.string.agb_014))
    append(AppStrings.get(R.string.agb_015))
    append(AppStrings.get(R.string.agb_016))
    append(AppStrings.get(R.string.agb_017))
    append(AppStrings.get(R.string.agb_018))
    append(AppStrings.get(R.string.agb_019))
    append(AppStrings.get(R.string.agb_020))
}
