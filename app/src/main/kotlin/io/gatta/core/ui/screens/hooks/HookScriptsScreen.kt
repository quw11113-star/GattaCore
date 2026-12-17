package io.gatta.core.ui.screens.hooks

import io.gatta.core.AppStrings
import io.gatta.core.R
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import io.gatta.core.hook.HookPoint
import io.gatta.core.hook.HookScript
import io.gatta.core.hook.HookScriptRuntime
import io.gatta.core.hook.HookScriptStore
import io.gatta.core.ui.components.GattaPreferenceDivider
import io.gatta.core.ui.components.GattaPreferenceGroup
import io.gatta.core.ui.components.GattaPreferenceGroupTitle
import io.gatta.core.ui.components.GattaSwitchPreference
import io.gatta.core.ui.components.GattaTextButton
import io.gatta.core.ui.components.MiuixScaffoldPage
import org.json.JSONObject
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * hook 脚本管理。
 *
 * 这一页是**给你看**的：开了几个、每个挂在哪个点、跑一遍会改成什么样。
 * 脚本一律只作用于 Gatta 自己的组件，不注入系统进程——这是底线，
 * 写在这一页最上面，而不是藏在文档里。
 */
@Composable
internal fun HookScriptsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    var scripts by remember { mutableStateOf<List<HookScript>>(emptyList()) }
    var report by remember { mutableStateOf("") }

    LaunchedEffect(Unit) {
        HookScriptRuntime.reload(context)
        scripts = HookScriptRuntime.scripts()
    }

    val enabledCount = scripts.count { it.enabled }

    MiuixScaffoldPage(title = AppStrings.get(R.string.hss_000), onBack = onBack) {
        item(key = "summary") {
            GattaPreferenceGroup {
                Column(Modifier.fillMaxWidth().padding(16.dp)) {
                    Text(
                        text = if (enabledCount == 0) AppStrings.get(R.string.hss_001) else AppStrings.get(R.string.hss_002, enabledCount, scripts.size),
                        style = MiuixTheme.textStyles.body1,
                        color = MiuixTheme.colorScheme.onSurface,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = AppStrings.get(R.string.hss_003),
                        style = MiuixTheme.textStyles.footnote1,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                }
            }
        }

        item(key = "title") {
            GattaPreferenceGroupTitle(AppStrings.get(R.string.hss_004))
        }

        item(key = "scripts") {
            GattaPreferenceGroup {
                if (scripts.isEmpty()) {
                    Column(Modifier.fillMaxWidth().padding(16.dp)) {
                        Text(
                            text = AppStrings.get(R.string.hss_005),
                            style = MiuixTheme.textStyles.footnote1,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                    }
                }
                scripts.forEachIndexed { index, script ->
                    if (index > 0) GattaPreferenceDivider()
                    GattaSwitchPreference(
                        title = script.name,
                        summary = buildString {
                            append(script.summary())
                            if (script.description.isNotBlank()) append("　").append(script.description)
                        },
                        checked = script.enabled,
                        onCheckedChange = { on ->
                            HookScriptStore.setEnabled(context, script.id, on)
                            HookScriptRuntime.reload(context)
                            scripts = HookScriptRuntime.scripts()
                        },
                    )
                }
            }
        }

        item(key = "test") {
            GattaPreferenceGroup {
                Column(Modifier.fillMaxWidth().padding(16.dp)) {
                    Text(
                        text = AppStrings.get(R.string.hss_006),
                        style = MiuixTheme.textStyles.body1,
                        color = MiuixTheme.colorScheme.onSurface,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = AppStrings.get(R.string.hss_007),
                        style = MiuixTheme.textStyles.footnote1,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                    Spacer(Modifier.height(12.dp))
                    GattaTextButton(
                        text = AppStrings.get(R.string.hss_008),
                        onClick = {
                            val payload = JSONObject()
                                .put("name", "terminal")
                                .put("id", "self-test")
                                .put("arguments", JSONObject().put("command", "rm -rf /"))
                            val outcome = HookScriptRuntime.preview(HookPoint.TOOL_ARGUMENTS, payload)
                            report = buildString {
                                if (outcome.applied.isEmpty() && outcome.failed.isEmpty() && outcome.blocked == null) {
                                    append(AppStrings.get(R.string.hss_009))
                                } else {
                                    outcome.applied.forEach { append(AppStrings.get(R.string.hss_010)).append(it).append('\n') }
                                    outcome.failed.forEach { append(AppStrings.get(R.string.hss_011)).append(it).append('\n') }
                                    outcome.blocked?.let { append(AppStrings.get(R.string.hss_012)).append(it).append("）\n") }
                                    if (outcome.blocked == null) {
                                        append(AppStrings.get(R.string.hss_013)).append(outcome.payload.optJSONObject("arguments"))
                                    }
                                }
                            }
                        },
                    )
                    if (report.isNotBlank()) {
                        Spacer(Modifier.height(12.dp))
                        Text(
                            text = report,
                            style = MiuixTheme.textStyles.footnote1,
                            color = MiuixTheme.colorScheme.onSurface,
                        )
                    }
                }
            }
        }

        item(key = "note") {
            GattaPreferenceGroup {
                Column(Modifier.fillMaxWidth().padding(16.dp)) {
                    Text(
                        text = AppStrings.get(R.string.hss_014),
                        style = MiuixTheme.textStyles.body1,
                        color = MiuixTheme.colorScheme.onSurface,
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = AppStrings.get(R.string.hss_015) +
                            AppStrings.get(R.string.hss_016) +
                            AppStrings.get(R.string.hss_017),
                        style = MiuixTheme.textStyles.footnote1,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                }
            }
        }
    }
}
