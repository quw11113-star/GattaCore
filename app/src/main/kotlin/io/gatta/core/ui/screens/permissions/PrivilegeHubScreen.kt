package io.gatta.core.ui.screens.permissions

import io.gatta.core.AppStrings
import io.gatta.core.R
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.gatta.core.agent.device.BoundedRootCommandExecutor
import io.gatta.core.agent.privilege.OpportunityScanner
import io.gatta.core.agent.privilege.PersistPartitionTools
import io.gatta.core.agent.privilege.PrivilegeProfileStore
import io.gatta.core.agent.privilege.vulndb.VulnDb
import io.gatta.core.agent.privilege.vulndb.VulnFetcher
import io.gatta.core.agent.privilege.PrivilegeTier
import io.gatta.core.agent.privilege.escalation.EscalationChannel
import io.gatta.core.agent.privilege.escalation.EscalationLedger
import io.gatta.core.agent.privilege.escalation.EscalationSource
import io.gatta.core.agent.privilege.vulndb.VulnAttemptRunner
import io.gatta.core.core.AndroidAgentLogger
import io.gatta.core.ui.components.GattaArrowPreference
import io.gatta.core.ui.components.GattaChoiceChip
import io.gatta.core.ui.components.GattaPreference
import io.gatta.core.ui.components.GattaPreferenceDivider
import io.gatta.core.ui.components.GattaPreferenceGroup
import io.gatta.core.ui.components.GattaPreferenceGroupTitle
import io.gatta.core.ui.components.GattaTextButton
import io.gatta.core.ui.components.GattaSwitch
import io.gatta.core.ui.components.MiuixScaffoldPage
import io.gatta.core.ui.components.PrivilegeChannelCard
import io.gatta.core.ui.components.PrivilegeGapsCard
import io.gatta.core.ui.components.PrivilegeTierCard
import io.gatta.core.ui.components.StatusSuccess
import io.gatta.core.ui.components.StatusWarning
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 权限中枢：侦查 → 提权路径 → 漏洞匹配 → 手动操作 → 漏洞库管理，一页串起来。
 *
 * 数据流只有一条：侦查产出 [OpportunityScanner.ReconReport]，
 * 提权路径评估与漏洞匹配都消费同一份报告；漏洞库的三层（builtin/fetched/manual）
 * 由 [VulnDb] 合并，manual 层的写入口就在本页底部表单。
 *
 * 纪律沿自 [PrivilegeProfileStore] 与 [OpportunityScanner]：
 * - 侦查（含 su 实测）只能由用户点击触发，可能弹 Magisk 授权窗；
 * - 所有耗时动作放 Dispatchers.IO，busyKey 统一禁用页面控件；
 * - 破坏性动作（写分区、SELinux 切换、删条目）armedKey 二次确认。
 */

private enum class NoticeTone { INFO, SUCCESS, WARNING, ERROR }

private data class Notice(val text: String, val tone: NoticeTone)

private enum class MatchFilter(val label: String) {
    HITS(AppStrings.get(R.string.phs2_000)),
    ALL(AppStrings.get(R.string.phs2_001)),
    NO_MATCH(AppStrings.get(R.string.phs2_002)),
}

/** 手动条目表单的状态盒：字段太多，收进一个类传一个参数。 */
private class ManualFormState {
    var id by mutableStateOf("")
    var title by mutableStateOf("")
    var severity by mutableStateOf("high")
    var type by mutableStateOf("kernel_escalation")
    var prerequisites by mutableStateOf("")
    var description by mutableStateOf("")
    var exploitHint by mutableStateOf("")
    var references by mutableStateOf("")
    var notes by mutableStateOf("")
    var manufacturers by mutableStateOf("")
    var socPlatforms by mutableStateOf("")
    var sdkMin by mutableStateOf("")
    var sdkMax by mutableStateOf("")
    var patchBefore by mutableStateOf("")
    var requiresRoot by mutableStateOf(false)
    var requiresBootloaderUnlocked by mutableStateOf(false)
    var confirmedWorking by mutableStateOf(false)

    fun reset() {
        id = ""; title = ""; severity = "high"; type = "kernel_escalation"
        prerequisites = ""; description = ""; exploitHint = ""; references = ""; notes = ""
        manufacturers = ""; socPlatforms = ""; sdkMin = ""; sdkMax = ""; patchBefore = ""
        requiresRoot = false; requiresBootloaderUnlocked = false; confirmedWorking = false
    }
}

@Composable
internal fun PrivilegeHubScreen(
    onBack: () -> Unit,
    /**
     * 「让 AI 尝试」的出口。
     *
     * 中枢页不自己跑利用流程：真正的推理由模型带着工具做，用户能在聊天里看见每一步，
     * 也能中途叫停。这里只负责把条目详情拼成一段开场白交出去。
     */
    onAskAi: (String) -> Unit = {},
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val executor = remember { BoundedRootCommandExecutor(AndroidAgentLogger) }
    DisposableEffect(Unit) { onDispose { executor.close() } }
    val scanner = remember(executor) {
        OpportunityScanner(context) { cmd, timeout, max -> executor.execute(cmd, timeout, max) }
    }
    val partitionTools = remember(executor) {
        PersistPartitionTools { cmd, timeout, max -> executor.execute(cmd, timeout, max) }
    }

    // 权限画像：直接吃 PrivilegeProfileStore 的进程级缓存，探测与工具档位同步。
    val profile = PrivilegeProfileStore.state.collectAsState().value
    val checking = PrivilegeProfileStore.checking.collectAsState().value
    val stale = remember(profile) { !PrivilegeProfileStore.isFresh() }
    val cardState = remember(profile, checking, stale) {
        PrivilegeCardMapper.map(profile, checking, stale)
    }

    var busyKey by remember { mutableStateOf<String?>(null) }
    var armedKey by remember { mutableStateOf<String?>(null) }
    var notice by remember { mutableStateOf<Notice?>(null) }

    var report by remember { mutableStateOf<OpportunityScanner.ReconReport?>(null) }
    val opportunities = remember(report) { report?.let { scanner.evaluate(it) } ?: emptyList() }

    var vulnRev by remember { mutableStateOf(0) }
    val counts = remember(vulnRev) { VulnDb.counts(context) }
    val manualEntries = remember(vulnRev) { VulnDb.all(context).filter { it.source == "manual" } }
    var matchFilter by remember { mutableStateOf(MatchFilter.HITS) }
    var expanded by remember { mutableStateOf<Set<String>>(emptySet()) }
    val matches = remember(report, vulnRev) {
        report?.let { r -> VulnDb.matchAll(context, r) } ?: emptyList()
    }

    /*
     * 尝试会话与提权台账。
     *
     * 这两块在聊天里也会被工具写入，所以每次进页面、每次动作完都重读一次盘，
     * 不做跨页缓存——读到旧状态比多读一次文件糟得多。
     */
    val attemptRunner = remember(executor) {
        VulnAttemptRunner(context) { cmd, timeout, max -> executor.execute(cmd, timeout, max) }
    }
    var hubRev by remember { mutableStateOf(0) }
    val attempts = remember(hubRev) { attemptRunner.summaries(5) }
    val channels = remember(hubRev) { EscalationLedger.channels(context) }

    fun askAiFor(match: VulnDb.VulnMatch) {
        val entry = match.entry
        val prompt = buildString {
            append(AppStrings.get(R.string.phs2_003))
            append("\n\nid：").append(entry.id)
            append(AppStrings.get(R.string.phs2_004)).append(entry.title)
            append(AppStrings.get(R.string.phs2_005)).append(entry.severity)
            append(AppStrings.get(R.string.phs2_006)).append(match.level.name.lowercase(Locale.US))
            append(AppStrings.get(R.string.phs2_007)).append(entry.source)
            append(AppStrings.get(R.string.phs2_008)).append(entry.prerequisites.ifBlank { AppStrings.get(R.string.phs2_009) })
            append(AppStrings.get(R.string.phs2_010)).append(entry.exploitHint.ifBlank { AppStrings.get(R.string.phs2_011) })
            if (match.reasons.isNotEmpty()) {
                append(AppStrings.get(R.string.phs2_012))
                match.reasons.forEach { append("\n  - ").append(it) }
            }
            append(AppStrings.get(R.string.phs2_013))
            append(AppStrings.get(R.string.phs2_014))
            append(AppStrings.get(R.string.phs2_015))
            append(AppStrings.get(R.string.phs2_016))
            append(AppStrings.get(R.string.phs2_017))
        }
        onAskAi(prompt)
    }

    fun verifyChannel(channelId: String) {
        val key = "esc-verify-$channelId"
        busyKey = key
        scope.launch {
            val raw = withContext(Dispatchers.IO) {
                runCatching {
                    EscalationLedger.execute(
                        context,
                        EscalationLedger.VERIFY,
                        JSONObject().put("channel_id", channelId),
                    ) { cmd, timeout, max -> executor.execute(cmd, timeout, max) }
                }.getOrNull()
            }
            val json = raw?.let { runCatching { JSONObject(it) }.getOrNull() }
            notice = when {
                json == null -> Notice(AppStrings.get(R.string.phs2_018), NoticeTone.ERROR)
                json.optBoolean("ok") ->
                    Notice(AppStrings.get(R.string.phs2_019), NoticeTone.SUCCESS)
                else -> Notice(
                    AppStrings.get(R.string.phs2_020),
                    NoticeTone.WARNING,
                )
            }
            hubRev++
            busyKey = null
        }
    }

    fun renewChannel(channelId: String) {
        val key = "esc-renew-$channelId"
        busyKey = key
        scope.launch {
            val raw = withContext(Dispatchers.IO) {
                runCatching {
                    EscalationLedger.execute(
                        context,
                        EscalationLedger.RENEW,
                        JSONObject().put("channel_id", channelId),
                    ) { cmd, timeout, max -> executor.execute(cmd, timeout, max) }
                }.getOrNull()
            }
            val json = raw?.let { runCatching { JSONObject(it) }.getOrNull() }
            notice = when {
                json == null -> Notice(AppStrings.get(R.string.phs2_021), NoticeTone.ERROR)
                json.optBoolean("ok") -> Notice(AppStrings.get(R.string.phs2_022, channelId), NoticeTone.SUCCESS)
                json.optString("code") == "NO_REARM_COMMAND" ->
                    Notice(AppStrings.get(R.string.phs2_023), NoticeTone.WARNING)
                else -> Notice(
                    AppStrings.get(R.string.phs2_024),
                    NoticeTone.ERROR,
                )
            }
            hubRev++
            busyKey = null
        }
    }

    fun releaseChannel(channelId: String) {
        val key = "esc-rel-$channelId"
        if (armedKey != key) {
            armedKey = key
            notice = Notice(AppStrings.get(R.string.phs2_025, channelId), NoticeTone.WARNING)
            return
        }
        armedKey = null
        busyKey = key
        scope.launch {
            val raw = withContext(Dispatchers.IO) {
                runCatching {
                    EscalationLedger.execute(
                        context,
                        EscalationLedger.RELEASE,
                        JSONObject().put("channel_id", channelId),
                    ) { cmd, timeout, max -> executor.execute(cmd, timeout, max) }
                }.getOrNull()
            }
            val json = raw?.let { runCatching { JSONObject(it) }.getOrNull() }
            notice = when {
                json == null -> Notice(AppStrings.get(R.string.phs2_026), NoticeTone.ERROR)
                json.optBoolean("ok") -> Notice(AppStrings.get(R.string.phs2_027, channelId), NoticeTone.SUCCESS)
                else -> Notice(
                    AppStrings.get(R.string.phs2_028),
                    NoticeTone.WARNING,
                )
            }
            hubRev++
            busyKey = null
        }
    }

    fun abortAttempt(sessionId: String) {
        busyKey = "att-abort-$sessionId"
        scope.launch {
            withContext(Dispatchers.IO) {
                runCatching {
                    attemptRunner.execute(
                        VulnAttemptRunner.ABORT,
                        JSONObject().put("session_id", sessionId).put("reason", AppStrings.get(R.string.phs2_029)),
                    )
                }
            }
            notice = Notice(AppStrings.get(R.string.phs2_030, sessionId), NoticeTone.INFO)
            hubRev++
            busyKey = null
        }
    }

    var partitions by remember { mutableStateOf<List<OpportunityScanner.PartitionEntry>?>(null) }
    var partitionError by remember { mutableStateOf<String?>(null) }
    var recentImages by remember { mutableStateOf<List<String>>(emptyList()) }
    var writeName by remember { mutableStateOf("") }
    var writePath by remember { mutableStateOf("") }
    var writePlan by remember { mutableStateOf<String?>(null) }

    val manualForm = remember { ManualFormState() }
    var manualFormOpen by remember { mutableStateOf(false) }

    fun toggleExpand(key: String) {
        expanded = if (key in expanded) expanded - key else expanded + key
    }

    fun recon() {
        busyKey = "recon"
        armedKey = null
        scope.launch {
            val r = withContext(Dispatchers.IO) {
                runCatching { scanner.recon() }.getOrNull()
            }
            if (r == null) {
                notice = Notice(AppStrings.get(R.string.phs2_031), NoticeTone.ERROR)
            } else {
                report = r
                notice = Notice(
                    buildString {
                        append(AppStrings.get(R.string.phs2_032))
                        if (r.gaps.isNotEmpty()) append(AppStrings.get(R.string.phs2_033, r.gaps.size))
                    },
                    NoticeTone.SUCCESS,
                )
            }
            busyKey = null
        }
    }

    fun loadPartitions() {
        busyKey = "partitions"
        scope.launch {
            val (list, error) = withContext(Dispatchers.IO) { scanner.listPartitions() }
            partitions = list
            partitionError = error
            recentImages = withContext(Dispatchers.IO) { scanner.recentImages() }
            if (error != null) {
                notice = Notice(AppStrings.get(R.string.phs2_034, error), NoticeTone.ERROR)
            }
            busyKey = null
        }
    }

    fun backupPartition(name: String) {
        busyKey = "backup-$name"
        armedKey = null
        scope.launch {
            val json = JSONObject(
                withContext(Dispatchers.IO) {
                    runCatching { partitionTools.backup(JSONObject().put("partition", name)) }
                        .getOrElse {
                            JSONObject().put("ok", false).put("code", "EXCEPTION")
                                .put("message", it.message ?: AppStrings.get(R.string.phs2_035)).toString()
                        }
                },
            )
            notice = if (json.optBoolean("ok")) {
                Notice(
                    AppStrings.get(R.string.phs2_036) +
                        AppStrings.get(R.string.phs2_037),
                    NoticeTone.SUCCESS,
                )
            } else {
                Notice(AppStrings.get(R.string.phs2_038), NoticeTone.ERROR)
            }
            busyKey = null
        }
    }

    fun runWrite(dryRun: Boolean) {
        val key = if (dryRun) "write-check" else "write-run"
        if (!dryRun && armedKey != key) {
            armedKey = key
            notice = Notice(AppStrings.get(R.string.phs2_039), NoticeTone.WARNING)
            return
        }
        armedKey = null
        busyKey = key
        scope.launch {
            val json = JSONObject(
                withContext(Dispatchers.IO) {
                    runCatching {
                        partitionTools.writePartition(
                            JSONObject()
                                .put("partition", writeName.trim())
                                .put("source_path", writePath.trim())
                                .put("dry_run", dryRun),
                        )
                    }.getOrElse {
                        JSONObject().put("ok", false).put("code", "EXCEPTION")
                            .put("message", it.message ?: AppStrings.get(R.string.phs2_040)).toString()
                    }
                },
            )
            if (json.optBoolean("ok")) {
                if (dryRun) {
                    writePlan = buildString {
                        append("${json.optString("partition")}（${json.optString("device")}）")
                        append(" ← ${json.optString("source_path")}")
                        append(AppStrings.get(R.string.phs2_041))
                        append(if (json.optBoolean("active_slot")) AppStrings.get(R.string.phs2_042) else AppStrings.get(R.string.phs2_043))
                    }
                    notice = Notice(AppStrings.get(R.string.phs2_044), NoticeTone.INFO)
                } else {
                    writePlan = null
                    notice = Notice(
                        json.optString("message", AppStrings.get(R.string.phs2_045)),
                        NoticeTone.SUCCESS,
                    )
                }
            } else {
                if (!dryRun) writePlan = null
                notice = Notice(
                    AppStrings.get(R.string.phs2_046),
                    NoticeTone.ERROR,
                )
            }
            busyKey = null
        }
    }

    fun setSelinux(mode: String) {
        val key = "selinux-$mode"
        if (armedKey != key) {
            armedKey = key
            notice = Notice(AppStrings.get(R.string.phs2_047, mode), NoticeTone.WARNING)
            return
        }
        armedKey = null
        busyKey = key
        scope.launch {
            val json = JSONObject(
                withContext(Dispatchers.IO) {
                    runCatching { partitionTools.setSelinux(JSONObject().put("mode", mode)) }
                        .getOrElse {
                            JSONObject().put("ok", false).put("code", "EXCEPTION")
                                .put("message", it.message ?: AppStrings.get(R.string.phs2_048)).toString()
                        }
                },
            )
            notice = if (json.optBoolean("ok")) {
                Notice(AppStrings.get(R.string.phs2_049), NoticeTone.SUCCESS)
            } else {
                Notice(AppStrings.get(R.string.phs2_050), NoticeTone.ERROR)
            }
            busyKey = null
        }
    }

    fun fetchKev() {
        busyKey = "kev"
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching { VulnFetcher.fetchKev(context) }.getOrNull()
            }
            when {
                result == null -> notice = Notice(AppStrings.get(R.string.phs2_051), NoticeTone.ERROR)
                result.ok -> {
                    notice = Notice(
                        AppStrings.get(R.string.phs2_052, result.originTag ?: "", result.saved, result.skipped, result.totalKev),
                        NoticeTone.SUCCESS,
                    )
                    vulnRev++
                }
                else -> notice = Notice(AppStrings.get(R.string.phs2_053, result.error ?: ""), NoticeTone.ERROR)
            }
            busyKey = null
        }
    }

    fun saveManual() {
        val id = manualForm.id.trim()
        if (id.isBlank()) {
            notice = Notice(AppStrings.get(R.string.phs2_054), NoticeTone.ERROR)
            return
        }
        busyKey = "manual-save"
        scope.launch {
            val saved = withContext(Dispatchers.IO) {
                runCatching {
                    VulnDb.writeManual(
                        context,
                        VulnDb.VulnEntry(
                            id = id,
                            title = manualForm.title.trim().ifBlank { id },
                            type = manualForm.type,
                            severity = manualForm.severity,
                            affected = VulnDb.VulnAffected(
                                manufacturers = manualForm.manufacturers.split(',', '，')
                                    .map { it.trim() }.filter { it.isNotEmpty() },
                                socPlatforms = manualForm.socPlatforms.split(',', '，')
                                    .map { it.trim() }.filter { it.isNotEmpty() },
                                sdkMin = manualForm.sdkMin.trim().toIntOrNull(),
                                sdkMax = manualForm.sdkMax.trim().toIntOrNull(),
                                patchBefore = manualForm.patchBefore.trim().takeIf { it.isNotBlank() },
                                requiresRoot = manualForm.requiresRoot,
                                requiresBootloaderUnlocked = manualForm.requiresBootloaderUnlocked,
                            ),
                            prerequisites = manualForm.prerequisites.trim(),
                            description = manualForm.description.trim(),
                            exploitHint = manualForm.exploitHint.trim().ifBlank { AppStrings.get(R.string.phs2_055) },
                            references = manualForm.references.lines().map { it.trim() }.filter { it.isNotBlank() },
                            source = "manual",
                            confirmedWorking = manualForm.confirmedWorking,
                            addedAt = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date()),
                            notes = manualForm.notes.trim().takeIf { it.isNotBlank() },
                        ),
                    )
                }.getOrNull()
            }
            if (saved == null) {
                notice = Notice(AppStrings.get(R.string.phs2_056), NoticeTone.ERROR)
            } else {
                notice = Notice(AppStrings.get(R.string.phs2_057, saved.id), NoticeTone.SUCCESS)
                vulnRev++
                manualForm.reset()
                manualFormOpen = false
            }
            busyKey = null
        }
    }

    fun deleteManual(id: String) {
        val key = "manual-del-$id"
        if (armedKey != key) {
            armedKey = key
            notice = Notice(AppStrings.get(R.string.phs2_058, id), NoticeTone.WARNING)
            return
        }
        armedKey = null
        busyKey = key
        scope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching { VulnDb.deleteManual(context, id) }.getOrDefault(false)
            }
            notice = if (ok) Notice(AppStrings.get(R.string.phs2_059, id), NoticeTone.SUCCESS)
            else Notice(AppStrings.get(R.string.phs2_060), NoticeTone.ERROR)
            if (ok) vulnRev++
            busyKey = null
        }
    }

    MiuixScaffoldPage(title = AppStrings.get(R.string.phs2_061), onBack = onBack) {
        notice?.let { current ->
            item(key = "notice") { NoticeCard(current) { notice = null } }
        }

        item(key = "tier-title") { GattaPreferenceGroupTitle(AppStrings.get(R.string.phs2_062)) }
        item(key = "tier-card") {
            PrivilegeTierCard(state = cardState, onRefresh = { PrivilegeProfileStore.refresh() })
        }
        item(key = "channel") {
            PrivilegeChannelCard(state = cardState, modifier = Modifier.padding(top = 12.dp))
        }
        item(key = "gaps") {
            PrivilegeGapsCard(gaps = cardState.gaps, modifier = Modifier.padding(top = 12.dp))
        }

        val activeChannels = channels.count { it.status != "released" }
        item(key = "esc-title") {
            GattaPreferenceGroupTitle(if (activeChannels > 0) AppStrings.get(R.string.phs2_063, activeChannels) else AppStrings.get(R.string.phs2_064))
        }
        if (channels.isEmpty()) {
            item(key = "esc-empty") {
                HintText(
                    AppStrings.get(R.string.phs2_065) +
                        AppStrings.get(R.string.phs2_066),
                )
            }
        } else {
            channels.sortedByDescending { it.acquiredAt }.forEach { channel ->
                val usable = channel.status == "active" && (
                    channel.leaseTtlMillis <= 0L ||
                        System.currentTimeMillis() - channel.verifiedAt < channel.leaseTtlMillis
                    )
                item(key = "esc-${channel.id}") {
                    EscalationChannelRow(
                        channel = channel,
                        usable = usable,
                        busy = busyKey != null,
                        armedRelease = armedKey == "esc-rel-${channel.id}",
                        onVerify = { verifyChannel(channel.id) },
                        onRenew = { renewChannel(channel.id) },
                        onRelease = { releaseChannel(channel.id) },
                    )
                }
            }
            item(key = "esc-note") {
                HintText(AppStrings.get(R.string.phs2_067))
            }
        }

        item(key = "recon-title") { GattaPreferenceGroupTitle(AppStrings.get(R.string.phs2_068)) }
        item(key = "recon-button") {
            GattaPreferenceGroup {
                GattaArrowPreference(
                    title = if (busyKey == "recon") AppStrings.get(R.string.phs2_069) else AppStrings.get(R.string.phs2_070),
                    summary = AppStrings.get(R.string.phs2_071),
                    enabled = busyKey == null,
                    onClick = { recon() },
                )
            }
        }
        val currentReport = report
        if (currentReport != null) {
            item(key = "recon-report") { ReconReportCard(currentReport) }
        }

        item(key = "opp-title") { GattaPreferenceGroupTitle(AppStrings.get(R.string.phs2_072)) }
        if (currentReport == null) {
            item(key = "opp-empty") { HintText(AppStrings.get(R.string.phs2_073)) }
        } else {
            opportunities.forEach { opp ->
                item(key = "opp-${opp.id}") {
                    OpportunityCard(
                        opportunity = opp,
                        anyBusy = busyKey != null,
                        onRefresh = { recon() },
                    )
                }
            }
        }

        item(key = "vuln-title") { GattaPreferenceGroupTitle(AppStrings.get(R.string.phs2_074)) }
        item(key = "vuln-filter") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                MatchFilter.entries.forEach { option ->
                    GattaChoiceChip(
                        text = when (option) {
                            MatchFilter.HITS ->
                                AppStrings.get(R.string.phs2_075, matches.count { it.level != VulnDb.MatchLevel.NO_MATCH })
                            MatchFilter.ALL -> AppStrings.get(R.string.phs2_076, matches.size)
                            MatchFilter.NO_MATCH ->
                                AppStrings.get(R.string.phs2_077, matches.count { it.level == VulnDb.MatchLevel.NO_MATCH })
                        },
                        selected = option == matchFilter,
                        onClick = { matchFilter = option },
                    )
                }
            }
        }
        if (currentReport == null) {
            item(key = "vuln-empty") { HintText(AppStrings.get(R.string.phs2_078)) }
        } else {
            val shown = matches.filter { m ->
                when (matchFilter) {
                    MatchFilter.HITS -> m.level != VulnDb.MatchLevel.NO_MATCH
                    MatchFilter.ALL -> true
                    MatchFilter.NO_MATCH -> m.level == VulnDb.MatchLevel.NO_MATCH
                }
            }
            if (shown.isEmpty()) {
                item(key = "vuln-none") { HintText(AppStrings.get(R.string.phs2_079)) }
            }
            shown.forEach { m ->
                item(key = "vuln-${m.entry.id}") {
                    VulnMatchCard(
                        match = m,
                        expanded = m.entry.id in expanded,
                        attempt = attempts.firstOrNull { it.vulnId == m.entry.id },
                        onToggleExpand = { toggleExpand(m.entry.id) },
                        onAskAi = { askAiFor(m) },
                    )
                }
            }
        }

        item(key = "att-title") { GattaPreferenceGroupTitle(AppStrings.get(R.string.phs2_080)) }
        if (attempts.isEmpty()) {
            item(key = "att-empty") {
                HintText(AppStrings.get(R.string.phs2_081))
            }
        } else {
            attempts.forEach { attempt ->
                item(key = "att-${attempt.id}") {
                    AttemptRow(
                        attempt = attempt,
                        busy = busyKey != null,
                        onAbort = { abortAttempt(attempt.id) },
                    )
                }
            }
        }

        item(key = "part-title") { GattaPreferenceGroupTitle(AppStrings.get(R.string.phs2_082)) }
        item(key = "part-list-button") {
            GattaPreferenceGroup {
                GattaArrowPreference(
                    title = when {
                        busyKey == "partitions" -> AppStrings.get(R.string.phs2_083)
                        partitions == null -> AppStrings.get(R.string.phs2_084)
                        else -> AppStrings.get(R.string.phs2_085)
                    },
                    summary = AppStrings.get(R.string.phs2_086),
                    enabled = busyKey == null,
                    onClick = { loadPartitions() },
                )
            }
        }
        partitionError?.let { err ->
            item(key = "part-error") { HintText(AppStrings.get(R.string.phs2_087, err), MiuixTheme.colorScheme.error) }
        }
        val currentPartitions = partitions
        if (currentPartitions != null) {
            item(key = "part-table") {
                GattaPreferenceGroup {
                    currentPartitions.forEachIndexed { index, part ->
                        if (index > 0) GattaPreferenceDivider(hasLeading = false)
                        PartitionRow(
                            entry = part,
                            backupBusy = busyKey == "backup-${part.name}",
                            anyBusy = busyKey != null,
                            onBackup = { backupPartition(part.name) },
                        )
                    }
                }
            }
        }
        item(key = "part-write") {
            WritePartitionCard(
                writeName = writeName,
                onWriteName = { writeName = it },
                writePath = writePath,
                onWritePath = { writePath = it },
                recentImages = recentImages,
                plan = writePlan,
                anyBusy = busyKey != null,
                armedRun = armedKey == "write-run",
                onPickImage = { writePath = it },
                onCheck = { runWrite(true) },
                onRun = { runWrite(false) },
            )
        }

        item(key = "selinux-title") { GattaPreferenceGroupTitle("SELinux") }
        item(key = "selinux") {
            SelinuxCard(
                enforcing = profile.selinuxEnforcing,
                probed = profile.probedAtMillis > 0L,
                anyBusy = busyKey != null,
                armedEnforcing = armedKey == "selinux-enforcing",
                armedPermissive = armedKey == "selinux-permissive",
                onSet = { setSelinux(it) },
            )
        }

        item(key = "db-title") { GattaPreferenceGroupTitle(AppStrings.get(R.string.phs2_088)) }
        item(key = "db-counts") {
            GattaPreferenceGroup {
                CountRow(AppStrings.get(R.string.phs2_089), counts.first)
                GattaPreferenceDivider(hasLeading = true)
                CountRow(AppStrings.get(R.string.phs2_090), counts.second)
                GattaPreferenceDivider(hasLeading = true)
                CountRow(AppStrings.get(R.string.phs2_091), counts.third)
            }
        }
        item(key = "db-kev") {
            GattaPreferenceGroup {
                GattaArrowPreference(
                    title = if (busyKey == "kev") AppStrings.get(R.string.phs2_092) else AppStrings.get(R.string.phs2_093),
                    summary = AppStrings.get(R.string.phs2_094),
                    enabled = busyKey == null,
                    onClick = { fetchKev() },
                )
            }
        }
        item(key = "db-manual-button") {
            GattaPreferenceGroup {
                GattaArrowPreference(
                    title = if (manualFormOpen) AppStrings.get(R.string.phs2_095) else AppStrings.get(R.string.phs2_096),
                    summary = AppStrings.get(R.string.phs2_097),
                    enabled = busyKey == null,
                    onClick = { manualFormOpen = !manualFormOpen },
                )
            }
        }
        if (manualFormOpen) {
            item(key = "db-manual-form") {
                ManualEntryForm(
                    form = manualForm,
                    anyBusy = busyKey != null,
                    onSave = { saveManual() },
                )
            }
        }
        if (manualEntries.isNotEmpty()) {
            item(key = "db-manual-list-title") {
                GattaPreferenceGroupTitle(AppStrings.get(R.string.phs2_098, manualEntries.size))
            }
            item(key = "db-manual-list") {
                GattaPreferenceGroup {
                    manualEntries.forEachIndexed { index, entry ->
                        if (index > 0) GattaPreferenceDivider(hasLeading = false)
                        ManualRow(
                            entry = entry,
                            armed = armedKey == "manual-del-${entry.id}",
                            anyBusy = busyKey != null,
                            onDelete = { deleteManual(entry.id) },
                        )
                    }
                }
            }
        }

        item(key = "footer") {
            Text(
                text = AppStrings.get(R.string.phs2_099) +
                    AppStrings.get(R.string.phs2_100),
                style = MiuixTheme.textStyles.footnote1,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            )
        }
    }
}

// ── 组件 ──────────────────────────────────────────────────

@Composable
private fun NoticeCard(notice: Notice, onDismiss: () -> Unit) {
    val tint = when (notice.tone) {
        NoticeTone.SUCCESS -> StatusSuccess
        NoticeTone.WARNING -> StatusWarning
        NoticeTone.ERROR -> MiuixTheme.colorScheme.error
        NoticeTone.INFO -> MiuixTheme.colorScheme.primary
    }
    GattaPreferenceGroup {
        Row(
            modifier = Modifier.fillMaxWidth().clickable(onClick = onDismiss).padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.size(8.dp).clip(CircleShape).background(tint))
            Spacer(Modifier.width(12.dp))
            Text(
                text = notice.text,
                style = MiuixTheme.textStyles.body2,
                color = tint,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun HintText(text: String, color: Color = MiuixTheme.colorScheme.onSurfaceVariantSummary) {
    Text(
        text = text,
        style = MiuixTheme.textStyles.footnote1,
        color = color,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
    )
}

@Composable
private fun StatePill(text: String, tint: Color) {
    Text(
        text = text,
        style = MiuixTheme.textStyles.footnote2,
        color = tint,
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(tint.copy(alpha = 0.12f))
            .padding(horizontal = 8.dp, vertical = 2.dp),
    )
}

@Composable
private fun severityColor(severity: String): Color = when (severity.lowercase(Locale.US)) {
    "critical" -> MiuixTheme.colorScheme.error
    "high" -> Color(0xFFFF7700)
    "medium" -> StatusWarning
    else -> MiuixTheme.colorScheme.onSurfaceVariantSummary
}

@Composable
private fun feasibilityColor(f: OpportunityScanner.Feasibility): Color = when (f) {
    OpportunityScanner.Feasibility.DONE -> StatusSuccess
    OpportunityScanner.Feasibility.READY -> MiuixTheme.colorScheme.primary
    OpportunityScanner.Feasibility.PARTIAL -> StatusWarning
    OpportunityScanner.Feasibility.BLOCKED -> MiuixTheme.colorScheme.error
}

@Composable
private fun matchColor(level: VulnDb.MatchLevel): Color = when (level) {
    VulnDb.MatchLevel.EXACT -> StatusSuccess
    VulnDb.MatchLevel.POSSIBLE -> StatusWarning
    VulnDb.MatchLevel.NO_MATCH -> MiuixTheme.colorScheme.onSurfaceVariantSummary
}

private fun matchLabel(level: VulnDb.MatchLevel): String = when (level) {
    VulnDb.MatchLevel.EXACT -> AppStrings.get(R.string.phs2_101)
    VulnDb.MatchLevel.POSSIBLE -> AppStrings.get(R.string.phs2_102)
    VulnDb.MatchLevel.NO_MATCH -> AppStrings.get(R.string.phs2_103)
}

private fun triText(v: Boolean?): String = when (v) {
    true -> AppStrings.get(R.string.phs2_104)
    false -> AppStrings.get(R.string.phs2_105)
    null -> AppStrings.get(R.string.phs2_106)
}

@Composable
private fun ReconReportCard(report: OpportunityScanner.ReconReport) {
    val p = report.profile
    GattaPreferenceGroup {
        DetailRow(AppStrings.get(R.string.phs2_107), report.securityPatch ?: AppStrings.get(R.string.phs2_108))
        GattaPreferenceDivider(hasLeading = true)
        DetailRow(AppStrings.get(R.string.phs2_109), report.manufacturer ?: AppStrings.get(R.string.phs2_110))
        GattaPreferenceDivider(hasLeading = true)
        DetailRow(
            "SoC",
            listOf(report.socManufacturer, report.socModel, report.boardPlatform)
                .filterNotNull()
                .filter { it.isNotBlank() }
                .joinToString(" · ")
                .ifBlank { AppStrings.get(R.string.phs2_111) },
        )
        GattaPreferenceDivider(hasLeading = true)
        DetailRow("ADB", triText(report.adbEnabled))
        GattaPreferenceDivider(hasLeading = true)
        DetailRow(AppStrings.get(R.string.phs2_112), triText(report.wirelessDebugging))
        GattaPreferenceDivider(hasLeading = true)
        DetailRow(AppStrings.get(R.string.phs2_113), triText(report.oemUnlockAllowed))
        GattaPreferenceDivider(hasLeading = true)
        DetailRow(
            AppStrings.get(R.string.phs2_114),
            when {
                p.suGranted -> AppStrings.get(R.string.phs2_115, p.rootManager, p.suUid)
                p.suPresent -> AppStrings.get(R.string.phs2_116)
                else -> AppStrings.get(R.string.phs2_117)
            },
        )
        GattaPreferenceDivider(hasLeading = true)
        DetailRow("SELinux", if (p.selinuxEnforcing) "enforcing" else "permissive")
        GattaPreferenceDivider(hasLeading = true)
        DetailRow(AppStrings.get(R.string.phs2_118), AppStrings.get(R.string.phs2_119, report.partitions.size))
        if (report.gaps.isNotEmpty()) {
            GattaPreferenceDivider(hasLeading = true)
            Column(Modifier.fillMaxWidth().padding(16.dp)) {
                Text(
                    text = AppStrings.get(R.string.phs2_120, report.gaps.size),
                    style = MiuixTheme.textStyles.footnote1,
                    color = StatusWarning,
                )
                report.gaps.forEach { gap ->
                    Text(
                        text = "· $gap",
                        style = MiuixTheme.textStyles.footnote1,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                }
            }
        }
    }
}

@Composable
private fun DetailRow(title: String, summary: String) {
    GattaPreference(
        title = title,
        summary = summary,
        startAction = {
            Box(
                modifier = Modifier
                    .size(9.dp)
                    .clip(CircleShape)
                    .background(MiuixTheme.colorScheme.onSurfaceVariantSummary.copy(alpha = 0.12f)),
            )
        },
    )
}

@Composable
private fun OpportunityCard(
    opportunity: OpportunityScanner.ExploitOpportunity,
    anyBusy: Boolean,
    onRefresh: () -> Unit,
) {
    val opp = opportunity
    GattaPreferenceGroup {
        Column(Modifier.fillMaxWidth().padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = opp.title,
                    style = MiuixTheme.textStyles.body1,
                    color = MiuixTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(8.dp))
                StatePill(text = opp.feasibility.label, tint = feasibilityColor(opp.feasibility))
                Spacer(Modifier.width(6.dp))
                StatePill(
                    text = opp.risk.label,
                    tint = when (opp.risk) {
                        OpportunityScanner.RiskLevel.LOW -> MiuixTheme.colorScheme.onSurfaceVariantSummary
                        OpportunityScanner.RiskLevel.MEDIUM -> StatusWarning
                        OpportunityScanner.RiskLevel.HIGH -> MiuixTheme.colorScheme.error
                    },
                )
            }
            Spacer(Modifier.height(6.dp))
            Text(
                text = opp.detail,
                style = MiuixTheme.textStyles.footnote1,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
            opp.blocker?.let { blocker ->
                Spacer(Modifier.height(6.dp))
                Text(
                    text = AppStrings.get(R.string.phs2_121, blocker),
                    style = MiuixTheme.textStyles.footnote1,
                    color = MiuixTheme.colorScheme.error,
                )
            }
            Spacer(Modifier.height(6.dp))
            Text(
                text = AppStrings.get(R.string.phs2_122, opp.basis),
                style = MiuixTheme.textStyles.footnote2,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary.copy(alpha = 0.7f),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            opp.actionLabel?.let { label ->
                Spacer(Modifier.height(8.dp))
                GattaTextButton(
                    text = label,
                    enabled = !anyBusy,
                    onClick = onRefresh,
                )
                Text(
                    text = AppStrings.get(R.string.phs2_123),
                    style = MiuixTheme.textStyles.footnote2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary.copy(alpha = 0.7f),
                )
            }
        }
    }
}

@Composable
private fun VulnMatchCard(
    match: VulnDb.VulnMatch,
    expanded: Boolean,
    attempt: VulnAttemptRunner.AttemptSummary?,
    onToggleExpand: () -> Unit,
    onAskAi: () -> Unit,
) {
    val entry = match.entry
    GattaPreferenceGroup {
        Column(
            Modifier
                .fillMaxWidth()
                .clickable(onClick = onToggleExpand)
                .padding(16.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = entry.title,
                    style = MiuixTheme.textStyles.body1,
                    color = if (match.level == VulnDb.MatchLevel.NO_MATCH) {
                        MiuixTheme.colorScheme.onSurfaceVariantSummary
                    } else {
                        MiuixTheme.colorScheme.onSurface
                    },
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(8.dp))
                StatePill(text = entry.severity, tint = severityColor(entry.severity))
                Spacer(Modifier.width(6.dp))
                StatePill(text = matchLabel(match.level), tint = matchColor(match.level))
            }
            if (entry.confirmedWorking) {
                Spacer(Modifier.height(4.dp))
                Text(
                    text = AppStrings.get(R.string.phs2_124),
                    style = MiuixTheme.textStyles.footnote1,
                    color = StatusSuccess,
                )
            }
            if (attempt != null) {
                Spacer(Modifier.height(4.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    StatePill(text = attemptStatusLabel(attempt.status), tint = attemptStatusColor(attempt.status))
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = attempt.id + AppStrings.get(R.string.phs2_125) + attempt.probeCount + AppStrings.get(R.string.phs2_126) + attempt.commandCount,
                        style = MiuixTheme.textStyles.footnote2,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                }
            }
            if (!expanded) {
                Spacer(Modifier.height(4.dp))
                Text(
                    text = entry.prerequisites.take(80),
                    style = MiuixTheme.textStyles.footnote1,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (expanded) {
                Spacer(Modifier.height(6.dp))
                DetailBlock(AppStrings.get(R.string.phs2_127), entry.prerequisites)
                DetailBlock(AppStrings.get(R.string.phs2_128), entry.description)
                DetailBlock(AppStrings.get(R.string.phs2_129), entry.exploitHint)
                entry.notes?.let { DetailBlock(AppStrings.get(R.string.phs2_130), it) }
                if (match.reasons.isNotEmpty()) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = AppStrings.get(R.string.phs2_131),
                        style = MiuixTheme.textStyles.footnote1,
                        color = MiuixTheme.colorScheme.primary,
                    )
                    match.reasons.forEach { reason ->
                        val tint = when {
                            reason.startsWith(AppStrings.get(R.string.phs2_132)) -> StatusWarning
                            else -> MiuixTheme.colorScheme.onSurfaceVariantSummary
                        }
                        Text(
                            text = "· $reason",
                            style = MiuixTheme.textStyles.footnote1,
                            color = tint,
                        )
                    }
                }
                if (entry.references.isNotEmpty()) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = AppStrings.get(R.string.phs2_133) + entry.references.size + "）",
                        style = MiuixTheme.textStyles.footnote1,
                        color = MiuixTheme.colorScheme.primary,
                    )
                    entry.references.forEach { ref ->
                        Text(
                            text = ref,
                            style = MiuixTheme.textStyles.footnote2,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Text(
                    text = AppStrings.get(R.string.phs2_134) + entry.source + (entry.originTag?.let { " · $it" } ?: "") +
                        (entry.addedAt?.let { " · $it" } ?: "") + AppStrings.get(R.string.phs2_135),
                    style = MiuixTheme.textStyles.footnote2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary.copy(alpha = 0.6f),
                )
            }
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                GattaTextButton(text = AppStrings.get(R.string.phs2_136), onClick = onAskAi)
                Spacer(Modifier.width(8.dp))
                Text(
                    text = AppStrings.get(R.string.phs2_137),
                    style = MiuixTheme.textStyles.footnote2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
            }
        }
    }
}

@Composable
private fun attemptStatusLabel(status: String): String = when (status) {
    "planned" -> AppStrings.get(R.string.phs2_138)
    "probing" -> AppStrings.get(R.string.phs2_139)
    "testing" -> AppStrings.get(R.string.phs2_140)
    "succeeded" -> AppStrings.get(R.string.phs2_141)
    "failed" -> AppStrings.get(R.string.phs2_142)
    "aborted" -> AppStrings.get(R.string.phs2_143)
    else -> status
}

@Composable
private fun attemptStatusColor(status: String): Color = when (status) {
    "succeeded" -> StatusSuccess
    "failed" -> MiuixTheme.colorScheme.error
    "aborted" -> MiuixTheme.colorScheme.onSurfaceVariantSummary
    else -> StatusWarning
}

@Composable
private fun EscalationChannelRow(
    channel: EscalationChannel,
    usable: Boolean,
    busy: Boolean,
    armedRelease: Boolean,
    onVerify: () -> Unit,
    onRenew: () -> Unit,
    onRelease: () -> Unit,
) {
    GattaPreferenceGroup {
        Column(Modifier.fillMaxWidth().padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = EscalationSource.fromId(channel.source).label,
                    style = MiuixTheme.textStyles.body1,
                    color = MiuixTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f),
                )
                StatePill(text = PrivilegeTier.fromId(channel.tier).label, tint = MiuixTheme.colorScheme.primary)
                Spacer(Modifier.width(6.dp))
                StatePill(
                    text = when {
                        channel.status == "released" -> AppStrings.get(R.string.phs2_144)
                        usable -> AppStrings.get(R.string.phs2_145)
                        channel.status == "unverified" -> AppStrings.get(R.string.phs2_146)
                        else -> AppStrings.get(R.string.phs2_147)
                    },
                    tint = if (usable) StatusSuccess else MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
            }
            Spacer(Modifier.height(4.dp))
            Text(
                text = buildString {
                    append(channel.id)
                    append(" · uid ")
                    append(if (channel.uid >= 0) channel.uid.toString() else AppStrings.get(R.string.phs2_148))
                    append(AppStrings.get(R.string.phs2_149))
                    append(if (channel.leaseTtlMillis <= 0L) AppStrings.get(R.string.phs2_150) else (channel.leaseTtlMillis / 60_000L).toString() + AppStrings.get(R.string.phs2_151))
                    channel.vulnId?.let { append(" · ").append(it) }
                },
                style = MiuixTheme.textStyles.footnote2,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
            channel.rearmCommand?.let { command ->
                Text(
                    text = "rearm: " + command,
                    style = MiuixTheme.textStyles.footnote2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            val cleanupCount = channel.cleanupCommands.size
            Text(
                text = if (cleanupCount == 0) AppStrings.get(R.string.phs2_152) else AppStrings.get(R.string.phs2_153, cleanupCount),
                style = MiuixTheme.textStyles.footnote2,
                color = if (cleanupCount == 0) StatusWarning else MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                GattaTextButton(text = AppStrings.get(R.string.phs2_154), enabled = !busy, onClick = onVerify)
                GattaTextButton(text = AppStrings.get(R.string.phs2_155), enabled = !busy, onClick = onRenew)
                GattaTextButton(
                    text = if (armedRelease) AppStrings.get(R.string.phs2_156) else AppStrings.get(R.string.phs2_157),
                    enabled = !busy,
                    onClick = onRelease,
                )
            }
        }
    }
}

@Composable
private fun AttemptRow(
    attempt: VulnAttemptRunner.AttemptSummary,
    busy: Boolean,
    onAbort: () -> Unit,
) {
    GattaPreferenceGroup {
        Column(Modifier.fillMaxWidth().padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = attempt.title,
                    style = MiuixTheme.textStyles.body1,
                    color = MiuixTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f),
                )
                StatePill(text = attemptStatusLabel(attempt.status), tint = attemptStatusColor(attempt.status))
            }
            Spacer(Modifier.height(4.dp))
            Text(
                text = attempt.id + " · " + attempt.vulnId + AppStrings.get(R.string.phs2_158) + attempt.probeCount +
                    AppStrings.get(R.string.phs2_159) + attempt.commandCount +
                    (attempt.escalationId?.let { AppStrings.get(R.string.phs2_160, it) } ?: ""),
                style = MiuixTheme.textStyles.footnote2,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
            if (attempt.status == "planned" || attempt.status == "probing" || attempt.status == "testing") {
                Spacer(Modifier.height(8.dp))
                GattaTextButton(text = AppStrings.get(R.string.phs2_161), enabled = !busy, onClick = onAbort)
            }
        }
    }
}

@Composable
private fun DetailBlock(label: String, content: String) {
    if (content.isBlank()) return
    Text(
        text = label,
        style = MiuixTheme.textStyles.footnote1,
        color = MiuixTheme.colorScheme.primary,
    )
    Text(
        text = content,
        style = MiuixTheme.textStyles.footnote1,
        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
    )
    Spacer(Modifier.height(6.dp))
}

@Composable
private fun PartitionRow(
    entry: OpportunityScanner.PartitionEntry,
    backupBusy: Boolean,
    anyBusy: Boolean,
    onBackup: () -> Unit,
) {
    GattaPreference(
        title = entry.name,
        summary = entry.node.takeIf { it != entry.name },
        endActions = {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (entry.onActiveSlot) StatePill(AppStrings.get(R.string.phs2_162), MiuixTheme.colorScheme.primary)
                if (entry.onInactiveSlot) StatePill(AppStrings.get(R.string.phs2_163), StatusWarning)
                GattaTextButton(
                    text = if (backupBusy) AppStrings.get(R.string.phs2_164) else AppStrings.get(R.string.phs2_165),
                    enabled = !anyBusy,
                    onClick = onBackup,
                )
            }
        },
    )
}

@Composable
private fun WritePartitionCard(
    writeName: String,
    onWriteName: (String) -> Unit,
    writePath: String,
    onWritePath: (String) -> Unit,
    recentImages: List<String>,
    plan: String?,
    anyBusy: Boolean,
    armedRun: Boolean,
    onPickImage: (String) -> Unit,
    onCheck: () -> Unit,
    onRun: () -> Unit,
) {
    GattaPreferenceGroup {
        Column(Modifier.fillMaxWidth().padding(16.dp)) {
            Text(
                text = AppStrings.get(R.string.phs2_166),
                style = MiuixTheme.textStyles.body1,
                color = MiuixTheme.colorScheme.onSurface,
            )
            Spacer(Modifier.height(8.dp))
            TextField(
                value = writeName,
                onValueChange = onWriteName,
                label = AppStrings.get(R.string.phs2_167),
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(8.dp))
            TextField(
                value = writePath,
                onValueChange = onWritePath,
                label = AppStrings.get(R.string.phs2_168),
                modifier = Modifier.fillMaxWidth(),
            )
            if (recentImages.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                Text(
                    text = AppStrings.get(R.string.phs2_169),
                    style = MiuixTheme.textStyles.footnote1,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    recentImages.forEach { img ->
                        GattaChoiceChip(
                            text = img.substringAfterLast('/'),
                            selected = writePath == img,
                            onClick = { onPickImage(img) },
                        )
                    }
                }
            }
            plan?.let { planText ->
                Spacer(Modifier.height(8.dp))
                Text(
                    text = AppStrings.get(R.string.phs2_170, planText),
                    style = MiuixTheme.textStyles.footnote1,
                    color = StatusWarning,
                )
            }
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                GattaTextButton(
                    text = AppStrings.get(R.string.phs2_171),
                    enabled = !anyBusy && writeName.isNotBlank() && writePath.isNotBlank(),
                    onClick = onCheck,
                )
                GattaTextButton(
                    text = if (armedRun) AppStrings.get(R.string.phs2_172) else AppStrings.get(R.string.phs2_173),
                    enabled = !anyBusy && writeName.isNotBlank() && writePath.isNotBlank(),
                    onClick = onRun,
                )
            }
            Text(
                text = AppStrings.get(R.string.phs2_174),
                style = MiuixTheme.textStyles.footnote2,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary.copy(alpha = 0.7f),
            )
        }
    }
}

@Composable
private fun SelinuxCard(
    enforcing: Boolean,
    probed: Boolean,
    anyBusy: Boolean,
    armedEnforcing: Boolean,
    armedPermissive: Boolean,
    onSet: (String) -> Unit,
) {
    GattaPreferenceGroup {
        Column(Modifier.fillMaxWidth().padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier
                        .size(10.dp)
                        .clip(CircleShape)
                        .background(
                            when {
                                !probed -> MiuixTheme.colorScheme.onSurfaceVariantSummary.copy(alpha = 0.3f)
                                enforcing -> StatusSuccess
                                else -> StatusWarning
                            },
                        ),
                )
                Spacer(Modifier.width(10.dp))
                Text(
                    text = when {
                        !probed -> AppStrings.get(R.string.phs2_175)
                        enforcing -> AppStrings.get(R.string.phs2_176)
                        else -> AppStrings.get(R.string.phs2_177)
                    },
                    style = MiuixTheme.textStyles.body1,
                    color = MiuixTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f),
                )
            }
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                GattaTextButton(
                    text = if (armedPermissive) AppStrings.get(R.string.phs2_178) else AppStrings.get(R.string.phs2_179),
                    enabled = !anyBusy && probed && enforcing,
                    onClick = { onSet("permissive") },
                )
                GattaTextButton(
                    text = if (armedEnforcing) AppStrings.get(R.string.phs2_180) else AppStrings.get(R.string.phs2_181),
                    enabled = !anyBusy && probed && !enforcing,
                    onClick = { onSet("enforcing") },
                )
            }
            Text(
                text = AppStrings.get(R.string.phs2_182),
                style = MiuixTheme.textStyles.footnote2,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary.copy(alpha = 0.7f),
            )
        }
    }
}

@Composable
private fun CountRow(label: String, count: Int) {
    GattaPreference(
        title = label,
        endActions = {
            Text(
                text = AppStrings.get(R.string.phs2_183, count),
                style = MiuixTheme.textStyles.body2,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
        },
    )
}

private val SEVERITY_OPTIONS = listOf("critical", "high", "medium", "low", "info")
private val TYPE_OPTIONS = listOf(
    "kernel_escalation", "driver_escalation", "sandbox_escape",
    "bluetooth_entry", "logic", "other",
)

@Composable
private fun ManualEntryForm(
    form: ManualFormState,
    anyBusy: Boolean,
    onSave: () -> Unit,
) {
    GattaPreferenceGroup {
        Column(Modifier.fillMaxWidth().padding(16.dp)) {
            Text(
                text = AppStrings.get(R.string.phs2_184),
                style = MiuixTheme.textStyles.body1,
                color = MiuixTheme.colorScheme.onSurface,
            )
            Spacer(Modifier.height(8.dp))
            FormTextField(AppStrings.get(R.string.phs2_185), form.id) { form.id = it }
            FormTextField(AppStrings.get(R.string.phs2_186), form.title) { form.title = it }
            Spacer(Modifier.height(6.dp))
            Text(
                text = AppStrings.get(R.string.phs2_187),
                style = MiuixTheme.textStyles.footnote1,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
            ChipRow(options = SEVERITY_OPTIONS, selected = form.severity) { form.severity = it }
            Text(
                text = AppStrings.get(R.string.phs2_188),
                style = MiuixTheme.textStyles.footnote1,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
            ChipRow(options = TYPE_OPTIONS, selected = form.type) { form.type = it }
            FormTextField(AppStrings.get(R.string.phs2_189), form.prerequisites) { form.prerequisites = it }
            FormTextField(AppStrings.get(R.string.phs2_190), form.description) { form.description = it }
            FormTextField(AppStrings.get(R.string.phs2_191), form.exploitHint) { form.exploitHint = it }
            FormTextField(AppStrings.get(R.string.phs2_192), form.references) { form.references = it }
            FormTextField(AppStrings.get(R.string.phs2_193), form.notes) { form.notes = it }
            Spacer(Modifier.height(6.dp))
            Text(
                text = AppStrings.get(R.string.phs2_194),
                style = MiuixTheme.textStyles.footnote1,
                color = MiuixTheme.colorScheme.primary,
            )
            FormTextField(AppStrings.get(R.string.phs2_195), form.manufacturers) { form.manufacturers = it }
            FormTextField(AppStrings.get(R.string.phs2_196), form.socPlatforms) { form.socPlatforms = it }
            FormTextField(AppStrings.get(R.string.phs2_197), form.sdkMin) { form.sdkMin = it }
            FormTextField(AppStrings.get(R.string.phs2_198), form.sdkMax) { form.sdkMax = it }
            FormTextField(AppStrings.get(R.string.phs2_199), form.patchBefore) { form.patchBefore = it }
            Spacer(Modifier.height(6.dp))
            FormSwitch(AppStrings.get(R.string.phs2_200), form.requiresRoot) { form.requiresRoot = it }
            FormSwitch(AppStrings.get(R.string.phs2_201), form.requiresBootloaderUnlocked) { form.requiresBootloaderUnlocked = it }
            FormSwitch(AppStrings.get(R.string.phs2_202), form.confirmedWorking) { form.confirmedWorking = it }
            Spacer(Modifier.height(8.dp))
            GattaTextButton(
                text = AppStrings.get(R.string.phs2_203),
                enabled = !anyBusy && form.id.isNotBlank(),
                onClick = onSave,
            )
        }
    }
}

@Composable
private fun FormTextField(label: String, value: String, onValue: (String) -> Unit) {
    TextField(
        value = value,
        onValueChange = onValue,
        label = label,
        modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
    )
}

@Composable
private fun ChipRow(options: List<String>, selected: String, onSelect: (String) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        options.forEach { option ->
            GattaChoiceChip(
                text = option,
                selected = option == selected,
                onClick = { onSelect(option) },
            )
        }
    }
}

@Composable
private fun FormSwitch(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MiuixTheme.textStyles.body2,
            color = MiuixTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f),
        )
        GattaSwitch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
private fun ManualRow(
    entry: VulnDb.VulnEntry,
    armed: Boolean,
    anyBusy: Boolean,
    onDelete: () -> Unit,
) {
    GattaPreference(
        title = entry.title,
        summary = buildString {
            append(entry.id)
            if (entry.confirmedWorking) append(AppStrings.get(R.string.phs2_204))
            entry.addedAt?.let { append(" · $it") }
        },
        endActions = {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                StatePill(text = entry.severity, tint = severityColor(entry.severity))
                GattaTextButton(
                    text = if (armed) AppStrings.get(R.string.phs2_205) else AppStrings.get(R.string.phs2_206),
                    enabled = !anyBusy,
                    onClick = onDelete,
                )
            }
        },
    )
}
