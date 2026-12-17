package io.gatta.core.ui.components

import io.gatta.core.AppStrings
import io.gatta.core.R
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.gatta.core.ui.model.PrivilegeCardUiState
import io.gatta.core.ui.model.PrivilegeTierRowUi
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 权限档位卡片：一眼看到AppStrings.get(R.string.pcard_000)。
 *
 * 设计取舍：
 * 1. 四档纵向排列而不是横向进度条 —— 每档要挂一句AppStrings.get(R.string.pcard_001)，横向放不下。
 * 2. 已越过的档位画实心圆点，当前档位加粗，未达到的用描边 —— 三种视觉状态，
 *    比AppStrings.get(R.string.pcard_002)更能表达AppStrings.get(R.string.pcard_003)。
 * 3. 刷新按钮放卡片右上角，因为它是最常点的操作，不该埋在下面。
 */
@Composable
internal fun PrivilegeTierCard(
    state: PrivilegeCardUiState,
    onRefresh: () -> Unit,
    modifier: Modifier = Modifier,
) {
    GattaCard(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp),
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Header(state = state, onRefresh = onRefresh)
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = state.summary,
                style = MiuixTheme.textStyles.body2,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
            Spacer(modifier = Modifier.height(14.dp))
            state.tiers.forEach { tier ->
                TierRow(tier = tier)
            }
        }
    }
}

@Composable
private fun Header(state: PrivilegeCardUiState, onRefresh: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = state.tierLabel,
            modifier = Modifier.weight(1f),
            style = MiuixTheme.textStyles.headline1,
            fontWeight = FontWeight.SemiBold,
            color = MiuixTheme.colorScheme.onSurfaceContainer,
        )
        if (state.stale && !state.checking) {
            Text(
                text = AppStrings.get(R.string.pcard_004),
                style = MiuixTheme.textStyles.footnote1,
                color = MiuixTheme.colorScheme.error,
                modifier = Modifier.padding(end = 8.dp),
            )
        }
        GattaTextButton(
            text = if (state.checking) AppStrings.get(R.string.pcard_005) else AppStrings.get(R.string.pcard_006),
            enabled = !state.checking,
            onClick = onRefresh,
        )
    }
    Text(
        text = AppStrings.get(R.string.pcard_007, state.probedAt),
        style = MiuixTheme.textStyles.footnote1,
        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
    )
}

@Composable
private fun TierRow(tier: PrivilegeTierRowUi) {
    val colors = MiuixTheme.colorScheme
    val activeColor = if (tier.current) colors.primary else colors.onSurfaceVariantSummary
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // 三种状态：已越过=实心、当前=实心加大、未到=描边空心。
        Box(
            modifier = Modifier
                .size(if (tier.current) 12.dp else 9.dp)
                .clip(CircleShape)
                .background(
                    when {
                        tier.current -> colors.primary
                        tier.reached -> colors.primary.copy(alpha = 0.45f)
                        else -> colors.onSurfaceVariantSummary.copy(alpha = 0.18f)
                    },
                ),
            contentAlignment = Alignment.Center,
        ) {
            if (tier.current) {
                Icon(
                    imageVector = Icons.Rounded.Check,
                    contentDescription = null,
                    modifier = Modifier.size(8.dp),
                    tint = colors.onPrimary,
                )
            }
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = tier.label,
                style = MiuixTheme.textStyles.body1,
                fontWeight = if (tier.current) FontWeight.SemiBold else FontWeight.Normal,
                color = if (tier.reached) colors.onSurface else colors.onSurfaceVariantSummary,
            )
            Text(
                text = tier.detail,
                style = MiuixTheme.textStyles.footnote1,
                color = activeColor.copy(alpha = if (tier.reached) 0.9f else 0.55f),
            )
        }
    }
}

/**
 * 通道明细卡片：su / Shizuku / 启动链 / 内核 / 槽位。
 *
 * 和档位卡分开，是因为它们回答的是不同问题：
 * 档位卡答AppStrings.get(R.string.pcard_008)，这张答AppStrings.get(R.string.pcard_009)。
 */
@Composable
internal fun PrivilegeChannelCard(
    state: PrivilegeCardUiState,
    modifier: Modifier = Modifier,
) {
    GattaPreferenceGroup(modifier = modifier.fillMaxWidth()) {
        DetailRow(
            title = "su",
            summary = state.suDetail,
            ok = state.suGranted,
        )
        GattaPreferenceDivider(hasLeading = true)
        DetailRow(
            title = "Shizuku",
            summary = buildString {
                append(state.shizuku.stateLabel)
                if (state.shizuku.version > 0) append(" · v${state.shizuku.version}")
                if (state.shellSource != "none" && !state.shellSource.startsWith("shizuku")) {
                    append(AppStrings.get(R.string.pcard_010, state.shellSource))
                }
            },
            ok = state.shizuku.usable,
        )
        GattaPreferenceDivider(hasLeading = true)
        DetailRow(title = AppStrings.get(R.string.pcard_011), summary = state.bootDetail, ok = null)
        GattaPreferenceDivider(hasLeading = true)
        DetailRow(title = AppStrings.get(R.string.pcard_012), summary = state.kernelDetail, ok = null)
        GattaPreferenceDivider(hasLeading = true)
        DetailRow(title = AppStrings.get(R.string.pcard_013), summary = state.slotDetail, ok = null)
    }
}

/**
 * [ok] 为 null 表示这不是AppStrings.get(R.string.pcard_014)的项，是纯信息项，不画状态点。
 * 这样避免把AppStrings.get(R.string.pcard_015)也画成绿色对勾——那会让人误以为它是权限。
 */
@Composable
private fun DetailRow(
    title: String,
    summary: String,
    ok: Boolean?,
) {
    val colors = MiuixTheme.colorScheme
    GattaPreference(
        title = title,
        summary = summary,
        startAction = {
            Box(
                modifier = Modifier
                    .size(9.dp)
                    .clip(CircleShape)
                    .background(
                        when (ok) {
                            true -> colors.primary
                            false -> colors.onSurfaceVariantSummary.copy(alpha = 0.25f)
                            null -> colors.onSurfaceVariantSummary.copy(alpha = 0.12f)
                        },
                    ),
            )
        },
    )
}

/** 缺口提示：区分AppStrings.get(R.string.pcard_016)与AppStrings.get(R.string.pcard_017)，两者处理方式完全不同。 */
@Composable
internal fun PrivilegeGapsCard(
    gaps: List<String>,
    modifier: Modifier = Modifier,
) {
    if (gaps.isEmpty()) return
    GattaPreferenceGroup(modifier = modifier.fillMaxWidth()) {
        gaps.forEachIndexed { index, gap ->
            if (index > 0) GattaPreferenceDivider(hasLeading = false)
            GattaPreference(title = gap)
        }
    }
}
