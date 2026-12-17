package io.gatta.core.ui.voice

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import io.gatta.core.R
import io.gatta.core.core.boot.GattaCoreResumeAfterInstall
import io.gatta.core.ui.components.GattaPreference
import io.gatta.core.ui.components.GattaPreferenceDivider
import io.gatta.core.ui.components.GattaPreferenceGroup
import io.gatta.core.ui.components.GattaPreferenceGroupTitle
import io.gatta.core.ui.components.GattaSwitchPreference
import kotlinx.coroutines.launch

/**
 * 安装后自动续接。
 *
 * 打开后，**每次安装/更新这个 App**，界面会被自动拉回来，
 * 并把这里填的续接提示显示在输入框旁，**由用户自己确认发送**。
 *
 * 有意不做的事：不自动替用户发消息。自动发言等于代替用户说话，越权。
 */
@Composable
internal fun SpeechResumeAfterInstallSection() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var enabled by rememberSaveable { mutableStateOf(GattaCoreResumeAfterInstall.isEnabled(context)) }
    var message by rememberSaveable { mutableStateOf(GattaCoreResumeAfterInstall.message(context)) }
    val maxLength = remember { 2000 }

    Column {
        GattaPreferenceGroupTitle(stringResource(R.string.speech_resume_group))
        GattaPreferenceGroup {
            GattaSwitchPreference(
                title = stringResource(R.string.speech_resume_enabled),
                summary = stringResource(R.string.speech_resume_enabled_summary),
                checked = enabled,
                onCheckedChange = {
                    enabled = it
                    GattaCoreResumeAfterInstall.setEnabled(context, it)
                },
            )
            GattaPreferenceDivider(hasLeading = false)
            SpeechFieldColumn {
                SpeechField(
                    label = stringResource(R.string.speech_resume_message),
                    value = message,
                    singleLine = false,
                    enabled = enabled,
                    onChange = {
                        if (it.length <= maxLength) {
                            message = it
                            scope.launch {
                                GattaCoreResumeAfterInstall.setMessage(context, it)
                            }
                        }
                    },
                )
            }
        }
        SpeechNote(stringResource(R.string.speech_resume_note))
    }
}
