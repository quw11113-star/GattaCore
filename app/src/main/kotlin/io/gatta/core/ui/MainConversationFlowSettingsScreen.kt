package io.gatta.core.ui

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import io.gatta.core.R
import io.gatta.core.agent.handoff.HandoffMode
import io.gatta.core.agent.model.AgentToolResultPages
import io.gatta.core.config.Prefs
import io.gatta.core.ui.components.GattaArrowPreference
import io.gatta.core.ui.components.GattaPreferenceColors
import io.gatta.core.ui.components.GattaPreferenceDivider
import io.gatta.core.ui.components.GattaPreferenceGroup
import io.gatta.core.ui.components.GattaPreferenceGroupTitle
import io.gatta.core.ui.components.MiuixScaffoldPage
import io.gatta.core.ui.components.preferenceIconTint

@Composable
internal fun MainConversationFlowSettingsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val prefs = remember { Prefs.localAgentPreferences() }
    var handoffMode by remember { mutableStateOf(Prefs.handoffMode(prefs)) }
    MiuixScaffoldPage(title = stringResource(R.string.main_flow_title), onBack = onBack) {
        item(key = "flow_limits") {
            GattaPreferenceGroupTitle(stringResource(R.string.main_flow_limits))
            GattaPreferenceGroup { AgentToolBatchLimitPreference(context, prefs) }
        }
        item(key = "flow_tool_results") {
            GattaPreferenceGroupTitle(stringResource(R.string.main_flow_results))
            GattaPreferenceGroup {
                IntegerFlowPreference(
                    context, prefs, Prefs.Keys.AGENT_TOOL_RESULT_PAGING_CAP,
                    stringResource(R.string.main_flow_paging_cap),
                    stringResource(R.string.main_flow_paging_explanation),
                    stringResource(R.string.main_flow_paging_input),
                    read = { Prefs.toolResultPagingCap(it) },
                    valid = { it == 0 || it in AgentToolResultPages.MIN_CAP..AgentToolResultPages.MAX_CAP },
                    display = {
                        if (it == 0) stringResource(R.string.main_flow_paging_off)
                        else stringResource(R.string.main_flow_paging_value, it)
                    },
                )
            }
        }
        item(key = "flow_context") {
            GattaPreferenceGroupTitle(stringResource(R.string.main_flow_context))
            GattaPreferenceGroup {
                SwitchPref(
                    context = context, prefs = prefs,
                    title = stringResource(R.string.settings_auto_compaction),
                    summary = stringResource(R.string.main_flow_compaction_summary),
                    key = Prefs.Keys.AGENT_AUTO_COMPACTION_ENABLED,
                    icon = Icons.Rounded.Layers, iconTint = preferenceIconTint(),
                )
                GattaPreferenceDivider(hasLeading = false)
                GattaArrowPreference(
                    title = stringResource(R.string.main_flow_handoff_mode),
                    summary = stringResource(
                        when (handoffMode) {
                            HandoffMode.AUTO -> R.string.main_flow_handoff_mode_auto
                            HandoffMode.CONFIRM -> R.string.main_flow_handoff_mode_confirm
                            HandoffMode.OFF -> R.string.main_flow_handoff_mode_off
                        },
                    ),
                    onClick = {
                        val next = when (handoffMode) {
                            HandoffMode.AUTO -> HandoffMode.CONFIRM
                            HandoffMode.CONFIRM -> HandoffMode.OFF
                            HandoffMode.OFF -> HandoffMode.AUTO
                        }
                        Prefs.setHandoffMode(next, prefs)
                        handoffMode = next
                    },
                )
                GattaPreferenceDivider(hasLeading = false)
                IntegerFlowPreference(
                    context, prefs, Prefs.Keys.AGENT_HANDOFF_CLEAR_TOKENS,
                    stringResource(R.string.main_flow_handoff_clear_tokens),
                    stringResource(R.string.main_flow_handoff_clear_explanation),
                    stringResource(R.string.main_flow_handoff_clear_input),
                    read = { Prefs.handoffClearTokens(it) },
                    valid = { it == 0 || it in 20_000..400_000 },
                    display = {
                        if (it == 0) stringResource(R.string.main_flow_handoff_clear_auto)
                        else stringResource(R.string.main_flow_handoff_clear_value, it)
                    },
                )
                GattaPreferenceDivider(hasLeading = false)
                IntegerFlowPreference(
                    context, prefs, Prefs.Keys.AGENT_HANDOFF_MAX_DEPTH,
                    stringResource(R.string.main_flow_handoff_max_depth),
                    stringResource(R.string.main_flow_handoff_depth_explanation),
                    stringResource(R.string.main_flow_handoff_depth_input),
                    read = { Prefs.handoffMaxDepth(it) },
                    valid = { it in 1..5 },
                    display = { stringResource(R.string.main_flow_handoff_depth_value, it) },
                )
            }
        }
    }
}
