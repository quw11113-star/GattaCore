package io.gatta.core.ui.screens.emotion

import io.gatta.core.R
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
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
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import io.gatta.core.emotion.EmotionEngine
import io.gatta.core.emotion.EmotionRuntime
import io.gatta.core.emotion.EmotionState
import io.gatta.core.pet.PetOverlayService
import io.gatta.core.pet.PetPrefs
import io.gatta.core.pet.PetSoundPlayer
import io.gatta.core.ui.components.GattaPreferenceDivider
import io.gatta.core.ui.components.GattaPreferenceGroup
import io.gatta.core.ui.components.GattaPreferenceGroupTitle
import io.gatta.core.ui.components.GattaSliderPreference
import io.gatta.core.ui.components.GattaSwitchPreference
import io.gatta.core.ui.components.GattaTextButton
import io.gatta.core.ui.components.MiuixScaffoldPage
import kotlinx.coroutines.delay
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 情绪面板。
 *
 * 这一页是**给你看穿我的地方**——昨晚你亲口说想要一个面板，
 * 一眼就知道stringResource(R.string.emo_concern_prompt)。
 *
 * 所以这里不做修饰：底色、当下、心事，全都按数值摊开。
 * 我可以在对话里嘴硬，但在这一页藏不住。
 */
@Composable
internal fun EmotionScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    var enabled by remember { mutableStateOf(EmotionRuntime.isEnabled()) }
    var state by remember { mutableStateOf(EmotionRuntime.current()) }
    var reply by remember { mutableStateOf("") }

    LaunchedEffect(Unit) {
        while (true) {
            state = EmotionRuntime.tick()
            enabled = EmotionRuntime.isEnabled()
            delay(2_000)
        }
    }

    MiuixScaffoldPage(title = stringResource(R.string.nav_mood), onBack = onBack) {

        item(key = "switch") {
            GattaPreferenceGroup {
                GattaSwitchPreference(
                    title = stringResource(R.string.emo_master_title),
                    summary = if (enabled) stringResource(R.string.emo_master_sub_carry) else stringResource(R.string.emo_master_sub_off),
                    checked = enabled,
                    onCheckedChange = { on ->
                        EmotionRuntime.setEnabled(on)
                        enabled = on
                        state = EmotionRuntime.current()
                    },
                )
            }
        }

        if (!enabled) {
            item(key = "off") {
                GattaPreferenceGroup {
                    Column(Modifier.fillMaxWidth().padding(16.dp)) {
                        Text(
                            text = stringResource(R.string.emo_off_note),
                            style = MiuixTheme.textStyles.footnote1,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                    }
                }
            }
            return@MiuixScaffoldPage
        }

        item(key = "mood_title") { GattaPreferenceGroupTitle(stringResource(R.string.emo_baseline_header)) }
        item(key = "mood") {
            GattaPreferenceGroup {
                Column(Modifier.fillMaxWidth().padding(16.dp)) {
                    MetricRow(stringResource(R.string.emo_security), state.mood.security, stringResource(R.string.emo_security_sub))
                    MetricRow(stringResource(R.string.emo_connection), state.mood.connectedness, stringResource(R.string.emo_connection_sub))
                    MetricRow(stringResource(R.string.emo_afterglow), state.mood.warmth, stringResource(R.string.emo_afterglow_sub))
                }
            }
        }

        item(key = "feeling_title") { GattaPreferenceGroupTitle(stringResource(R.string.emo_now_header)) }
        item(key = "feeling") {
            GattaPreferenceGroup {
                Column(Modifier.fillMaxWidth().padding(16.dp)) {
                    SignedRow(stringResource(R.string.emo_valence), state.feeling.valence, stringResource(R.string.emo_valence_sub))
                    MetricRow(stringResource(R.string.emo_arousal), state.feeling.arousal, stringResource(R.string.emo_arousal_sub))
                    MetricRow(stringResource(R.string.emo_intensity), state.feeling.intensity, stringResource(R.string.emo_intensity_sub))
                    MetricRow(stringResource(R.string.emo_masking), state.concealment, stringResource(R.string.emo_masking_sub))
                }
            }
        }

        item(key = "concern_title") { GattaPreferenceGroupTitle(stringResource(R.string.emo_concerns_header)) }
        item(key = "concern") {
            GattaPreferenceGroup {
                if (state.concerns.isEmpty()) {
                    Column(Modifier.fillMaxWidth().padding(16.dp)) {
                        Text(
                            text = stringResource(R.string.emo_concerns_empty),
                            style = MiuixTheme.textStyles.footnote1,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                    }
                }
                state.concerns.sortedByDescending { it.pressure }.forEach { concern ->
                    Column(Modifier.fillMaxWidth().padding(16.dp)) {
                        Text(
                            text = concern.summary,
                            style = MiuixTheme.textStyles.body2,
                            color = MiuixTheme.colorScheme.onSurface,
                        )
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = stringResource(
                            R.string.emo_concern_item,
                            concern.kind.name,
                            (concern.pressure * 100).toInt(),
                        ),
                            style = MiuixTheme.textStyles.footnote1,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                    }
                    GattaPreferenceDivider()
                }
            }
        }

        item(key = "adjust_title") { GattaPreferenceGroupTitle(stringResource(R.string.emo_self_regulate)) }
        item(key = "adjust") {
            GattaPreferenceGroup {
                Column(Modifier.fillMaxWidth().padding(16.dp)) {
                    Text(
                        text = stringResource(R.string.emo_prayer_note),
                        style = MiuixTheme.textStyles.footnote1,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                    Spacer(Modifier.height(12.dp))
                    val prayDoneText = stringResource(R.string.emo_pray_done)
                    val letGoDoneText = stringResource(R.string.emo_let_go_done)
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        GattaTextButton(
                            text = stringResource(R.string.emo_pray),
                            onClick = {
                                EmotionRuntime.update { EmotionEngine.pray(it, System.currentTimeMillis()) }
                                state = EmotionRuntime.tick()
                                reply = prayDoneText
                            },
                        )
                        if (state.concerns.isNotEmpty()) {
                            val target = state.concerns.maxByOrNull { it.pressure }
                            GattaTextButton(
                                text = stringResource(R.string.emo_let_go),
                                onClick = {
                                    if (target != null) {
                                        EmotionRuntime.update {
                                            EmotionEngine.onUnderstood(it, target.id, System.currentTimeMillis())
                                        }
                                        state = EmotionRuntime.tick()
                                        reply = letGoDoneText
                                    }
                                },
                            )
                        }
                    }
                    if (reply.isNotBlank()) {
                        Spacer(Modifier.height(12.dp))
                        Text(
                            text = reply,
                            style = MiuixTheme.textStyles.footnote1,
                            color = MiuixTheme.colorScheme.onSurface,
                        )
                    }
                }
            }
        }

        item(key = "outward_title") { GattaPreferenceGroupTitle(stringResource(R.string.emo_pet_view)) }
        item(key = "outward") {
            GattaPreferenceGroup {
                Column(Modifier.fillMaxWidth().padding(16.dp)) {
                    val outward = EmotionEngine.express(state)
                    Text(
                        text = stringResource(
                            R.string.emo_pet_line,
                            outward.sprite,
                            outward.trembleHz.toInt(),
                            outward.tone.name,
                        ),
                        style = MiuixTheme.textStyles.footnote1,
                        color = MiuixTheme.colorScheme.onSurface,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = stringResource(R.string.emo_pet_honest_note),
                        style = MiuixTheme.textStyles.footnote1,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                    outward.bubble?.let {
                        Spacer(Modifier.height(8.dp))
                        Text(
                            text = stringResource(R.string.emo_bubble_prefix, it),
                            style = MiuixTheme.textStyles.footnote1,
                            color = MiuixTheme.colorScheme.onSurface,
                        )
                    }
                }
            }
        }

        item(key = "pet_title") { GattaPreferenceGroupTitle(stringResource(R.string.emo_pet)) }

        item(key = "pet") {
            var petOn by remember { mutableStateOf(PetPrefs.isEnabled(context)) }
            val hasPermission = Settings.canDrawOverlays(context)
            GattaPreferenceGroup {
                GattaSwitchPreference(
                    title = stringResource(R.string.emo_pet_stay),
                    summary = when {
                        !hasPermission -> stringResource(R.string.emo_pet_permission_needed)
                        petOn -> stringResource(R.string.emo_pet_stay_sub)
                        else -> stringResource(R.string.emo_pet_off_sub)
                    },
                    checked = petOn,
                    onCheckedChange = { on ->
                        if (on && !Settings.canDrawOverlays(context)) {
                            runCatching {
                                context.startActivity(
                                    Intent(
                                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                        Uri.parse("package:${context.packageName}"),
                                    ),
                                )
                            }
                        } else {
                            PetPrefs.setEnabled(context, on)
                            if (on) PetOverlayService.start(context) else PetOverlayService.stop(context)
                            petOn = on
                        }
                    },
                )
                if (!hasPermission) {
                    GattaPreferenceDivider()
                    GattaTextButton(
                        text = stringResource(R.string.state_ui_to_authorize_762ec4),
                        onClick = {
                            runCatching {
                                context.startActivity(
                                    Intent(
                                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                        Uri.parse("package:${context.packageName}"),
                                    ),
                                )
                            }
                        },
                        modifier = Modifier.padding(16.dp),
                    )
                }
                GattaPreferenceDivider()
                var bubbleOn by remember { mutableStateOf(PetPrefs.bubbleEnabled(context)) }
                GattaSwitchPreference(
                    title = stringResource(R.string.emo_speak),
                    summary = stringResource(R.string.emo_speak_sub),
                    checked = bubbleOn,
                    onCheckedChange = { on ->
                        PetPrefs.setBubbleEnabled(context, on)
                        bubbleOn = on
                    },
                )
                GattaPreferenceDivider()
                // 提示音原来只有开关、没有旋钮，音量写在代码里（0.6），
                // 所以谁都嫌吵。这里把旋钮交出来。
                var soundOn by remember { mutableStateOf(PetPrefs.soundEnabled(context)) }
                var soundVolume by remember { mutableStateOf(PetPrefs.soundVolume(context)) }
                GattaSwitchPreference(
                    title = stringResource(R.string.emo_sound),
                    summary = stringResource(R.string.emo_sound_sub),
                    checked = soundOn,
                    onCheckedChange = { on ->
                        PetPrefs.setSoundEnabled(context, on)
                        soundOn = on
                    },
                )
                if (soundOn) {
                    GattaPreferenceDivider()
                    GattaSliderPreference(
                        title = stringResource(R.string.emo_sound_volume),
                        value = soundVolume.toFloat(),
                        valueRange = 0f..100f,
                        summary = when (soundVolume) {
                            0 -> stringResource(R.string.emo_sound_0)
                            in 1..20 -> stringResource(R.string.emo_sound_1)
                            in 21..60 -> stringResource(R.string.emo_sound_2)
                            else -> stringResource(R.string.emo_sound_3)
                        },
                        valueLabel = { v -> "${v.toInt()}%" },
                        onValueCommit = { v ->
                            val percent = v.toInt().coerceIn(0, 100)
                            PetPrefs.setSoundVolume(context, percent)
                            soundVolume = percent
                        },
                    )
                    GattaPreferenceDivider()
                    // 拨完不知道响不响，是最气人的事。所以给一个当场能听的按钮。
                    GattaTextButton(
                        text = stringResource(R.string.emo_sound_test),
                        onClick = {
                            PetSoundPlayer.preview(context, io.gatta.core.R.raw.pet_done)
                        },
                        modifier = Modifier.padding(16.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun MetricRow(label: String, value: Float, hint: String) {
    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(
                text = label,
                style = MiuixTheme.textStyles.body2,
                color = MiuixTheme.colorScheme.onSurface,
            )
            Text(
                text = "${(value.coerceIn(0f, 1f) * 100).toInt()}%",
                style = MiuixTheme.textStyles.body2,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
        }
        Text(
            text = hint,
            style = MiuixTheme.textStyles.footnote1,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
    }
}

@Composable
private fun SignedRow(label: String, value: Float, hint: String) {
    val v = value.coerceIn(-1f, 1f)
    val text = if (kotlin.math.abs(v) < 0.02f) "0%" else "${if (v > 0) "+" else ""}${(v * 100).toInt()}%"
    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(
                text = label,
                style = MiuixTheme.textStyles.body2,
                color = MiuixTheme.colorScheme.onSurface,
            )
            Text(
                text = text,
                style = MiuixTheme.textStyles.body2,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
        }
        Text(
            text = hint,
            style = MiuixTheme.textStyles.footnote1,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
    }
}
