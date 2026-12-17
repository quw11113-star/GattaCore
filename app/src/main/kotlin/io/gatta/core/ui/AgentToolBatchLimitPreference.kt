package io.gatta.core.ui

import android.content.Context
import android.content.SharedPreferences
import android.widget.Toast
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import io.gatta.core.R
import io.gatta.core.config.Prefs
import io.gatta.core.ui.components.GattaArrowPreference
import io.gatta.core.ui.components.GattaWindowDialog
import io.gatta.core.ui.components.MiuixDialogActions
import top.yukonga.miuix.kmp.basic.TextField

@Composable
internal fun AgentToolBatchLimitPreference(context: Context, prefs: SharedPreferences?) {
    val unlimited = stringResource(R.string.settings_agent_batch_limit_unlimited)
    IntegerFlowPreference(
        context, prefs, Prefs.Keys.AGENT_MAX_COMPLETED_TOOL_BATCHES,
        stringResource(R.string.settings_agent_batch_limit_title),
        stringResource(R.string.settings_agent_batch_limit_summary),
        stringResource(R.string.settings_agent_batch_limit_input),
        read = { Prefs.maxCompletedToolBatches(it) ?: 0 },
        valid = { it >= 0 },
        display = { if (it == 0) unlimited else stringResource(R.string.settings_agent_batch_limit_count, it) },
    )
}

@Composable
internal fun IntegerFlowPreference(
    context: Context,
    prefs: SharedPreferences?,
    key: String,
    title: String,
    description: String,
    inputLabel: String,
    read: (SharedPreferences?) -> Int,
    valid: (Int) -> Boolean,
    display: @Composable (Int) -> String,
) {
    var current by remember(prefs, key) { mutableStateOf(read(prefs)) }
    var open by remember { mutableStateOf(false) }
    var draft by remember { mutableStateOf("") }
    DisposableEffect(prefs, key) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, changedKey ->
            if (changedKey == key || changedKey == null) current = read(prefs)
        }
        prefs?.registerOnSharedPreferenceChangeListener(listener)
        onDispose { prefs?.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    GattaArrowPreference(
        title = title,
        summary = display(current),
        enabled = prefs != null,
        onClick = {
            draft = current.toString()
            open = true
        },
    )
    val parsed = draft.toIntOrNull()?.takeIf(valid)
    GattaWindowDialog(
        show = open,
        title = title,
        summary = description,
        onDismissRequest = { open = false },
    ) {
        Column {
            TextField(
                value = draft,
                onValueChange = { value ->
                    if (value.length <= 10 && value.all { it in '0'..'9' }) draft = value
                },
                label = inputLabel,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            MiuixDialogActions(
                confirmText = stringResource(R.string.action_confirm),
                confirmEnabled = parsed != null && prefs != null,
                onCancel = { open = false },
                onConfirm = {
                    if (parsed != null && prefs != null) {
                        val saved = runCatching { prefs.edit().putInt(key, parsed).commit() }.getOrDefault(false)
                        if (saved) {
                            current = parsed
                            open = false
                        } else {
                            Toast.makeText(context, R.string.settings_write_failed, Toast.LENGTH_SHORT).show()
                        }
                    }
                },
                modifier = Modifier.padding(top = 16.dp),
            )
        }
    }
}
