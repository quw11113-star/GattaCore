package io.gatta.core.ui.screens.framework

import io.gatta.core.R
import androidx.compose.ui.res.stringResource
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
import androidx.compose.runtime.LaunchedEffect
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
import io.gatta.core.framework.FrameworkActionOutcome
import io.gatta.core.framework.FrameworkModule
import io.gatta.core.framework.FrameworkProvider
import io.gatta.core.framework.FrameworkRegistry
import io.gatta.core.framework.FrameworkRootShell
import io.gatta.core.framework.FrameworkSnapshot
import io.gatta.core.framework.ModuleAction
import io.gatta.core.framework.ModuleFlag
import io.gatta.core.ui.components.GattaArrowPreference
import io.gatta.core.ui.components.GattaChoiceChip
import io.gatta.core.ui.components.GattaPreferenceDivider
import io.gatta.core.ui.components.GattaPreferenceGroup
import io.gatta.core.ui.components.GattaPreferenceGroupTitle
import io.gatta.core.ui.components.GattaSwitch
import io.gatta.core.ui.components.GattaTextButton
import io.gatta.core.ui.components.MiuixScaffoldPage
import io.gatta.core.ui.components.StatusSuccess
import io.gatta.core.ui.components.StatusWarning
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 框架管理：Magisk 与 LSPosed 的统一界面。
 *
 * 界面完全由 [FrameworkSnapshot] / [FrameworkModule] 驱动，
 * 不出现任何 Magisk 或 LSPosed 专有的判断——能做什么由 [FrameworkModule.actions] 决定，
 * 能不能改由 [FrameworkSnapshot.readOnlyReason] 决定。新增框架时这个文件不用动。
 */

private enum class ModuleFilter(val labelRes: Int) {
    ALL(R.string.model_picker_filter_all),
    ENABLED(R.string.page_enabled_25d284),
    DISABLED(R.string.fm_disabled),
    PENDING(R.string.fm_pending_reboot),
}

private enum class NoticeTone { INFO, SUCCESS, WARNING, ERROR }

private data class Notice(val text: String, val tone: NoticeTone)

private fun FrameworkModule.isPending(): Boolean =
    ModuleFlag.REMOVE_PENDING in flags ||
        ModuleFlag.UPDATE_PENDING in flags ||
        ModuleFlag.INSTALL_PENDING in flags

/** 需要再点一次确认的操作：删除类，以及对核心模块的停用。 */
private fun needsConfirm(module: FrameworkModule, action: ModuleAction): Boolean =
    action.destructive || (ModuleFlag.CRITICAL in module.flags && action == ModuleAction.DISABLE)

@Composable
internal fun FrameworkManagerScreen(
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val probeState = rememberProbePanelState()

    var snapshots by remember { mutableStateOf<List<FrameworkSnapshot>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    /** 正在执行操作的「provider/module」；期间该模块的控件禁用。 */
    var busyKey by remember { mutableStateOf<String?>(null) }
    /** 已点过一次、等待确认的「provider/module/action」或重启。 */
    var armedKey by remember { mutableStateOf<String?>(null) }
    var notice by remember { mutableStateOf<Notice?>(null) }
    var filter by remember { mutableStateOf(ModuleFilter.ALL) }
    var expanded by remember { mutableStateOf<Set<String>>(emptySet()) }
    /** 首次扫描到的启用状态，用于判断本次进入页面后改动过哪些模块。 */
    var baseline by remember { mutableStateOf<Map<String, Boolean>>(emptyMap()) }

    fun keyOf(providerId: String, moduleId: String) = "$providerId/$moduleId"

    suspend fun reload() {
        loading = true
        val fresh = withContext(Dispatchers.IO) {
            FrameworkRegistry.providers.map { provider ->
                runCatching { provider.scan(context) }.getOrElse { error ->
                    FrameworkSnapshot(
                        providerId = provider.id, displayName = provider.displayName,
                        installed = false, running = false, version = "",
                        modules = emptyList(), error = context.getString(R.string.fm_scan_error, error.message),
                    )
                }
            }
        }
        snapshots = fresh
        // 只补充新出现的模块，已记录的保持首次值：否则重扫会把「本次改动」清零。
        val seen = fresh.flatMap { snap -> snap.modules.map { keyOf(snap.providerId, it.id) to it.enabled } }
        baseline = seen.toMap() + baseline
        loading = false
    }

    LaunchedEffect(Unit) { reload() }

    fun replaceModule(providerId: String, module: FrameworkModule) {
        snapshots = snapshots.map { snap ->
            if (snap.providerId != providerId) snap
            else snap.copy(modules = snap.modules.map { if (it.id == module.id) module else it })
        }
    }

    fun perform(provider: FrameworkProvider, module: FrameworkModule, action: ModuleAction) {
        val moduleKey = keyOf(provider.id, module.id)
        val confirmKey = "$moduleKey/${action.name}"
        if (needsConfirm(module, action) && armedKey != confirmKey) {
            armedKey = confirmKey
            notice = Notice(context.getString(R.string.fm_confirm_action, action.label, module.name), NoticeTone.WARNING)
            return
        }
        armedKey = null
        busyKey = moduleKey
        scope.launch {
            val outcome = withContext(Dispatchers.IO) {
                runCatching { provider.perform(context, module.id, action) }
                    .getOrElse { FrameworkActionOutcome(false, context.getString(R.string.fm_action_error, it.message)) }
            }
            outcome.updatedModule?.let { replaceModule(provider.id, it) }
            notice = Notice(
                outcome.message,
                when {
                    outcome.success && outcome.verified -> NoticeTone.SUCCESS
                    outcome.success -> NoticeTone.INFO
                    else -> NoticeTone.ERROR
                },
            )
            busyKey = null
        }
    }

    val pendingCount = snapshots.sumOf { snap ->
        snap.modules.count { module ->
            val changed = baseline[keyOf(snap.providerId, module.id)]?.let { it != module.enabled } ?: false
            changed || module.isPending()
        }
    }

    fun reboot() {
        if (armedKey != REBOOT_KEY) {
            armedKey = REBOOT_KEY
            notice = Notice(context.getString(R.string.fm_confirm_reboot), NoticeTone.WARNING)
            return
        }
        armedKey = null
        scope.launch {
            val result = withContext(Dispatchers.IO) { FrameworkRootShell.run("svc power reboot || reboot") }
            if (!result.ok) notice = Notice(context.getString(R.string.fm_reboot_failed, FrameworkRootShell.describeFailure(result)), NoticeTone.ERROR)
        }
    }

    MiuixScaffoldPage(title = stringResource(R.string.route_framework_manager), onBack = onBack) {
        notice?.let { current ->
            item(key = "notice") { NoticeCard(current) { notice = null } }
        }

        if (pendingCount > 0) {
            item(key = "reboot") {
                GattaPreferenceGroup {
                    GattaArrowPreference(
                        title = if (armedKey == REBOOT_KEY) stringResource(R.string.fm_confirm_reboot_short) else stringResource(R.string.fm_reboot_to_apply),
                        summary = stringResource(R.string.fm_pending_hint, pendingCount),
                        onClick = ::reboot,
                    )
                }
            }
        }

        item(key = "overview-title") { GattaPreferenceGroupTitle(stringResource(R.string.fm_overview)) }
        item(key = "overview") {
            GattaPreferenceGroup {
                if (snapshots.isEmpty()) {
                    Text(
                        text = if (loading) stringResource(R.string.fm_scanning) else stringResource(R.string.fm_no_framework),
                        style = MiuixTheme.textStyles.body2,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        modifier = Modifier.padding(16.dp),
                    )
                }
                snapshots.forEachIndexed { index, snap ->
                    if (index > 0) GattaPreferenceDivider(hasLeading = false)
                    OverviewRow(snap)
                }
            }
        }

        item(key = "filter") {
            FilterRow(selected = filter, onSelect = { filter = it })
        }

        snapshots.forEach { snap ->
            val provider = FrameworkRegistry.byId(snap.providerId) ?: return@forEach
            if (!snap.installed && snap.modules.isEmpty()) return@forEach
            val visible = snap.modules.filter { module ->
                when (filter) {
                    ModuleFilter.ALL -> true
                    ModuleFilter.ENABLED -> module.enabled
                    ModuleFilter.DISABLED -> !module.enabled
                    ModuleFilter.PENDING -> module.isPending() ||
                        baseline[keyOf(snap.providerId, module.id)]?.let { it != module.enabled } == true
                }
            }

            item(key = "head-${snap.providerId}") {
                ProviderHeader(
                    snapshot = snap,
                    visibleCount = visible.size,
                    onOpenManager = {
                        scope.launch {
                            val outcome = withContext(Dispatchers.IO) {
                                runCatching { provider.openExternalManager(context) }
                                    .getOrElse { FrameworkActionOutcome(false, context.getString(R.string.fm_open_failed, it.message)) }
                            }
                            notice = Notice(outcome.message, if (outcome.success) NoticeTone.INFO else NoticeTone.ERROR)
                        }
                    },
                )
            }

            if (visible.isEmpty() && snap.modules.isNotEmpty()) {
                item(key = "empty-${snap.providerId}") {
                    Text(
                        text = stringResource(R.string.fm_no_filter_match),
                        style = MiuixTheme.textStyles.footnote1,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        modifier = Modifier.padding(horizontal = 28.dp, vertical = 4.dp),
                    )
                }
            }

            visible.forEach { module ->
                val moduleKey = keyOf(snap.providerId, module.id)
                item(key = "module-$moduleKey") {
                    ModuleCard(
                        module = module,
                        busy = busyKey == moduleKey,
                        anyBusy = busyKey != null,
                        armedAction = armedKey?.takeIf { it.startsWith("$moduleKey/") }
                            ?.substringAfterLast('/')
                            ?.let { name -> ModuleAction.entries.firstOrNull { it.name == name } },
                        expanded = moduleKey in expanded,
                        onToggleExpand = {
                            expanded = if (moduleKey in expanded) expanded - moduleKey else expanded + moduleKey
                        },
                        onAction = { action -> perform(provider, module, action) },
                    )
                }
            }
        }

        item(key = "probe-title") { GattaPreferenceGroupTitle(stringResource(R.string.fm_probe)) }
        item(key = "probe") { ProbePanel(probeState) }

        item(key = "actions") {
            GattaPreferenceGroupTitle(stringResource(R.string.fm_action))
            GattaPreferenceGroup {
                GattaArrowPreference(
                    title = if (loading) stringResource(R.string.fm_scanning) else stringResource(R.string.fm_rescan),
                    summary = stringResource(R.string.fm_rescan_sub),
                    enabled = !loading && busyKey == null,
                    onClick = {
                        armedKey = null
                        scope.launch { reload() }
                    },
                )
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

private const val REBOOT_KEY = "__reboot__"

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
private fun OverviewRow(snapshot: FrameworkSnapshot) {
    val enabled = snapshot.modules.count { it.enabled && !it.isPending() }
    val disabled = snapshot.modules.count { !it.enabled && !it.isPending() }
    val pending = snapshot.modules.count { it.isPending() }
    val statusColor = when {
        snapshot.error != null -> MiuixTheme.colorScheme.error
        snapshot.running -> StatusSuccess
        snapshot.installed -> StatusWarning
        else -> MiuixTheme.colorScheme.onSurfaceVariantSummary
    }
    val statusText = when {
        !snapshot.installed && snapshot.error != null -> stringResource(R.string.fm_read_failed)
        !snapshot.installed -> stringResource(R.string.onb_perm_not_installed)
        snapshot.running -> stringResource(R.string.terminal_daemon_running)
        else -> stringResource(R.string.fm_not_running)
    }

    Column(Modifier.fillMaxWidth().padding(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(10.dp).clip(CircleShape).background(statusColor))
            Spacer(Modifier.width(10.dp))
            Text(
                text = snapshot.displayName,
                style = MiuixTheme.textStyles.body1,
                color = MiuixTheme.colorScheme.onSurface,
            )
            if (snapshot.version.isNotBlank()) {
                Spacer(Modifier.width(8.dp))
                Text(
                    text = snapshot.version,
                    style = MiuixTheme.textStyles.footnote1,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
            } else {
                Spacer(Modifier.weight(1f))
            }
            Text(text = statusText, style = MiuixTheme.textStyles.footnote1, color = statusColor)
        }

        if (snapshot.modules.isNotEmpty()) {
            Spacer(Modifier.height(12.dp))
            SegmentBar(
                segments = listOf(
                    enabled to StatusSuccess,
                    disabled to MiuixTheme.colorScheme.onSurfaceVariantSummary.copy(alpha = 0.35f),
                    pending to StatusWarning,
                ),
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text = stringResource(R.string.fm_summary, snapshot.modules.size, enabled, disabled, pending),
                style = MiuixTheme.textStyles.footnote1,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
        }

        snapshot.error?.let { error ->
            Spacer(Modifier.height(8.dp))
            Text(text = error, style = MiuixTheme.textStyles.footnote1, color = MiuixTheme.colorScheme.error)
        }
    }
}

/** 按数量比例分段的横条；全部为 0 时画一条灰底。 */
@Composable
private fun SegmentBar(segments: List<Pair<Int, Color>>) {
    val shown = segments.filter { it.first > 0 }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(8.dp)
            .clip(RoundedCornerShape(4.dp))
            .background(MiuixTheme.colorScheme.surfaceContainerHigh),
    ) {
        shown.forEach { (count, color) ->
            Box(Modifier.weight(count.toFloat()).height(8.dp).background(color))
        }
    }
}

@Composable
private fun FilterRow(selected: ModuleFilter, onSelect: (ModuleFilter) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        ModuleFilter.entries.forEach { option ->
            GattaChoiceChip(
                text = stringResource(option.labelRes),
                selected = option == selected,
                onClick = { onSelect(option) },
            )
        }
    }
}

@Composable
private fun ProviderHeader(
    snapshot: FrameworkSnapshot,
    visibleCount: Int,
    onOpenManager: () -> Unit,
) {
    val count = if (visibleCount == snapshot.modules.size) "${snapshot.modules.size}"
    else "$visibleCount / ${snapshot.modules.size}"
    GattaPreferenceGroupTitle(stringResource(R.string.fm_module_group, snapshot.displayName, count))

    val reason = snapshot.readOnlyReason
    val managerLabel = snapshot.externalManagerLabel
    if (reason != null || managerLabel != null) {
        GattaPreferenceGroup {
            if (reason != null) {
                Text(
                    text = reason,
                    style = MiuixTheme.textStyles.footnote1,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    modifier = Modifier.padding(16.dp),
                )
            }
            if (reason != null && managerLabel != null) GattaPreferenceDivider(hasLeading = false)
            if (managerLabel != null) {
                GattaArrowPreference(title = managerLabel, onClick = onOpenManager)
            }
        }
    }
}

@Composable
private fun ModuleCard(
    module: FrameworkModule,
    busy: Boolean,
    anyBusy: Boolean,
    armedAction: ModuleAction?,
    expanded: Boolean,
    onToggleExpand: () -> Unit,
    onAction: (ModuleAction) -> Unit,
) {
    val toggleAction = module.actions.firstOrNull { it == ModuleAction.ENABLE || it == ModuleAction.DISABLE }
    val otherActions = module.actions.filter { it != toggleAction }
    val controlsEnabled = !anyBusy

    GattaPreferenceGroup {
        Column(Modifier.fillMaxWidth().padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        text = module.name,
                        style = MiuixTheme.textStyles.body1,
                        color = if (module.enabled) MiuixTheme.colorScheme.onSurface
                        else MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val meta = listOf(
                        module.version,
                        module.author,
                        module.id.takeIf { it != module.name }.orEmpty(),
                    ).filter { it.isNotBlank() }.joinToString(" · ")
                    if (meta.isNotBlank()) {
                        Text(
                            text = meta,
                            style = MiuixTheme.textStyles.footnote1,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Spacer(Modifier.width(12.dp))
                when {
                    busy -> Text(
                        text = stringResource(R.string.status_processing),
                        style = MiuixTheme.textStyles.footnote1,
                        color = MiuixTheme.colorScheme.primary,
                    )
                    toggleAction != null -> GattaSwitch(
                        checked = module.enabled,
                        enabled = controlsEnabled,
                        onCheckedChange = { onAction(toggleAction) },
                    )
                    else -> StatePill(
                        text = if (module.enabled) stringResource(R.string.page_enabled_25d284) else stringResource(R.string.page_not_enabled_8bb38e),
                        tint = if (module.enabled) StatusSuccess else MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                }
            }

            if (module.flags.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    ModuleFlag.entries.filter { it in module.flags }.forEach { flag ->
                        StatePill(text = flag.label, tint = flagTint(flag))
                    }
                }
            }

            if (armedAction == toggleAction && toggleAction != null) {
                Spacer(Modifier.height(6.dp))
                Text(
                    text = stringResource(R.string.fm_core_confirm, toggleAction.label),
                    style = MiuixTheme.textStyles.footnote1,
                    color = StatusWarning,
                )
            }

            if (module.description.isNotBlank()) {
                Spacer(Modifier.height(8.dp))
                Text(
                    text = module.description,
                    style = MiuixTheme.textStyles.footnote1,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    maxLines = if (expanded) Int.MAX_VALUE else 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.clickable(onClick = onToggleExpand),
                )
            }

            val scopeList = module.scope
            if (scopeList != null) {
                Spacer(Modifier.height(8.dp))
                Text(
                    text = if (expanded) stringResource(R.string.fm_scope_collapse, scopeList.size) else stringResource(R.string.fm_scope_expand, scopeList.size),
                    style = MiuixTheme.textStyles.footnote1,
                    color = MiuixTheme.colorScheme.primary,
                    modifier = Modifier.clickable(onClick = onToggleExpand),
                )
                if (expanded) {
                    if (scopeList.isEmpty()) {
                        Text(
                            text = stringResource(R.string.fm_no_apps_selected),
                            style = MiuixTheme.textStyles.footnote1,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                    }
                    scopeList.forEach { app ->
                        Text(
                            text = "· $app",
                            style = MiuixTheme.textStyles.footnote1,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                    }
                }
            }

            if (otherActions.isNotEmpty() && !busy) {
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    otherActions.forEach { action ->
                        GattaTextButton(
                            text = if (armedAction == action) stringResource(R.string.fm_confirm_label, action.label) else action.label,
                            enabled = controlsEnabled,
                            onClick = { onAction(action) },
                        )
                    }
                }
            }
        }
    }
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
private fun flagTint(flag: ModuleFlag): Color = when (flag) {
    ModuleFlag.REMOVE_PENDING -> MiuixTheme.colorScheme.error
    ModuleFlag.UPDATE_PENDING, ModuleFlag.INSTALL_PENDING -> StatusWarning
    ModuleFlag.CRITICAL -> Color(0xFFFF7700)
    ModuleFlag.ZYGISK -> MiuixTheme.colorScheme.primary
    ModuleFlag.SKIP_MOUNT, ModuleFlag.WEB_UI, ModuleFlag.HAS_ACTION ->
        MiuixTheme.colorScheme.onSurfaceVariantSummary
}
