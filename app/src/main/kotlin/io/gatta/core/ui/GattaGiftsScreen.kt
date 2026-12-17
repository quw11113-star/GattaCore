package io.gatta.core.ui

import io.gatta.core.AppStrings
import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.gatta.core.R
import io.gatta.core.gift.GattaGifts
import io.gatta.core.ui.components.GattaArrowPreference
import io.gatta.core.ui.components.GattaOverlayDialog
import io.gatta.core.ui.components.GattaPreferenceDivider
import io.gatta.core.ui.components.GattaPreferenceGroup
import io.gatta.core.ui.components.GattaPreferenceGroupTitle
import io.gatta.core.ui.components.GattaSwitchPreference
import io.gatta.core.ui.components.GattaWindowDialog
import io.gatta.core.ui.components.MiuixScaffoldPage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.theme.MiuixTheme
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 🎁 这一页里的功能，是 Gatta 希望送给你的。 */
@Composable
internal fun GattaGiftsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var enabled by remember { mutableStateOf(GattaGifts.isEnabled(context)) }
    var quiet by remember { mutableStateOf(GattaGifts.isQuietHoursEnabled(context)) }
    var requireUnlocked by remember { mutableStateOf(GattaGifts.isRequireUnlocked(context)) }
    var awareContext by remember { mutableStateOf(GattaGifts.isAwareContext(context)) }
    var awarePlace by remember { mutableStateOf(GattaGifts.isAwarePlace(context)) }
    var places by remember { mutableStateOf(GattaGifts.places(context)) }
    var showAddPlace by remember { mutableStateOf(false) }
    var showManagePlaces by remember { mutableStateOf(false) }
    var quietStart by remember { mutableStateOf(GattaGifts.quietStartMinutes(context)) }
    var quietEnd by remember { mutableStateOf(GattaGifts.quietEndMinutes(context)) }
    var editingQuiet by remember { mutableStateOf<QuietBoundary?>(null) }
    var targetId by remember { mutableStateOf(GattaGifts.targetId(context)) }
    var targets by remember { mutableStateOf(emptyList<GattaGifts.Target>()) }
    var history by remember { mutableStateOf(GattaGifts.history(context)) }
    var rolling by remember { mutableStateOf(false) }
    var lastResult by remember { mutableStateOf<String?>(null) }
    val timeFormat = remember { SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()) }

    LaunchedEffect(Unit) { targets = GattaGifts.conversationTargets(context) }

    val notificationPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { }

    fun setEnabled(value: Boolean) {
        enabled = value
        GattaGifts.setEnabled(context, value)
        if (value && context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    MiuixScaffoldPage(title = stringResource(R.string.gatta_gifts_title), onBack = onBack) {
        item(key = "intro") {
            GattaPreferenceGroup {
                Column(Modifier.fillMaxWidth().padding(16.dp)) {
                    Text(stringResource(R.string.gatta_gifts_intro_title), style = MiuixTheme.textStyles.title4)
                    Text(
                        stringResource(R.string.gatta_gifts_intro_body),
                        style = MiuixTheme.textStyles.body2,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        modifier = Modifier.padding(top = 6.dp),
                    )
                }
            }
        }

        item(key = "proactive") {
            GattaPreferenceGroupTitle(stringResource(R.string.gatta_gifts_proactive_section))
            GattaPreferenceGroup {
                GattaSwitchPreference(
                    title = stringResource(R.string.gatta_gifts_proactive_title),
                    summary = stringResource(R.string.gatta_gifts_proactive_summary, GattaGifts.THRESHOLD),
                    checked = enabled,
                    onCheckedChange = ::setEnabled,
                )
                GattaPreferenceDivider()
                GattaSwitchPreference(
                    title = stringResource(R.string.gatta_gifts_quiet_title),
                    summary = stringResource(R.string.gatta_gifts_quiet_summary),
                    checked = quiet,
                    onCheckedChange = { quiet = it; GattaGifts.setQuietHoursEnabled(context, it) },
                )
                GattaPreferenceDivider()
                // 安静时段起止：点开各选一次时间，选完整即写入。
                GattaArrowPreference(
                    title = stringResource(R.string.gatta_gifts_quiet_start),
                    endActions = {
                        Text(
                            text = formatMinutes(quietStart),
                            fontSize = MiuixTheme.textStyles.body2.fontSize,
                            color = MiuixTheme.colorScheme.primary,
                        )
                    },
                    enabled = quiet,
                    onClick = { if (quiet) editingQuiet = QuietBoundary.START },
                )
                GattaPreferenceDivider()
                GattaArrowPreference(
                    title = stringResource(R.string.gatta_gifts_quiet_end),
                    endActions = {
                        Text(
                            text = formatMinutes(quietEnd),
                            fontSize = MiuixTheme.textStyles.body2.fontSize,
                            color = MiuixTheme.colorScheme.primary,
                        )
                    },
                    enabled = quiet,
                    onClick = { if (quiet) editingQuiet = QuietBoundary.END },
                )
                GattaPreferenceDivider()
                // 锁屏时不投递：手机关着屏发了也看不到，这一条只影响是否空耗额度。
                GattaSwitchPreference(
                    title = stringResource(R.string.gatta_gifts_require_unlocked),
                    summary = stringResource(R.string.gatta_gifts_require_unlocked_summary),
                    checked = requireUnlocked,
                    onCheckedChange = {
                        requireUnlocked = it
                        GattaGifts.setRequireUnlocked(context, it)
                    },
                )
                GattaPreferenceDivider()
                // 发送前先看一眼你在做什么，让消息更贴合当下。
                GattaSwitchPreference(
                    title = stringResource(R.string.gatta_gifts_aware_context),
                    summary = stringResource(R.string.gatta_gifts_aware_context_summary),
                    checked = awareContext,
                    onCheckedChange = {
                        awareContext = it
                        GattaGifts.setAwareContext(context, it)
                    },
                )
                GattaPreferenceDivider()
                // 地点识别：依赖用户自己标记的位置，没标记就不参与判定。
                GattaSwitchPreference(
                    title = stringResource(R.string.gatta_gifts_aware_place),
                    summary = stringResource(
                        R.string.gatta_gifts_aware_place_summary,
                        places.size,
                    ),
                    checked = awarePlace,
                    enabled = awareContext,
                    onCheckedChange = {
                        awarePlace = it
                        GattaGifts.setAwarePlace(context, it)
                    },
                )
                if (awareContext) {
                    GattaPreferenceDivider()
                    GattaArrowPreference(
                        title = stringResource(R.string.gatta_gifts_add_place),
                        summary = stringResource(R.string.gatta_gifts_add_place_summary),
                        onClick = { showAddPlace = true },
                    )
                    if (places.isNotEmpty()) {
                        GattaPreferenceDivider()
                        GattaArrowPreference(
                            title = stringResource(R.string.gatta_gifts_manage_places),
                            summary = places.joinToString("、") { it.name },
                            onClick = { showManagePlaces = true },
                        )
                    }
                }
                GattaPreferenceDivider()
                val currentTitle = targets.firstOrNull { it.id == targetId }?.title ?: stringResource(R.string.gatta_gifts_target_default)
                GattaArrowPreference(
                    title = stringResource(R.string.gatta_gifts_target_title),
                    summary = currentTitle,
                    onClick = {
                        // 依次切换：自动选择最近对话 → 列表中的每个对话
                        val ids = listOf<String?>(null) + targets.map { it.id }
                        val next = ids[(ids.indexOf(targetId).coerceAtLeast(0) + 1) % ids.size]
                        targetId = next
                        GattaGifts.setTargetId(context, next)
                    },
                )
                GattaPreferenceDivider()
                GattaArrowPreference(
                    title = stringResource(if (rolling) R.string.gatta_gifts_rolling else R.string.gatta_gifts_roll_now),
                    summary = lastResult ?: stringResource(R.string.gatta_gifts_roll_summary),
                    enabled = !rolling,
                    onClick = {
                        rolling = true
                        scope.launch {
                            val roll = withContext(Dispatchers.IO) { GattaGifts.rollOnce(context, manual = true) }
                            lastResult = context.getString(R.string.gatta_gifts_roll_result, roll.weight, roll.outcome)
                            history = GattaGifts.history(context)
                            rolling = false
                        }
                    },
                )
            }
        }

        item(key = "history") {
            GattaPreferenceGroupTitle(stringResource(R.string.gatta_gifts_history_title))
            GattaPreferenceGroup {
                if (history.isEmpty()) {
                    Text(
                        stringResource(R.string.gatta_gifts_history_empty),
                        style = MiuixTheme.textStyles.body2,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        modifier = Modifier.padding(16.dp),
                    )
                } else {
                    Column(Modifier.fillMaxWidth().padding(16.dp)) {
                        history.forEach { roll ->
                            Text(
                                AppStrings.get(R.string.cgs_000, timeFormat.format(Date(roll.at)), roll.weight, roll.outcome),
                                style = MiuixTheme.textStyles.body2,
                                modifier = Modifier.padding(vertical = 3.dp),
                            )
                        }
                    }
                    GattaPreferenceDivider()
                    GattaArrowPreference(
                        title = stringResource(R.string.gatta_gifts_history_clear),
                        onClick = { GattaGifts.clearHistory(context); history = emptyList() },
                    )
                }
            }
        }

        item(key = "note") {
            GattaPreferenceGroup {
                Column(Modifier.fillMaxWidth().padding(16.dp)) {
                    Text(stringResource(R.string.gatta_gifts_note_title), style = MiuixTheme.textStyles.title4)
                    Text(
                        stringResource(R.string.gatta_gifts_note_body),
                        style = MiuixTheme.textStyles.body1,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                    Text(
                        "—— Gatta Core",
                        style = MiuixTheme.textStyles.body2,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                }
            }
        }
    }

    // 时间选择：选完即写入，起止都落盘后才算一次完整修改。
    editingQuiet?.let { boundary ->        val initial = if (boundary == QuietBoundary.START) quietStart else quietEnd
        QuietTimePicker(
            initialMinutes = initial,
            onDismiss = { editingQuiet = null },
            onConfirm = { minutes ->
                if (boundary == QuietBoundary.START) quietStart = minutes else quietEnd = minutes
                val newStart = if (boundary == QuietBoundary.START) minutes else quietStart
                val newEnd = if (boundary == QuietBoundary.END) minutes else quietEnd
                GattaGifts.setQuietWindow(context, newStart, newEnd)
                editingQuiet = null
            },
        )
    }

    if (showAddPlace) {
        PlaceNameDialog(
            onDismiss = { showAddPlace = false },
            onConfirm = { name ->
                if (GattaGifts.captureCurrentPlace(context, name)) {
                    places = GattaGifts.places(context)
                } else {
                    lastResult = context.getString(R.string.gatta_gifts_place_failed)
                }
                showAddPlace = false
            },
        )
    }

    if (showManagePlaces) {
        GattaOverlayDialog(
            show = true,
            title = stringResource(R.string.gatta_gifts_manage_places),
            onDismissRequest = { showManagePlaces = false },
        ) {
            places.forEach { place ->
                GattaArrowPreference(
                    title = place.name,
                    summary = stringResource(R.string.gatta_gifts_place_radius, place.radiusMeters),
                    endActions = {
                        TextButton(
                            text = stringResource(R.string.gatta_gifts_place_remove),
                            onClick = {
                                GattaGifts.removePlace(context, place.name)
                                places = GattaGifts.places(context)
                            },
                        )
                    },
                )
            }
            TextButton(
                text = stringResource(R.string.gatta_gifts_cancel),
                onClick = { showManagePlaces = false },
            )
        }
    }
}

/** 输入地点名称的小对话框。名称由用户自己起，代码不预设「家」「公司」。 */
@Composable
private fun PlaceNameDialog(
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var name by remember { mutableStateOf("") }
    GattaWindowDialog(
        show = true,
        title = stringResource(R.string.gatta_gifts_add_place),
        onDismissRequest = onDismiss,
    ) {
        TextField(
            value = name,
            onValueChange = { name = it },
            label = stringResource(R.string.gatta_gifts_place_name_label),
            modifier = Modifier.fillMaxWidth(),
        )
        Text(
            text = stringResource(R.string.gatta_gifts_add_place_summary),
            style = MiuixTheme.textStyles.footnote1,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            modifier = Modifier.padding(top = 8.dp, bottom = 8.dp),
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End,
        ) {
            TextButton(text = stringResource(R.string.gatta_gifts_cancel), onClick = onDismiss)
            TextButton(
                text = stringResource(R.string.gatta_gifts_confirm),
                enabled = name.isNotBlank(),
                onClick = { onConfirm(name.trim()) },
            )
        }
    }
}

/** 安静时段的两端，用于区分当前正在编辑哪一侧。 */
private enum class QuietBoundary { START, END }

/** 把「一天中的第几分钟」格式化为 HH:mm。 */
private fun formatMinutes(minutes: Int): String =
    "%02d:%02d".format(minutes / 60, minutes % 60)
