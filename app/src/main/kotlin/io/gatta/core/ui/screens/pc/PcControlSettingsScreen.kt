package io.gatta.core.ui.screens.pc

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import top.yukonga.miuix.kmp.theme.MiuixTheme
import io.gatta.core.R
import io.gatta.core.agent.pc.PcAgentDeployer
import io.gatta.core.agent.pc.PcControlClient
import io.gatta.core.config.Prefs
import io.gatta.core.data.model.PcControlSettings
import io.gatta.core.data.repository.PcControlRepository
import io.gatta.core.ui.components.GattaArrowPreference
import io.gatta.core.ui.components.GattaPreferenceDivider
import io.gatta.core.ui.components.GattaPreferenceGroup
import io.gatta.core.ui.components.GattaPreferenceGroupTitle
import io.gatta.core.ui.components.MiuixScaffoldPage
import io.gatta.core.ui.voice.SpeechField
import io.gatta.core.ui.voice.SpeechFieldColumn
import io.gatta.core.ui.voice.SpeechNote
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * 电脑端控制设置。
 *
 * 三块内容：
 * 1. **部署** —— 新电脑没有装服务时，从这里下载电脑端安装程序
 * 2. **连接** —— 地址、令牌、超时
 * 3. **测试** —— 连一下试试
 */
@Composable
internal fun PcControlSettingsScreen(onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    val context = androidx.compose.ui.platform.LocalContext.current
    val store = remember { PcControlStore(scope, context.applicationContext) }
    val settings = store.settings

    MiuixScaffoldPage(
        title = stringResource(R.string.pc_control_title),
        onBack = onBack,
        modifier = Modifier,
    ) {
        if (!store.loaded) {
            item(key = "loading") { SpeechNote(stringResource(R.string.pc_control_loading)) }
            return@MiuixScaffoldPage
        }
        if (!Prefs.isEnabled(Prefs.Keys.AGENT_PC_CONTROL_TOOLS)) {
            item(key = "disabled") {
                Column {
                    SpeechNote(stringResource(R.string.pc_control_disabled_note))
                }
            }
        }
        item(key = "deploy") {
            Column {
                GattaPreferenceGroupTitle(stringResource(R.string.pc_control_group_deploy))
                GattaPreferenceGroup {
                    GattaArrowPreference(
                        title = stringResource(R.string.pc_control_export),
                        summary = store.deployMessage ?: stringResource(R.string.pc_control_export_summary),
                        onClick = { store.downloadInstaller() },
                    )
                }
                store.deployProgress?.let { percent -> PcDownloadProgressBar(percent) }
                SpeechNote(stringResource(R.string.pc_control_export_note))
            }
        }
        item(key = "connection") {
            Column {
                GattaPreferenceGroupTitle(stringResource(R.string.pc_control_group_connection))
                GattaPreferenceGroup {
                    SpeechFieldColumn {
                        SpeechField(
                            label = stringResource(R.string.pc_control_base_url),
                            value = settings.baseUrl,
                            onChange = { store.edit(settings.copy(baseUrl = it.trim())) },
                        )
                        SpeechField(
                            label = stringResource(R.string.pc_control_token),
                            value = settings.token,
                            secret = true,
                            onChange = { store.edit(settings.copy(token = it.trim())) },
                        )
                        SpeechField(
                            label = stringResource(R.string.pc_control_timeout),
                            value = settings.timeoutSeconds.toString(),
                            onChange = { raw ->
                                raw.trim().toIntOrNull()?.let { value ->
                                    store.edit(settings.copy(timeoutSeconds = value))
                                }
                            },
                        )
                    }
                    GattaPreferenceDivider(hasLeading = false)
                    GattaArrowPreference(
                        title = stringResource(R.string.pc_control_test),
                        summary = store.message,
                        onClick = { store.test() },
                    )
                    GattaPreferenceDivider(hasLeading = false)
                    GattaArrowPreference(
                        title = stringResource(R.string.pc_control_save),
                        onClick = { store.save() },
                    )
                }
                SpeechNote(stringResource(R.string.pc_control_note))
            }
        }
    }
}

internal class PcControlStore(
    private val scope: CoroutineScope,
    private val appContext: android.content.Context,
) {
    var settings by mutableStateOf(PcControlSettings())
        private set
    var loaded by mutableStateOf(false)
        private set
    var message by mutableStateOf<String?>(null)
        private set
    var deployMessage by mutableStateOf<String?>(null)
        private set
    var deployProgress by mutableStateOf<Int?>(null)
        private set

    init {
        scope.launch {
            settings = PcControlRepository.settings()
            loaded = true
        }
    }

    fun edit(next: PcControlSettings) {
        settings = next
        message = null
    }

    fun save() {
        scope.launch {
            val problem = PcControlRepository.validate(settings)
            if (problem != null) {
                message = problem
                return@launch
            }
            PcControlRepository.save(settings)
            message = appContext.getString(R.string.gatta_pc_saved)
        }
    }

    fun test() {
        scope.launch {
            message = appContext.getString(R.string.gatta_pc_connecting)
            val problem = PcControlRepository.validate(settings)
            if (problem != null) {
                message = problem
                return@launch
            }
            message = when (val r = PcControlClient.ping(settings)) {
                is PcControlClient.Result.Ok -> {
                    val version = runCatching {
                        org.json.JSONObject(r.body).optString("version").trim()
                    }.getOrDefault("")
                    val base = appContext.getString(R.string.gatta_pc_connected)
                    if (version.isNotEmpty()) "$base（$version）" else base
                }
                is PcControlClient.Result.Failure -> r.message
            }
        }
    }

    /** 从仓库下载电脑端安装程序到 Download/，下载中把进度（0..100）写给界面进度条。 */
    fun downloadInstaller() {
        if (deployProgress != null) return
        scope.launch {
            deployProgress = 0
            deployMessage = appContext.getString(R.string.gatta_pc_downloading)
            val result = PcAgentDeployer.download { percent ->
                if (percent != deployProgress) {
                    scope.launch { deployProgress = percent }
                }
            }
            deployProgress = null
            deployMessage = when (result) {
                is PcAgentDeployer.Result.Ok ->
                    appContext.getString(R.string.gatta_pc_download_ok, result.path)
                is PcAgentDeployer.Result.Failure -> result.message
            }
        }
    }
}

/** 下载进度条：底槽 + 百分比填充。 */
@Composable
private fun PcDownloadProgressBar(percent: Int) {
    val fraction = percent.coerceIn(0, 100) / 100f
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 6.dp)
            .height(6.dp)
            .clip(RoundedCornerShape(3.dp))
            .background(MiuixTheme.colorScheme.secondaryContainer),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth(fraction)
                .fillMaxHeight()
                .background(MiuixTheme.colorScheme.primary),
        )
    }
}
