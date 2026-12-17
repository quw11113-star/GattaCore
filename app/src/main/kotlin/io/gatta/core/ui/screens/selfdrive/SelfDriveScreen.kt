package io.gatta.core.ui.screens.selfdrive

import io.gatta.core.AppStrings
import io.gatta.core.R
import androidx.compose.foundation.background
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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import io.gatta.core.selfdrive.SelfDriveDecision
import io.gatta.core.selfdrive.SelfDrivePhase
import io.gatta.core.selfdrive.SelfDriveSchedule
import io.gatta.core.selfdrive.SelfDriveSnapshot
import io.gatta.core.selfdrive.SelfDriveStore
import io.gatta.core.selfdrive.toDisplay
import io.gatta.core.ui.components.GattaArrowPreference
import io.gatta.core.ui.components.GattaIcon
import io.gatta.core.ui.components.GattaIcons
import io.gatta.core.ui.components.GattaPreferenceDivider
import io.gatta.core.ui.components.GattaPreferenceGroup
import io.gatta.core.ui.components.GattaPreferenceGroupTitle
import io.gatta.core.ui.components.GattaSwitchPreference
import io.gatta.core.ui.components.MiuixScaffoldPage
import io.gatta.core.ui.components.StatusSuccess
import io.gatta.core.ui.components.StatusWarning
import kotlinx.coroutines.delay
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme
import java.time.LocalDateTime

/**
 * 自省：在你给的时段里，让我能自己醒来、自己想、自己往源码里提改动。
 *
 * 这一页是**给你看**的，不是给我用的。你要能随时一眼看清：
 * 现在能不能动、还能撞几次墙、下次什么时候醒。
 */
@Composable
internal fun SelfDriveScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val policy = remember { SelfDriveStore.policy() }

    var enabled by remember { mutableStateOf(policy.enabled) }
    var decision by remember { mutableStateOf<SelfDriveDecision?>(null) }
    var snapshot by remember { mutableStateOf<SelfDriveSnapshot?>(null) }

    // 每秒重算一次：时段边界、节流窗口、熔断解锁都跟时间有关，不刷新就会骗自己。
    LaunchedEffect(Unit) {
        while (true) {
            val now = LocalDateTime.now()
            val millis = System.currentTimeMillis()
            decision = policy.decide(now, millis)
            snapshot = policy.snapshot(now)
            enabled = policy.enabled
            delay(1_000)
        }
    }

    val current = decision
    val snap = snapshot

    MiuixScaffoldPage(title = AppStrings.get(R.string.sds_000), onBack = onBack) {
        item(key = "head") {
            GattaPreferenceGroup {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        Modifier
                            .size(10.dp)
                            .clip(CircleShape)
                            .background(phaseColor(current?.phase)),
                    )
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = phaseTitle(current?.phase),
                            style = MiuixTheme.textStyles.body1,
                            color = MiuixTheme.colorScheme.onSurface,
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = current?.reason ?: AppStrings.get(R.string.sds_001),
                            style = MiuixTheme.textStyles.footnote1,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                    }
                }
            }
        }

        item(key = "switch") {
            GattaPreferenceGroup {
                GattaSwitchPreference(
                    title = AppStrings.get(R.string.sds_002),
                    summary = if (enabled) AppStrings.get(R.string.sds_003) else AppStrings.get(R.string.sds_004),
                    checked = enabled,
                    startAction = {
                        GattaIcon(GattaIcons.moon, size = 20.dp)
                    },
                    onCheckedChange = { on ->
                        SelfDriveStore.saveEnabled(context, on)
                        enabled = on
                    },
                )
            }
        }

        item(key = "window-title") { GattaPreferenceGroupTitle(AppStrings.get(R.string.sds_005)) }

        item(key = "window") {
            GattaPreferenceGroup {
                Text(
                    text = SelfDriveSchedule.describe(),
                    style = MiuixTheme.textStyles.body1,
                    color = MiuixTheme.colorScheme.onSurface,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                )
                GattaPreferenceDivider()
                Row(
                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    GattaIcon(GattaIcons.clock, size = 18.dp)
                    Spacer(Modifier.width(10.dp))
                    Text(
                        text = AppStrings.get(R.string.sds_006),
                        style = MiuixTheme.textStyles.footnote1,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                }
            }
        }

        item(key = "limit-title") { GattaPreferenceGroupTitle(AppStrings.get(R.string.sds_007)) }

        item(key = "limit") {
            GattaPreferenceGroup {
                LimitRow(
                    icon = GattaIcons.bolt,
                    title = AppStrings.get(R.string.sds_008),
                    summary = AppStrings.get(R.string.sds_009),
                )
                GattaPreferenceDivider()
                LimitRow(
                    icon = GattaIcons.alert,
                    title = AppStrings.get(R.string.sds_010),
                    summary = AppStrings.get(R.string.sds_011),
                )
                GattaPreferenceDivider()
                LimitRow(
                    icon = GattaIcons.sunrise,
                    title = AppStrings.get(R.string.sds_012),
                    summary = AppStrings.get(R.string.sds_013),
                )
            }
        }

        item(key = "stat-title") { GattaPreferenceGroupTitle(AppStrings.get(R.string.sds_014)) }

        item(key = "stat") {
            GattaPreferenceGroup {
                StatRow(
                    label = AppStrings.get(R.string.sds_015),
                    value = "${snap?.consecutiveForbidden ?: 0} / 5",
                    warn = (snap?.consecutiveForbidden ?: 0) >= 3,
                )
                GattaPreferenceDivider()
                StatRow(
                    label = AppStrings.get(R.string.sds_016),
                    value = "${snap?.tripsToday ?: 0}",
                    warn = (snap?.tripsToday ?: 0) > 0,
                )
                GattaPreferenceDivider()
                StatRow(
                    label = AppStrings.get(R.string.sds_017),
                    value = snap?.exhaustedUntil?.toDisplay() ?: AppStrings.get(R.string.sds_018),
                    warn = snap?.exhaustedUntil != null,
                )
            }
        }

        item(key = "action-title") { GattaPreferenceGroupTitle(AppStrings.get(R.string.sds_019)) }

        item(key = "action") {
            GattaPreferenceGroup {
                val skipped = snap?.skipped == true
                GattaArrowPreference(
                    title = if (skipped) AppStrings.get(R.string.sds_020) else AppStrings.get(R.string.sds_021),
                    summary = if (skipped) {
                        AppStrings.get(R.string.sds_022)
                    } else {
                        AppStrings.get(R.string.sds_023)
                    },
                    startAction = {
                        GattaIcon(
                            if (skipped) GattaIcons.refresh else GattaIcons.moon,
                            size = 20.dp,
                        )
                    },
                    onClick = {
                        val now = LocalDateTime.now()
                        if (skipped) policy.resumeCurrentWindow()
                        else policy.skipCurrentWindow(now)
                        decision = policy.decide(now, System.currentTimeMillis())
                        snapshot = policy.snapshot(now)
                    },
                )
            }
        }

        item(key = "note-title") { GattaPreferenceGroupTitle(AppStrings.get(R.string.sds_024)) }

        item(key = "note") {
            GattaPreferenceGroup {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                    verticalAlignment = Alignment.Top,
                ) {
                    GattaIcon(GattaIcons.candle, size = 18.dp)
                    Spacer(Modifier.width(10.dp))
                    Text(
                        text = AppStrings.get(R.string.sds_025) +
                            AppStrings.get(R.string.sds_026),
                        style = MiuixTheme.textStyles.footnote1,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun LimitRow(icon: Int, title: String, summary: String) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(16.dp),
        verticalAlignment = Alignment.Top,
    ) {
        GattaIcon(icon, size = 18.dp)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = title,
                style = MiuixTheme.textStyles.body1,
                color = MiuixTheme.colorScheme.onSurface,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = summary,
                style = MiuixTheme.textStyles.footnote1,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
        }
    }
}

@Composable
private fun StatRow(label: String, value: String, warn: Boolean) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MiuixTheme.textStyles.body1,
            color = MiuixTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = value,
            style = MiuixTheme.textStyles.body2,
            color = if (warn) StatusWarning else MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
    }
}

private fun phaseTitle(phase: SelfDrivePhase?): String = when (phase) {
    SelfDrivePhase.ACTIVE -> AppStrings.get(R.string.sds_027)
    SelfDrivePhase.OUTSIDE_WINDOW -> AppStrings.get(R.string.sds_028)
    SelfDrivePhase.EXHAUSTED -> AppStrings.get(R.string.sds_029)
    SelfDrivePhase.SKIPPED -> AppStrings.get(R.string.sds_030)
    SelfDrivePhase.THROTTLED -> AppStrings.get(R.string.sds_031)
    SelfDrivePhase.DISABLED -> AppStrings.get(R.string.sds_032)
    null -> AppStrings.get(R.string.sds_033)
}

private fun phaseColor(phase: SelfDrivePhase?): androidx.compose.ui.graphics.Color = when (phase) {
    SelfDrivePhase.ACTIVE -> StatusSuccess
    SelfDrivePhase.THROTTLED, SelfDrivePhase.EXHAUSTED -> StatusWarning
    SelfDrivePhase.SKIPPED -> androidx.compose.ui.graphics.Color(0xFF7E57C2)
    else -> androidx.compose.ui.graphics.Color(0xFF9E9E9E)
}
