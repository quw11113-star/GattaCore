package io.gatta.core.ui.screens.terminal

import io.gatta.core.AppStrings
import io.gatta.core.R
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.gatta.core.agent.shizuku.SelfShizukuController
import io.gatta.core.agent.shizuku.SelfShizukuStatus
import io.gatta.core.ui.components.GattaCard
import io.gatta.core.ui.components.GattaPreference
import io.gatta.core.ui.components.GattaPreferenceDefaults
import io.gatta.core.ui.components.GattaPreferenceGroup
import io.gatta.core.ui.components.GattaTextButton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * Shell 权限通道卡片。
 *
 * 有 Root：直接用 app_process 拉起自有服务，拿 uid=0。
 * 没有 Root：不自带 ADB 通道，引导用户安装 Shizuku（开源项目，Rikka 出品）后接入。
 *
 * 文案暂时硬编码中文，功能稳定后再抽到 strings.xml。
 */
@Composable
internal fun SelfShizukuCard(context: Context) {
    val scope = rememberCoroutineScope()
    var status by remember { mutableStateOf<SelfShizukuStatus>(SelfShizukuStatus.Idle) }
    var enabled by remember { mutableStateOf(SelfShizukuController.enabled()) }
    var busy by remember { mutableStateOf(true) }

    LaunchedEffect(context) {
        SelfShizukuController.refreshEnabled(context)
        enabled = SelfShizukuController.enabled()
        status = withContext(Dispatchers.IO) { SelfShizukuController.probe(context) }
        busy = false
    }

    val running = status is SelfShizukuStatus.Running
    val hasRoot = SelfShizukuController.rootAvailable

    GattaCard(
        modifier = Modifier
            .padding(horizontal = GattaPreferenceDefaults.SidePadding)
            .padding(bottom = GattaPreferenceDefaults.GroupSpacing),
        insideMargin = PaddingValues(16.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(text = AppStrings.get(R.string.ssc_000), style = MiuixTheme.textStyles.headline1)
            Text(
                text = statusText(status),
                style = MiuixTheme.textStyles.footnote1,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )

            if (hasRoot) {
                Text(
                    text = AppStrings.get(R.string.ssc_001),
                    style = MiuixTheme.textStyles.footnote1,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
                if (running) {
                    GattaTextButton(
                        text = if (busy) AppStrings.get(R.string.ssc_002) else AppStrings.get(R.string.ssc_003),
                        enabled = !busy,
                        onClick = {
                            scope.launch {
                                busy = true
                                withContext(Dispatchers.IO) { SelfShizukuController.stop(context) }
                                status = SelfShizukuController.probe(context)
                                busy = false
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.textButtonColorsPrimary(),
                    )
                } else {
                    GattaTextButton(
                        text = if (busy) AppStrings.get(R.string.ssc_004) else AppStrings.get(R.string.ssc_005),
                        enabled = !busy,
                        onClick = {
                            scope.launch {
                                busy = true
                                status = withContext(Dispatchers.IO) { SelfShizukuController.start(context) }
                                busy = false
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.textButtonColorsPrimary(),
                    )
                }
            } else {
                Text(
                    text = AppStrings.get(R.string.ssc_006) +
                        AppStrings.get(R.string.ssc_007) +
                        AppStrings.get(R.string.ssc_008),
                    style = MiuixTheme.textStyles.footnote1,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
            }

            // Shizuku 入口始终显示：没有 Root 时是主路径，有 Root 时是备选。
            if (hasRoot) {
                Text(
                    text = AppStrings.get(R.string.ssc_009),
                    style = MiuixTheme.textStyles.footnote1,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
            }
            GattaTextButton(
                text = AppStrings.get(R.string.ssc_010),
                onClick = { openUrl(context, SHIZUKU_DOWNLOAD) },
                modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.textButtonColorsPrimary(),
            )
            GattaTextButton(
                text = AppStrings.get(R.string.ssc_011),
                onClick = { openUrl(context, SHIZUKU_HOME) },
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }

    GattaPreferenceGroup {
        GattaPreference(
            title = AppStrings.get(R.string.ssc_012),
            summary = if (enabled) {
                AppStrings.get(R.string.ssc_013)
            } else {
                AppStrings.get(R.string.ssc_014)
            },
            endActions = {
                Text(
                    text = if (enabled) AppStrings.get(R.string.ssc_015) else AppStrings.get(R.string.ssc_016),
                    style = MiuixTheme.textStyles.body2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantActions,
                )
            },
            onClick = {
                val next = !enabled
                enabled = next
                scope.launch(Dispatchers.IO) {
                    SelfShizukuController.setEnabled(context, next)
                }
            },
        )
    }
}

private fun openUrl(context: Context, url: String) {
    runCatching {
        context.startActivity(
            Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }
}

private const val SHIZUKU_DOWNLOAD = "https://shizuku.rikka.app/download/"
private const val SHIZUKU_HOME = "https://github.com/RikkaApps/Shizuku"

private fun statusText(status: SelfShizukuStatus): String = when (status) {
    SelfShizukuStatus.Idle -> AppStrings.get(R.string.ssc_017)
    SelfShizukuStatus.Starting -> AppStrings.get(R.string.ssc_018)
    is SelfShizukuStatus.Running -> AppStrings.get(R.string.ssc_019, status.uid, status.pid)
    is SelfShizukuStatus.Failed -> AppStrings.get(R.string.ssc_020, status.code, status.message ?: "")
}
