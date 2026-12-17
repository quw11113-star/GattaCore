package io.gatta.core.ui.screens.hub

import io.gatta.core.R
import androidx.compose.ui.res.stringResource
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp
import io.gatta.core.ui.components.GattaArrowPreference
import io.gatta.core.ui.components.GattaIcons
import io.gatta.core.ui.components.GattaPreferenceColors
import io.gatta.core.ui.components.GattaPreferenceDivider
import io.gatta.core.ui.components.GattaPreferenceGroup
import io.gatta.core.ui.components.GattaPreferenceGroupTitle
import io.gatta.core.ui.components.GattaPreferenceIcon
import io.gatta.core.ui.components.MiuixScaffoldPage
import io.gatta.core.ui.navigation.AppRoute
import io.gatta.core.ui.components.preferenceIconTint

/**
 * 能力中心。
 *
 * 为什么要有这一页：路由原来是 41 个平铺的 entry，按「页面」排而不是按
 * 「你要干什么」排，结果是设置里越堆越长、新加的项永远在最底下。
 *
 * 这一页按**用途**分组，只做导航聚合，不搬动任何原有路由——
 * 原入口一个都不删，所以回退成本是零：删掉这一页，功能全在。
 */
@Composable
internal fun CapabilityHubScreen(
    onBack: () -> Unit,
    onNavigate: (AppRoute) -> Unit,
) {
    MiuixScaffoldPage(title = stringResource(R.string.route_capability_hub), onBack = onBack) {

        item(key = "title_work") { GattaPreferenceGroupTitle(stringResource(R.string.instrument_nav_work)) }
        item(key = "work") {
            GattaPreferenceGroup {
                GattaArrowPreference(
                    title = stringResource(R.string.route_terminal),
                    summary = stringResource(R.string.hub_terminal_summary),
                    startAction = { GattaPreferenceIcon(GattaIcons.terminal, tint = preferenceIconTint()) },
                    onClick = { onNavigate(AppRoute.Terminal) },
                )
                GattaPreferenceDivider()
                GattaArrowPreference(
                    title = stringResource(R.string.route_task_center),
                    summary = stringResource(R.string.hub_task_center_summary),
                    startAction = { GattaPreferenceIcon(GattaIcons.subagents, tint = preferenceIconTint()) },
                    onClick = { onNavigate(AppRoute.SubagentTaskCenter) },
                )
                GattaPreferenceDivider()
                GattaArrowPreference(
                    title = stringResource(R.string.hub_browser),
                    summary = stringResource(R.string.hub_browser_summary),
                    startAction = { GattaPreferenceIcon(GattaIcons.globe, tint = preferenceIconTint()) },
                    onClick = { onNavigate(AppRoute.Browser()) },
                )
                GattaPreferenceDivider()
                GattaArrowPreference(
                    title = stringResource(R.string.hub_workspace),
                    summary = stringResource(R.string.hub_workspace_summary),
                    startAction = { GattaPreferenceIcon(GattaIcons.folder, tint = preferenceIconTint()) },
                    onClick = { onNavigate(AppRoute.Workspace) },
                )
                GattaPreferenceDivider()
                GattaArrowPreference(
                    title = stringResource(R.string.hub_linux_env),
                    summary = stringResource(R.string.hub_linux_summary),
                    startAction = { GattaPreferenceIcon(GattaIcons.server, tint = preferenceIconTint()) },
                    onClick = { onNavigate(AppRoute.LinuxEnvironment) },
                )
                GattaPreferenceDivider()
                GattaArrowPreference(
                    title = stringResource(R.string.route_trucksim),
                    summary = stringResource(R.string.hub_trucksim_summary),
                    startAction = { GattaPreferenceIcon(GattaIcons.globe, tint = preferenceIconTint()) },
                    onClick = { onNavigate(AppRoute.TruckSim) },
                )
            }
        }

        item(key = "title_capability") { GattaPreferenceGroupTitle(stringResource(R.string.instrument_nav_ability)) }
        item(key = "capability") {
            GattaPreferenceGroup {
                GattaArrowPreference(
                    title = "Skills",
                    summary = stringResource(R.string.hub_skills_summary),
                    startAction = { GattaPreferenceIcon(GattaIcons.skills, tint = preferenceIconTint()) },
                    onClick = { onNavigate(AppRoute.Skills) },
                )
                GattaPreferenceDivider()
                GattaArrowPreference(
                    title = stringResource(R.string.hub_subagents),
                    summary = stringResource(R.string.hub_subagents_summary),
                    startAction = { GattaPreferenceIcon(GattaIcons.subagents, tint = preferenceIconTint()) },
                    onClick = { onNavigate(AppRoute.Subagents) },
                )
                GattaPreferenceDivider()
                GattaArrowPreference(
                    title = stringResource(R.string.hub_mcp_services),
                    summary = stringResource(R.string.hub_mcp_summary),
                    startAction = { GattaPreferenceIcon(GattaIcons.mcp, tint = preferenceIconTint()) },
                    onClick = { onNavigate(AppRoute.McpServers) },
                )
                GattaPreferenceDivider()
                GattaArrowPreference(
                    title = stringResource(R.string.ui_tool_a72ef1),
                    summary = stringResource(R.string.hub_tools_summary),
                    startAction = { GattaPreferenceIcon(GattaIcons.tools, tint = preferenceIconTint()) },
                    onClick = { onNavigate(AppRoute.Tools) },
                )
            }
        }

        item(key = "title_role") { GattaPreferenceGroupTitle(stringResource(R.string.hub_characters_memory)) }
        item(key = "role") {
            GattaPreferenceGroup {
                GattaArrowPreference(
                    title = stringResource(R.string.nav_characters),
                    summary = stringResource(R.string.hub_characters_summary),
                    startAction = { GattaPreferenceIcon(GattaIcons.characters, tint = preferenceIconTint()) },
                    onClick = { onNavigate(AppRoute.Characters) },
                )
                GattaPreferenceDivider()
                GattaArrowPreference(
                    title = stringResource(R.string.route_memory),
                    summary = stringResource(R.string.hub_memory_summary),
                    startAction = { GattaPreferenceIcon(GattaIcons.memory, tint = preferenceIconTint()) },
                    onClick = { onNavigate(AppRoute.Memory) },
                )
                GattaPreferenceDivider()
                GattaArrowPreference(
                    title = stringResource(R.string.hub_gifts_banner),
                    summary = stringResource(R.string.hub_gifts),
                    startAction = { GattaPreferenceIcon(GattaIcons.gift, tint = preferenceIconTint()) },
                    onClick = { onNavigate(AppRoute.GattaGifts) },
                )
            }
        }

        item(key = "title_system") { GattaPreferenceGroupTitle(stringResource(R.string.hub_system)) }
        item(key = "system") {
            GattaPreferenceGroup {
                GattaArrowPreference(
                    title = stringResource(R.string.route_permissions),
                    summary = stringResource(R.string.hub_permissions_summary),
                    startAction = { GattaPreferenceIcon(GattaIcons.shield, tint = preferenceIconTint()) },
                    onClick = { onNavigate(AppRoute.Permissions) },
                )
                GattaPreferenceDivider()
                GattaArrowPreference(
                    title = stringResource(R.string.route_framework_manager),
                    summary = stringResource(R.string.hub_framework_summary),
                    startAction = { GattaPreferenceIcon(GattaIcons.layers, tint = preferenceIconTint()) },
                    onClick = { onNavigate(AppRoute.FrameworkManager) },
                )
                GattaPreferenceDivider()
                GattaArrowPreference(
                    title = stringResource(R.string.route_hook_scripts),
                    summary = stringResource(R.string.hub_hook_summary),
                    startAction = { GattaPreferenceIcon(GattaIcons.sliders, tint = preferenceIconTint()) },
                    onClick = { onNavigate(AppRoute.HookScripts) },
                )
                GattaPreferenceDivider()
                GattaArrowPreference(
                    title = stringResource(R.string.route_selfdrive),
                    summary = stringResource(R.string.hub_selfdrive_summary),
                    startAction = { GattaPreferenceIcon(GattaIcons.moon, tint = preferenceIconTint()) },
                    onClick = { onNavigate(AppRoute.SelfDrive) },
                )
                GattaPreferenceDivider()
                GattaArrowPreference(
                    title = stringResource(R.string.data_backup_actions),
                    summary = stringResource(R.string.hub_backup_summary),
                    startAction = { GattaPreferenceIcon(GattaIcons.backup, tint = preferenceIconTint()) },
                    onClick = { onNavigate(AppRoute.DataBackup) },
                )
            }
        }

        item(key = "title_me") { GattaPreferenceGroupTitle(stringResource(R.string.hub_mine)) }
        item(key = "me") {
            GattaPreferenceGroup {
                GattaArrowPreference(
                    title = stringResource(R.string.settings_domain_appearance),
                    summary = stringResource(R.string.hub_appearance_summary),
                    startAction = { GattaPreferenceIcon(GattaIcons.palette, tint = preferenceIconTint()) },
                    onClick = { onNavigate(AppRoute.AppearanceSettings) },
                )
                GattaPreferenceDivider()
                GattaArrowPreference(
                    title = stringResource(R.string.reading_settings_title),
                    summary = stringResource(R.string.hub_reading_summary),
                    startAction = { GattaPreferenceIcon(GattaIcons.bookOpen, tint = preferenceIconTint()) },
                    onClick = { onNavigate(AppRoute.ReadingSettings) },
                )
                GattaPreferenceDivider()
                GattaArrowPreference(
                    title = stringResource(R.string.speech_settings_title),
                    summary = stringResource(R.string.hub_voice_summary),
                    startAction = { GattaPreferenceIcon(GattaIcons.mic, tint = preferenceIconTint()) },
                    onClick = { onNavigate(AppRoute.SpeechSettings) },
                )
                GattaPreferenceDivider()
                GattaArrowPreference(
                    title = stringResource(R.string.hub_model_services),
                    summary = stringResource(R.string.hub_model_services_summary),
                    startAction = { GattaPreferenceIcon(GattaIcons.server, tint = preferenceIconTint()) },
                    onClick = { onNavigate(AppRoute.ModelProviders) },
                )
            }
        }
    }
}
