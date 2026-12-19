package io.gatta.core.ui.components

import android.os.SystemClock
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Language
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.gatta.core.R
import io.gatta.core.agent.browser.BrowserSessionSnapshot
import io.gatta.core.agent.overlay.toolDisplayName
import io.gatta.core.agent.subagent.AgentSubagentToolCatalog
import io.gatta.core.agent.subagent.SubagentActivitySnapshot
import io.gatta.core.ui.model.ToolActivityMessageUi
import io.gatta.core.ui.model.ToolActivityStatusUi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text

/**
 * 独立出现的工具调用条（工作过程外部或浮层中）：使用精密仪器风执行磁带卡片包裹。
 */
@Composable
internal fun ToolActivityInline(
    message: ToolActivityMessageUi,
    onOpenBrowser: () -> Unit,
    showBrowserShortcut: Boolean,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
) {
    if (compact) {
        ToolActivityRow(message, onOpenBrowser, showBrowserShortcut, modifier)
        return
    }
    val palette = LocalInstrumentPalette.current
    val running = message.status == ToolActivityStatusUi.Running
    val failed = message.status == ToolActivityStatusUi.Failed
    val shape = RoundedCornerShape(16.dp)
    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 4.dp)
            .instrumentSurface(
                shape = shape,
                elevation = InstrumentElevation.Raised,
                borderColor = when {
                    running -> palette.accent.copy(alpha = 0.55f)
                    failed -> palette.accent.copy(alpha = 0.45f)
                    else -> null
                },
            ),
    ) {
        Box(modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)) {
            ToolActivityRow(message, onOpenBrowser, showBrowserShortcut)
        }
        InstrumentHairlineSweep(
            active = running,
            modifier = Modifier.align(Alignment.TopCenter),
        )
    }
}

/**
 * 极简仪器风单条工具执行磁带（用于 InstrumentWorkProcess 时间线内及独立磁带中）：
 * - 左侧等宽领域标徽（ROOT / PC_ACT / SHELL / FILE / WEB / MCP / TOOL）
 * - 中部紧凑命令/参数摘要与单行结论
 * - 右侧等宽状态遥测（RUN 4s / OK / ERR）与平滑旋转指示箭头
 * - 执行中自带实时迷你终端；展开后呈现可复制命令块与语义高亮日志输出
 */
@Composable
internal fun ToolActivityRow(
    message: ToolActivityMessageUi,
    onOpenBrowser: () -> Unit,
    showBrowserShortcut: Boolean,
    modifier: Modifier = Modifier,
    showTitle: Boolean = true,
) {
    val running = message.status == ToolActivityStatusUi.Running
    val elapsedSeconds = rememberRunningSeconds(message.id, running)
    if (message.toolName == AgentSubagentToolCatalog.TOOL_NAME) {
        val snapshot = remember(message.command, message.argumentsSummary, message.resultSummary, message.status) {
            SubagentActivitySnapshot.decode(message.command) ?: SubagentActivitySnapshot(
                subagentType = message.argumentsSummary.substringBefore(" · ").ifBlank { "subagent" },
                description = message.argumentsSummary.substringAfter(" · ", message.argumentsSummary),
                status = when (message.status) {
                    ToolActivityStatusUi.Running -> SubagentActivitySnapshot.STATUS_RUNNING
                    ToolActivityStatusUi.Failed -> SubagentActivitySnapshot.STATUS_FAILED
                    else -> SubagentActivitySnapshot.STATUS_COMPLETED
                },
                output = message.resultSummary.orEmpty(),
            )
        }
        SubagentActivityRow(
            message = message,
            snapshot = snapshot,
            elapsedSeconds = elapsedSeconds,
            modifier = modifier,
        )
        return
    }

    val palette = LocalInstrumentPalette.current
    var expanded by rememberSaveable(message.id) { mutableStateOf(false) }
    val browser = LocalAgentBrowserSession.current
    val browserSnapshot = if (showBrowserShortcut && browser != null) {
        browser.snapshots.collectAsState().value
    } else {
        null
    }
    val failed = message.status == ToolActivityStatusUi.Failed
    val succeeded = message.status == ToolActivityStatusUi.Success
    val title = message.argumentsSummary.ifBlank { toolDisplayName(message.toolName) }
    val outcome = remember(message.status, message.resultSummary) { message.outcomeLine() }
    val browserLine = browserSnapshot?.let { snapshot ->
        when {
            snapshot.isLoading -> stringResource(R.string.tool_browser_loading, snapshot.progress)
            snapshot.host.isNotBlank() && snapshot.title.isNotBlank() -> "${snapshot.host} · ${snapshot.title}"
            snapshot.host.isNotBlank() -> snapshot.host
            else -> null
        }
    }
    val subtitle = browserLine ?: outcome
    val resultDetail = message.resultSummary?.trim()?.takeIf { it.isNotEmpty() && it != outcome }
    val hasDetail = !message.command.isNullOrBlank() || resultDetail != null || showBrowserShortcut

    val badge = remember(message.toolName, message.command) { toolDomainBadge(message.toolName, message.command) }
    val chevronRot by animateFloatAsState(
        targetValue = if (expanded) 90f else 0f,
        animationSpec = tween(180, easing = InstrumentMotion.Emphasized),
        label = "tool_row_chevron",
    )

    val durationLabel = remember(message.durationMs) { formatToolDuration(message.durationMs) }
    val statusText = when {
        running && elapsedSeconds != null && elapsedSeconds >= RUNNING_TIMER_THRESHOLD_SECONDS -> "RUN ${elapsedSeconds}s"
        running -> "RUN"
        failed -> if (durationLabel != null) "ERR · $durationLabel" else "ERR"
        succeeded -> if (durationLabel != null) "OK · $durationLabel" else "OK"
        else -> "--"
    }
    val statusColor = when {
        running -> palette.accent
        failed -> StatusError
        succeeded -> palette.ok
        else -> palette.textMuted
    }

    val shape = RoundedCornerShape(10.dp)
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(if (running || expanded) palette.surface.copy(alpha = 0.72f) else Color.Transparent)
            .then(
                if (running) {
                    Modifier.border(0.75.dp, palette.accent.copy(alpha = 0.55f), shape)
                } else if (expanded) {
                    Modifier.border(0.5.dp, palette.lineSubtle, shape)
                } else {
                    Modifier
                },
            ),
    ) {
        if (running) {
            InstrumentHairlineSweep(active = true)
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 38.dp)
                .then(if (hasDetail) Modifier.clickable { expanded = !expanded } else Modifier)
                .padding(horizontal = 6.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            // 领域等宽徽章
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(4.dp))
                    .background(
                        when {
                            running -> palette.accent
                            failed -> palette.accentSoft
                            else -> palette.surface
                        },
                    )
                    .border(
                        width = 0.5.dp,
                        color = when {
                            running -> palette.accent
                            failed -> palette.accent.copy(alpha = 0.45f)
                            else -> palette.lineSubtle
                        },
                        shape = RoundedCornerShape(4.dp),
                    )
                    .padding(horizontal = 5.dp, vertical = 2.dp),
            ) {
                Text(
                    text = badge,
                    style = InstrumentType.monoBadge.copy(fontSize = 8.5.sp),
                    color = when {
                        running -> Color.White
                        failed -> palette.accent
                        else -> palette.textSecondary
                    },
                    maxLines = 1,
                )
            }

            // 标题与单行摘要
            Column(modifier = Modifier.weight(1f)) {
                if (showTitle) {
                    Text(
                        text = title,
                        style = InstrumentType.monoBody.copy(
                            fontSize = 11.5.sp,
                            fontWeight = if (running) FontWeight.SemiBold else FontWeight.Medium,
                        ),
                        color = if (running) palette.textPrimary else palette.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (subtitle != null) {
                    Text(
                        text = subtitle,
                        style = InstrumentType.monoCaption.copy(fontSize = 10.sp),
                        color = if (failed) palette.accent else palette.textMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = if (showTitle) 1.dp else 0.dp),
                    )
                }
            }

            // 右侧状态标签 + 展开箭头
            Text(
                text = statusText,
                style = InstrumentType.monoBadge.copy(fontSize = 9.sp),
                color = statusColor,
                maxLines = 1,
            )

            if (hasDetail) {
                Icon(
                    imageVector = Icons.Rounded.ChevronRight,
                    contentDescription = stringResource(
                        if (expanded) R.string.tool_details_collapse else R.string.tool_details_expand,
                    ),
                    tint = palette.textMuted,
                    modifier = Modifier
                        .size(14.dp)
                        .graphicsLayer { rotationZ = chevronRot },
                )
            }
        }

        // 运行中的迷你终端（仅命令非空且未手动展开完整详情时展示）
        AnimatedVisibility(
            visible = running && !expanded && !message.command.isNullOrBlank(),
            enter = InstrumentMotion.expandVertical(),
            exit = InstrumentMotion.collapseVertical(),
        ) {
            MiniTerminal(
                command = message.command.orEmpty(),
                output = message.resultSummary,
                running = true,
                modifier = Modifier.padding(start = 6.dp, end = 6.dp, bottom = 6.dp),
            )
        }

        AnimatedVisibility(
            visible = expanded,
            enter = InstrumentMotion.expandVertical(),
            exit = InstrumentMotion.collapseVertical(),
        ) {
            ToolActivityDetail(
                message = message,
                browserSnapshot = browserSnapshot,
                showBrowserShortcut = showBrowserShortcut,
                onOpenBrowser = onOpenBrowser,
            )
        }
    }
}

/**
 * 连续同类工具调用批次磁带：紧凑徽章 + 调用次数标尺，展开后以 1dp 竖轨串联子调用。
 */
@Composable
internal fun ToolGroupRow(
    group: AgentWorkStep.ToolGroup,
    onOpenBrowser: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalInstrumentPalette.current
    var expanded by rememberSaveable(group.key) { mutableStateOf(false) }
    val running = group.running
    val latest = group.calls.last()
    val badge = remember(group.toolName) { toolDomainBadge(group.toolName, latest.command) }
    val chevronRot by animateFloatAsState(
        targetValue = if (expanded) 90f else 0f,
        animationSpec = tween(180, easing = InstrumentMotion.Emphasized),
        label = "tool_group_chevron",
    )

    val title = toolDisplayName(group.toolName)
    val countBadge = "×${group.calls.size}"
    val totalDurationMs = remember(group.calls) {
        group.calls.mapNotNull { it.durationMs }.takeIf { it.isNotEmpty() }?.sum()
    }
    val firstFailureOutcome = remember(group.calls) {
        group.calls.firstOrNull { it.status == ToolActivityStatusUi.Failed }?.outcomeLine()
    }
    val subtitle = when {
        running -> latest.argumentsSummary.takeIf(String::isNotBlank)
        group.failedCount > 0 -> {
            val base = pluralStringResource(R.plurals.work_summary_failed, group.failedCount, group.failedCount)
            if (!firstFailureOutcome.isNullOrBlank()) "$base · $firstFailureOutcome" else base
        }
        else -> {
            val duration = formatToolDuration(totalDurationMs)
            val lastOutcome = latest.outcomeLine()
            listOfNotNull(lastOutcome, duration?.let { "共 $it" })
                .joinToString(" · ")
                .ifBlank { pluralStringResource(R.plurals.tool_group_calls, group.calls.size, group.calls.size) }
        }
    }

    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 38.dp)
                .clip(RoundedCornerShape(10.dp))
                .clickable { expanded = !expanded }
                .padding(horizontal = 6.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(4.dp))
                    .background(if (running) palette.accent else palette.surface)
                    .border(0.5.dp, if (running) palette.accent else palette.lineSubtle, RoundedCornerShape(4.dp))
                    .padding(horizontal = 5.dp, vertical = 2.dp),
            ) {
                Text(
                    text = badge,
                    style = InstrumentType.monoBadge.copy(fontSize = 8.5.sp),
                    color = if (running) Color.White else palette.textSecondary,
                )
            }

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = InstrumentType.monoBody.copy(
                        fontSize = 11.5.sp,
                        fontWeight = if (running) FontWeight.SemiBold else FontWeight.Medium,
                    ),
                    color = if (running) palette.textPrimary else palette.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (subtitle != null) {
                    Text(
                        text = subtitle,
                        style = InstrumentType.monoCaption.copy(fontSize = 10.sp),
                        color = if (!running && group.failedCount > 0) palette.accent else palette.textMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            Text(
                text = countBadge,
                style = InstrumentType.monoBadge.copy(fontSize = 9.sp),
                color = when {
                    running -> palette.accent
                    group.failedCount > 0 -> palette.accent
                    else -> palette.ok
                },
                modifier = Modifier
                    .clip(RoundedCornerShape(5.dp))
                    .background(palette.surface)
                    .border(0.5.dp, palette.lineSubtle, RoundedCornerShape(5.dp))
                    .padding(horizontal = 5.dp, vertical = 2.dp),
            )

            Icon(
                imageVector = Icons.Rounded.ChevronRight,
                contentDescription = stringResource(
                    if (expanded) R.string.tool_details_collapse else R.string.tool_details_expand,
                ),
                tint = palette.textMuted,
                modifier = Modifier
                    .size(14.dp)
                    .graphicsLayer { rotationZ = chevronRot },
            )
        }

        AnimatedVisibility(
            visible = expanded,
            enter = InstrumentMotion.expandVertical(),
            exit = InstrumentMotion.collapseVertical(),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 10.dp, bottom = 4.dp)
                    .drawBehind {
                        drawLine(
                            color = palette.lineSubtle,
                            start = Offset(2.5.dp.toPx(), 6.dp.toPx()),
                            end = Offset(2.5.dp.toPx(), size.height - 6.dp.toPx()),
                            strokeWidth = 1.dp.toPx(),
                        )
                    },
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                group.calls.forEach { call ->
                    Row(verticalAlignment = Alignment.Top) {
                        Box(
                            modifier = Modifier
                                .padding(top = 15.dp, end = 8.dp)
                                .size(5.dp)
                                .clip(CircleShape)
                                .background(
                                    when (call.status) {
                                        ToolActivityStatusUi.Running -> palette.accent
                                        ToolActivityStatusUi.Failed -> palette.accent
                                        ToolActivityStatusUi.Success -> palette.ok
                                        ToolActivityStatusUi.Unknown -> palette.textMuted
                                    },
                                ),
                        )
                        ToolActivityRow(
                            message = call,
                            onOpenBrowser = onOpenBrowser,
                            showBrowserShortcut = false,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ToolActivityDetail(
    message: ToolActivityMessageUi,
    browserSnapshot: BrowserSessionSnapshot?,
    showBrowserShortcut: Boolean,
    onOpenBrowser: () -> Unit,
) {
    val palette = LocalInstrumentPalette.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 6.dp, end = 6.dp, top = 2.dp, bottom = 8.dp),
        verticalArrangement = Arrangement.spacedBy(7.dp),
    ) {
        if (!message.command.isNullOrBlank()) {
            ToolCommandBlock(command = message.command, context = message.argumentsSummary)
        }
        val result = message.resultSummary?.takeIf(String::isNotBlank)
        if (result != null) {
            val isError = message.status == ToolActivityStatusUi.Failed
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(palette.code)
                    .border(
                        width = 0.5.dp,
                        color = if (isError) palette.accent.copy(alpha = 0.45f) else palette.lineSubtle,
                        shape = RoundedCornerShape(10.dp),
                    )
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Text(
                    text = if (isError) "STDERR / ERROR" else "OUTPUT",
                    style = InstrumentType.monoBadge.copy(fontSize = 8.5.sp),
                    color = if (isError) palette.accent else palette.textMuted,
                )
                SelectionContainer {
                    Text(
                        text = result,
                        style = InstrumentType.monoCaption.copy(
                            fontSize = 11.sp,
                            lineHeight = 16.sp,
                        ),
                        color = if (isError) palette.accent else palette.textSecondary,
                        maxLines = MAX_RESULT_LINES,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        if (showBrowserShortcut) {
            browserSnapshot?.takeIf { it.available }?.let { snapshot ->
                BrowserPagePreview(snapshot = snapshot)
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                InstrumentSecondaryButton(
                    text = stringResource(R.string.ui_open_current_browser_58358e),
                    accentText = true,
                    onClick = onOpenBrowser,
                )
            }
        }
    }
}

internal fun formatToolDuration(durationMs: Long?): String? {
    if (durationMs == null || durationMs < 200L) return null
    return when {
        durationMs < 1_000L -> "${durationMs}ms"
        durationMs < 60_000L -> String.format(java.util.Locale.US, "%.1fs", durationMs / 1_000f).replace(".0s", "s")
        else -> "${durationMs / 60_000L}m ${(durationMs % 60_000L) / 1_000L}s"
    }
}

internal fun toolDomainBadge(toolName: String, command: String?): String {
    val name = toolName.lowercase()
    val cmd = command.orEmpty().lowercase()
    return when {
        name.contains("pc_") || name.startsWith("pc") -> "PC_ACT"
        name.contains("root") || name.contains("privilege") || name.contains("partition") ||
            name.contains("selinux") || cmd.startsWith("su ") -> "ROOT"
        name in setOf("terminal", "terminal_job", "terminal_daemon", "run_command") -> "SHELL"
        name.contains("file") || name.contains("read_") || name.contains("write_") ||
            name.contains("edit_") || name.contains("glob") || name.contains("grep") ||
            name.contains("directory") -> "FILE"
        name.contains("browser") || name.contains("web") || name.contains("onion") -> "WEB"
        name.contains("mcp") || name.startsWith("mcp__") -> "MCP"
        name.contains("memory") || name.contains("knowledge") -> "MEM"
        name.contains("screen") || name.contains("tap") || name.contains("swipe") ||
            name.contains("scroll") -> "GUI"
        else -> "TOOL"
    }
}

@Composable
private fun rememberRunningSeconds(id: String, running: Boolean): Int? {
    if (!running) return null
    val startedAt = rememberSaveable(id) { SystemClock.elapsedRealtime() }
    var seconds by remember(id) { mutableIntStateOf(0) }
    LaunchedEffect(id, startedAt) {
        while (true) {
            seconds = ((SystemClock.elapsedRealtime() - startedAt) / 1_000).toInt()
            delay(1_000)
        }
    }
    return seconds
}

private const val RUNNING_TIMER_THRESHOLD_SECONDS = 2
private const val MAX_RESULT_LINES = 14

@Composable
private fun BrowserPagePreview(
    snapshot: BrowserSessionSnapshot,
    modifier: Modifier = Modifier,
) {
    val palette = LocalInstrumentPalette.current
    val browser = LocalAgentBrowserSession.current ?: return
    var preview by remember(snapshot.url) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(browser, snapshot.url, snapshot.isLoading) {
        while (true) {
            val image = withContext(Dispatchers.IO) {
                browser.capturePreview()?.let { decodeDataUrlBitmap(it.dataUrl) }
            }
            if (image != null) preview = image
            delay(if (snapshot.isLoading) 1_200L else 4_000L)
        }
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(palette.code)
            .border(0.5.dp, palette.lineSubtle, RoundedCornerShape(10.dp)),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(6.dp)
                    .clip(CircleShape)
                    .background(if (snapshot.isLoading) palette.accent else palette.ok),
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = snapshot.host.ifBlank { snapshot.displayUrl },
                style = InstrumentType.monoCaption,
                color = palette.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        val image = preview
        if (image != null) {
            Image(
                bitmap = image,
                contentDescription = stringResource(R.string.tool_browser_preview),
                modifier = Modifier.fillMaxWidth(),
                contentScale = ContentScale.FillWidth,
            )
        } else {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(60.dp),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Language,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                    tint = palette.textMuted,
                )
            }
        }
        Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp)) {
            if (snapshot.title.isNotBlank()) {
                Text(
                    text = snapshot.title,
                    style = InstrumentType.monoBody,
                    color = palette.textPrimary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (snapshot.displayUrl.isNotBlank()) {
                Text(
                    text = snapshot.displayUrl,
                    style = InstrumentType.monoCaption,
                    color = palette.textMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun ToolCommandBlock(
    command: String,
    context: String,
    modifier: Modifier = Modifier,
) {
    val palette = LocalInstrumentPalette.current
    val haptic = LocalHapticFeedback.current
    @Suppress("DEPRECATION")
    val clipboardManager = LocalClipboardManager.current
    var copied by remember(command) { mutableStateOf(false) }
    LaunchedEffect(copied) {
        if (copied) {
            delay(1_400)
            copied = false
        }
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(palette.code)
            .border(0.75.dp, palette.lineSubtle, RoundedCornerShape(10.dp)),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 10.dp, end = 8.dp, top = 6.dp, bottom = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = context.ifBlank { stringResource(R.string.shell_command) }.uppercase(),
                style = InstrumentType.monoBadge.copy(fontSize = 8.5.sp),
                color = palette.textMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(8.dp))
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .background(if (copied) palette.ok.copy(alpha = 0.16f) else palette.surface)
                    .clickable {
                        @Suppress("DEPRECATION")
                        clipboardManager.setText(AnnotatedString(command))
                        haptic.performHapticFeedback(HapticFeedbackType.Confirm)
                        copied = true
                    }
                    .padding(horizontal = 7.dp, vertical = 3.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Icon(
                    imageVector = if (copied) Icons.Rounded.Check else Icons.Rounded.ContentCopy,
                    contentDescription = stringResource(if (copied) R.string.copy_copied else R.string.copy_command),
                    modifier = Modifier.size(11.dp),
                    tint = if (copied) palette.ok else palette.textSecondary,
                )
                Text(
                    text = if (copied) "COPIED" else "COPY",
                    style = InstrumentType.monoBadge.copy(fontSize = 8.5.sp),
                    color = if (copied) palette.ok else palette.textSecondary,
                )
            }
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(0.5.dp)
                .background(palette.lineSubtle),
        )
        SelectionContainer {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 10.dp, vertical = 9.dp),
            ) {
                Text(
                    text = "$ ",
                    style = InstrumentType.monoBody.copy(fontSize = 11.5.sp),
                    color = palette.accent,
                )
                Text(
                    text = command,
                    style = InstrumentType.monoBody.copy(fontSize = 11.5.sp),
                    color = palette.textPrimary,
                )
            }
        }
    }
}

/**
 * 极简仪器风实时迷你终端：适配 INK / PAPER / VEIL 三态表皮，带朱红提示符与闪烁光标。
 */
@Composable
private fun MiniTerminal(
    command: String,
    output: String?,
    running: Boolean,
    modifier: Modifier = Modifier,
) {
    val palette = LocalInstrumentPalette.current
    var typed by remember(command, running) { mutableIntStateOf(if (running) 0 else command.length) }
    LaunchedEffect(command, running) {
        if (!running) {
            typed = command.length
            return@LaunchedEffect
        }
        typed = 0
        while (typed < command.length) {
            delay(28L)
            typed = (typed + 2).coerceAtMost(command.length)
        }
    }

    val blinkAlpha = if (running && typed >= command.length) {
        val blinkTransition = rememberInfiniteTransition(label = "term-cursor")
        blinkTransition.animateFloat(
            initialValue = 1f,
            targetValue = 0f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 420, easing = LinearEasing),
                repeatMode = RepeatMode.Reverse,
            ),
            label = "cursor-alpha",
        )
    } else {
        null
    }

    val lines = remember(output) {
        output?.takeIf { it.isNotBlank() }
            ?.lines()
            ?.filter { it.isNotBlank() }
            ?.takeLast(8)
            .orEmpty()
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(palette.code)
            .border(0.5.dp, palette.lineSubtle, RoundedCornerShape(10.dp))
            .padding(horizontal = 10.dp, vertical = 8.dp),
    ) {
        Row(modifier = Modifier.fillMaxWidth()) {
            Text(
                text = "$ ",
                style = InstrumentType.monoBody.copy(fontSize = 11.sp, fontWeight = FontWeight.Bold),
                color = palette.accent,
            )
            Text(
                text = command.take(typed),
                style = InstrumentType.monoBody.copy(fontSize = 11.sp),
                color = palette.textPrimary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            if (blinkAlpha != null) {
                Text(
                    text = "▌",
                    style = InstrumentType.monoBody.copy(fontSize = 11.sp),
                    color = palette.accent,
                    modifier = Modifier.graphicsLayer { alpha = blinkAlpha.value },
                )
            }
        }
        lines.forEach { line ->
            Text(
                text = line,
                style = InstrumentType.monoCaption.copy(fontSize = 10.5.sp, lineHeight = 15.sp),
                color = when {
                    line.contains("error", true) || line.contains("failed", true) -> palette.accent
                    line.contains("ok", true) || line.contains("success", true) -> palette.ok
                    else -> palette.textSecondary
                },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
            )
        }
    }
}
