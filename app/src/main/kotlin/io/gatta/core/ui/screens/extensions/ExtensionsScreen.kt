package io.gatta.core.ui.screens.extensions

import io.gatta.core.AppStrings
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import io.gatta.core.GattaApp
import io.gatta.core.R
import io.gatta.core.core.ExtensionDescriptor
import io.gatta.core.ui.components.GattaPreference
import io.gatta.core.ui.components.GattaPreferenceDivider
import io.gatta.core.ui.components.GattaPreferenceGroup
import io.gatta.core.ui.components.GattaPreferenceGroupTitle
import io.gatta.core.ui.components.MiuixScaffoldPage
import io.gatta.core.ui.voice.SpeechNote

/**
 * 已安装扩展列表。
 *
 * **这是扩展体系第一个用户可见的界面。**
 * 在此之前，扩展加载成功或失败只会变成无人订阅的 EventBus 事件，
 * 用户完全看不到（2026-11-11 审计结论）。
 */
@Composable
internal fun ExtensionsScreen(onBack: () -> Unit) {
    val runtime = remember { GattaApp.gattaCoreRuntimeOrNull }
    // 加载是异步的，界面打开时可能还没跑完；用一个可刷新的计数器读取快照。
    var refreshTick by remember { mutableIntStateOf(0) }
    val loaded: List<ExtensionDescriptor> = remember(refreshTick, runtime) {
        runtime?.loadedExtensions().orEmpty()
    }
    val rejected: List<String> = remember(refreshTick, runtime) {
        runtime?.rejectedExtensions().orEmpty()
    }
    val sharedHint: String? = remember(refreshTick, runtime) {
        runtime?.sharedRejectedReason
    }

    MiuixScaffoldPage(
        title = stringResource(R.string.extensions_title),
        onBack = onBack,
        modifier = Modifier,
    ) {
        if (runtime == null) {
            item(key = "notready") { SpeechNote(stringResource(R.string.extensions_not_ready)) }
            return@MiuixScaffoldPage
        }
        item(key = "refresh") {
            GattaPreference(
                title = stringResource(R.string.extensions_refresh),
                summary = stringResource(R.string.extensions_count, loaded.size),
                onClick = { refreshTick++ },
            )
        }
        if (sharedHint != null) {
            item(key = "shared_hint") { SpeechNote(sharedHint) }
        }
        if (loaded.isEmpty()) {
            item(key = "empty") { SpeechNote(stringResource(R.string.extensions_empty)) }
        } else {
            item(key = "list_title") {
                GattaPreferenceGroupTitle(stringResource(R.string.extensions_loaded))
            }
            loaded.forEachIndexed { index, descriptor ->
                item(key = "ext_$index") {
                    Column {
                        if (index > 0) GattaPreferenceDivider()
                        GattaPreference(
                            title = descriptor.manifest.id,
                            summary = buildString {
                                append("v").append(descriptor.manifest.version)
                                if (descriptor.manifest.contributes.isNotEmpty()) {
                                    append(" · ").append(descriptor.manifest.contributes.size).append(AppStrings.get(R.string.es_000))
                                }
                                if (descriptor.hasSkillMarkdown) append(" · skill.md")
                                append(if (descriptor.trusted) AppStrings.get(R.string.es_001) else AppStrings.get(R.string.es_002))
                            },
                            onClick = {},
                        )
                    }
                }
            }
        }
        if (rejected.isNotEmpty()) {
            item(key = "rejected_title") {
                GattaPreferenceGroupTitle(stringResource(R.string.extensions_rejected))
            }
            rejected.forEachIndexed { index, reason ->
                item(key = "rej_$index") {
                    Column {
                        if (index > 0) GattaPreferenceDivider()
                        GattaPreference(title = reason, onClick = {})
                    }
                }
            }
        }
        item(key = "note") { SpeechNote(stringResource(R.string.extensions_note)) }
    }
}
