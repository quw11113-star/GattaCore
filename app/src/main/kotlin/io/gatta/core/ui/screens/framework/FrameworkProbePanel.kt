package io.gatta.core.ui.screens.framework

import io.gatta.core.AppStrings
import io.gatta.core.R
import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.gatta.core.probe.ProbeAction
import io.gatta.core.probe.ProbeHit
import io.gatta.core.probe.ProbeRule
import io.gatta.core.probe.ProbeRuntime
import io.gatta.core.probe.ProbeStore
import io.gatta.core.probe.ProbeTarget
import io.gatta.core.probe.ProbeTargets
import io.gatta.core.ui.components.GattaArrowPreference
import io.gatta.core.ui.components.GattaChoiceChip
import io.gatta.core.ui.components.GattaPreferenceDivider
import io.gatta.core.ui.components.GattaPreferenceGroup
import io.gatta.core.ui.components.GattaPreferenceGroupTitle
import io.gatta.core.ui.components.GattaSwitch
import io.gatta.core.ui.components.StatusSuccess
import io.gatta.core.ui.components.StatusWarning
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 自检探针面板——框架管理页里的一段，不单独占一个页面。
 *
 * 它改的只是**本应用自己**的东西：框架管理、以及之后接进检查点的组件。
 * 不碰系统、不碰别的应用、不改已编译的方法，关掉开关立即恢复，也不需要重启。
 *
 * 之所以做成一段而不是一个入口，是因为它本来就是框架管理的一部分：
 * 扫描、执行 Root 命令、读 LSPosed 快照，这些动作都在这页上发生，
 * 观测它们的结果也应该在同一页上看到。
 */

/**
 * 面板状态。由宿主页面 remember 一次，避免列表项被回收后规则与计数丢失。
 *
 * 这里不用 private set：Compose 的委托属性不允许私有 setter，
 * 而它只是本文件内的内部状态，改动入口都在下面几个方法里。
 */
@Stable
internal class ProbePanelState(private val context: Context) {

    var rules by mutableStateOf<Map<String, ProbeRule>>(emptyMap())

    var hits by mutableStateOf<List<ProbeHit>>(emptyList())

    var counts by mutableStateOf<Map<String, Int>>(emptyMap())

    /** 未登记过的检查点默认关闭、只记录。 */
    fun ruleOf(target: ProbeTarget): ProbeRule =
        rules[target.id] ?: ProbeRule(target.id, ProbeAction.LOG, enabled = false)

    fun update(target: ProbeTarget, transform: (ProbeRule) -> ProbeRule) {
        val next = rules + (target.id to transform(ruleOf(target)))
        rules = next
        ProbeStore.save(context, next.values.toList())
        ProbeRuntime.setRules(next.values.toList())
    }

    fun refresh() {
        hits = ProbeRuntime.recent()
        counts = ProbeRuntime.counts()
    }

    fun adopt(loaded: List<ProbeRule>) {
        rules = loaded.associateBy { it.targetId }
        refresh()
    }

    fun clearHistory() {
        ProbeRuntime.clearHistory()
        refresh()
    }

    fun clearAll() {
        rules = emptyMap()
        ProbeStore.save(context, emptyList())
        ProbeRuntime.setRules(emptyList())
    }
}

@Composable
internal fun rememberProbePanelState(): ProbePanelState {
    val context = LocalContext.current
    val state = remember { ProbePanelState(context) }

    LaunchedEffect(Unit) {
        // 规则文件很小，但仍放到 IO 线程读，免得进入页面时卡一下。
        val loaded = withContext(Dispatchers.IO) { ProbeStore.load(context) }
        state.adopt(loaded)
    }

    // 命中记录只能轮询：探针可能在任意线程、任意时刻被触发，没有可监听的 Compose 状态。
    // 页面上没有启用任何规则时不轮询，免得白耗电量。
    LaunchedEffect(Unit) {
        while (true) {
            delay(1_000)
            if (ProbeRuntime.isActive()) state.refresh()
        }
    }

    return state
}

@Composable
internal fun ProbePanel(state: ProbePanelState) {
    val timeFormat = remember { SimpleDateFormat("HH:mm:ss", Locale.getDefault()) }

    Column(Modifier.fillMaxWidth()) {
        GattaPreferenceGroup {
            Text(
                text = AppStrings.get(R.string.fpp_000) +
                    AppStrings.get(R.string.fpp_001) +
                    AppStrings.get(R.string.fpp_002),
                style = MiuixTheme.textStyles.footnote1,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                modifier = Modifier.padding(16.dp),
            )
        }

        Spacer(Modifier.height(16.dp))
        GattaPreferenceGroupTitle(AppStrings.get(R.string.fpp_003))

        ProbeTargets.all.forEachIndexed { index, target ->
            if (index > 0) Spacer(Modifier.height(10.dp))
            val rule = state.ruleOf(target)
            val hitCount = state.counts[target.id] ?: 0

            GattaPreferenceGroup {
                Column(Modifier.fillMaxWidth().padding(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            Modifier
                                .size(8.dp)
                                .clip(CircleShape)
                                .background(
                                    if (rule.enabled) StatusSuccess
                                    else MiuixTheme.colorScheme.onSurfaceVariantSummary.copy(alpha = 0.4f),
                                ),
                        )
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                text = target.label,
                                style = MiuixTheme.textStyles.body1,
                                color = MiuixTheme.colorScheme.onSurface,
                            )
                            Text(
                                text = target.description,
                                style = MiuixTheme.textStyles.footnote1,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Spacer(Modifier.width(12.dp))
                        GattaSwitch(
                            checked = rule.enabled,
                            onCheckedChange = { on ->
                                state.update(target) { it.copy(enabled = on) }
                            },
                        )
                    }

                    if (rule.enabled) {
                        Spacer(Modifier.height(10.dp))
                        Row(
                            modifier = Modifier.horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            ProbeAction.entries.forEach { action ->
                                GattaChoiceChip(
                                    text = action.label,
                                    selected = rule.action == action,
                                    onClick = {
                                        state.update(target) { it.copy(action = action) }
                                    },
                                )
                            }
                        }
                        Spacer(Modifier.height(8.dp))
                        Text(
                            text = rule.action.hint +
                                if (rule.action == ProbeAction.DELAY) AppStrings.get(R.string.fpp_004, rule.delayMillis) else "",
                            style = MiuixTheme.textStyles.footnote1,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                        if (rule.action == ProbeAction.DELAY) {
                            Spacer(Modifier.height(6.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                listOf(200L, 500L, 1_000L).forEach { millis ->
                                    GattaChoiceChip(
                                        text = "${millis}ms",
                                        selected = rule.delayMillis == millis,
                                        onClick = {
                                            state.update(target) { it.copy(delayMillis = millis) }
                                        },
                                    )
                                }
                            }
                        }
                    }

                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = if (hitCount == 0) AppStrings.get(R.string.fpp_005) else AppStrings.get(R.string.fpp_006, hitCount),
                        style = MiuixTheme.textStyles.footnote2,
                        color = if (rule.enabled) MiuixTheme.colorScheme.primary
                        else MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                }
            }
        }

        Spacer(Modifier.height(16.dp))
        GattaPreferenceGroupTitle(AppStrings.get(R.string.fpp_007))

        GattaPreferenceGroup {
            if (state.hits.isEmpty()) {
                Text(
                    text = AppStrings.get(R.string.fpp_008),
                    style = MiuixTheme.textStyles.footnote1,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    modifier = Modifier.padding(16.dp),
                )
            }
            state.hits.take(20).forEachIndexed { index, hit ->
                if (index > 0) GattaPreferenceDivider(hasLeading = false)
                Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = hit.label,
                            style = MiuixTheme.textStyles.body2,
                            color = MiuixTheme.colorScheme.onSurface,
                        )
                        Spacer(Modifier.width(8.dp))
                        ProbePill(
                            text = hit.action.label,
                            tint = if (hit.action == ProbeAction.THROW) MiuixTheme.colorScheme.error
                            else MiuixTheme.colorScheme.primary,
                        )
                        Spacer(Modifier.weight(1f))
                        Text(
                            text = timeFormat.format(Date(hit.at)),
                            style = MiuixTheme.textStyles.footnote2,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                    }
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = "${hit.durationMillis}ms · ${hit.outcome}",
                        style = MiuixTheme.textStyles.footnote1,
                        color = if (hit.outcome == AppStrings.get(R.string.fpp_009)) StatusSuccess else StatusWarning,
                    )
                    hit.args.forEach { (name, value) ->
                        Text(
                            text = "$name = $value",
                            style = MiuixTheme.textStyles.footnote1,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }

        Spacer(Modifier.height(10.dp))
        GattaPreferenceGroup {
            GattaArrowPreference(
                title = AppStrings.get(R.string.fpp_010),
                summary = AppStrings.get(R.string.fpp_011),
                onClick = state::clearHistory,
            )
            GattaPreferenceDivider()
            GattaArrowPreference(
                title = AppStrings.get(R.string.fpp_012),
                summary = AppStrings.get(R.string.fpp_013),
                onClick = state::clearAll,
            )
        }
    }
}

@Composable
private fun ProbePill(text: String, tint: Color) {
    Text(
        text = text,
        style = MiuixTheme.textStyles.footnote2,
        color = tint,
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(tint.copy(alpha = 0.12f))
            .padding(horizontal = 8.dp, vertical = 2.dp),
    )
}
