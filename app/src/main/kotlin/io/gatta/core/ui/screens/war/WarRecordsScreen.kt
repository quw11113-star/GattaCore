package io.gatta.core.ui.screens.war

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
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
import io.gatta.core.gift.war.WarProfileStore
import io.gatta.core.gift.war.WarRecord
import io.gatta.core.gift.war.WarRecordStore
import io.gatta.core.gift.war.WarResult
import io.gatta.core.gift.war.WarSide
import io.gatta.core.ui.components.GattaArrowPreference
import io.gatta.core.ui.components.GattaPreferenceDivider
import io.gatta.core.ui.components.GattaPreferenceGroup
import io.gatta.core.ui.components.GattaPreferenceGroupTitle
import io.gatta.core.ui.components.MiuixScaffoldPage
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.theme.MiuixTheme
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 对局记录管理。
 *
 * 玩家不需要读这些记录——记录是给 AI 复盘用的。
 * 因此这里只提供最必要的东西：**看得见占用了多少空间，能一条条删，也能一次全清**。
 *
 * 画像（AI 对你的判断）与记录分开管理：
 * 清空记录不会顺带忘掉已经学到的打法，重置画像也不会删掉历史。
 */
@Composable
internal fun WarRecordsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    // 首帧不读盘：记录可能有几十个 JSON，同步读会拖慢进入页面甚至 ANR。
    // 初始为空，进入后用 LaunchedEffect 在 IO 线程加载。
    var records by remember { mutableStateOf(emptyList<WarRecord>()) }
    var bytes by remember { mutableStateOf(0L) }
    val timeFormat = remember { SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()) }

    /** 在 IO 线程重新读取记录与占用，结果写回 Compose 状态。 */
    suspend fun reloadAsync() {
        val loaded = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            WarRecordStore.list(context) to WarRecordStore.totalBytes(context)
        }
        records = loaded.first
        bytes = loaded.second
    }

    androidx.compose.runtime.LaunchedEffect(Unit) { reloadAsync() }

    MiuixScaffoldPage(
        title = stringResource(R.string.war_records_title),
        onBack = onBack,
    ) {
        item {
            GattaPreferenceGroupTitle(stringResource(R.string.war_records_summary))
            GattaPreferenceGroup {
                Column(Modifier.fillMaxWidth().padding(16.dp)) {
                    Text(
                        text = stringResource(R.string.war_records_count, records.size, bytes / 1024),
                        style = MiuixTheme.textStyles.body1,
                    )
                }
            }
        }

        if (records.isNotEmpty()) {
            item { GattaPreferenceGroupTitle(stringResource(R.string.war_records_list)) }
            records.forEachIndexed { index, record ->
                item(key = "war-record-$index") {
                    GattaPreferenceGroup {
                        RecordRow(
                            record = record,
                            timeText = timeFormat.format(Date(record.startedAt)),
                            onDelete = {
                                scope.launch {
                                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                        WarRecordStore.delete(context, record.id)
                                    }
                                    reloadAsync()
                                }
                            },
                        )
                    }
                }
            }
        }

        item {
            GattaPreferenceGroupTitle(stringResource(R.string.war_records_actions))
            GattaPreferenceGroup {
                GattaArrowPreference(
                    title = stringResource(R.string.war_records_clear_all),
                    summary = stringResource(R.string.war_records_clear_all_summary),
                    onClick = {
                        scope.launch {
                            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                WarRecordStore.deleteAll(context)
                            }
                            reloadAsync()
                        }
                    },
                )
                GattaPreferenceDivider()
                GattaArrowPreference(
                    title = stringResource(R.string.war_profile_reset),
                    summary = stringResource(R.string.war_profile_reset_summary),
                    onClick = {
                        scope.launch {
                            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                WarProfileStore.clear(context)
                            }
                            reloadAsync()
                        }
                    },
                )
            }
        }
    }
}

@Composable
private fun RecordRow(
    record: WarRecord,
    timeText: String,
    onDelete: () -> Unit,
) {
    val resultText = when (record.result) {
        WarResult.PLAYER_WIN -> stringResource(R.string.war_result_win)
        WarResult.GATTA_WIN -> stringResource(R.string.war_result_lose)
        WarResult.DRAW -> stringResource(R.string.war_result_draw)
        WarResult.ABANDONED -> stringResource(R.string.war_result_abandoned)
        null -> stringResource(R.string.war_records_unfinished)
    }
    // 先取出需要的文案，再拼字符串：
    // stringResource 只能在 Composable 作用域调用，buildString 内不可用。
    val detailText = record.finalSnapshot?.let { snap ->
        stringResource(R.string.war_records_detail, snap.rounds, snap.playerUnits, snap.gattaUnits)
    }
    val summary = if (detailText == null) timeText else "$timeText · $detailText"
    GattaArrowPreference(
        title = resultText,
        summary = summary,
        endActions = {
            TextButton(text = stringResource(R.string.war_records_delete), onClick = onDelete)
        },
    )
}
