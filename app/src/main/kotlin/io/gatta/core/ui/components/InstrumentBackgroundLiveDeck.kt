package io.gatta.core.ui.components

import io.gatta.core.AppStrings
import io.gatta.core.R
import androidx.compose.ui.res.stringResource
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.gatta.core.agent.runtime.BackgroundLiveMonitorHub
import io.gatta.core.agent.subagent.SubagentActivitySnapshot
import io.gatta.core.agent.subagent.SubagentTaskRuntime
import io.gatta.core.agent.terminal.TerminalRuntime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.overlay.OverlayBottomSheet

/**
 * 主对话界面「后台实况停机坪」：
 * - 实时展示正在运行（及刚结束）的异步智能体与异步终端命令；
 * - 异步智能体点击即开全量步骤时间线抽屉（SubagentInspectorContent），可实时看思考与工具调用；
 * - 异步命令支持原地展开滚动日志尾流、一键复制或强停。
 */
@Composable
internal fun InstrumentBackgroundLiveDeck(
    conversationId: String?,
    modifier: Modifier = Modifier,
) {
    val allSubagents by BackgroundLiveMonitorHub.subagents.collectAsState()
    val allJobs by BackgroundLiveMonitorHub.jobs.collectAsState()

    val visibleSubagents = remember(allSubagents, conversationId) {
        if (conversationId.isNullOrBlank()) {
            allSubagents
        } else {
            allSubagents.filter {
                it.conversationKey == conversationId ||
                    it.conversationKey.isBlank() ||
                    it.conversationKey.startsWith("run:")
            }
        }
    }

    // 每显示一条就用 1 秒节拍自己算过期，不依赖后台再推一次事件。
    var tickMs by remember { mutableLongStateOf(0L) }
    val expiredAfterMs = 18_000L
    val visibleJobs = remember(allJobs, conversationId, tickMs) {
        val now = System.currentTimeMillis()
        allJobs.filter { job ->
            (conversationId.isNullOrBlank() || job.conversationKey == conversationId) &&
                (job.running || (job.completedAt != null && now - job.completedAt <= expiredAfterMs))
        }
    }
    val liveSubagents = remember(visibleSubagents, tickMs) {
        val now = System.currentTimeMillis()
        visibleSubagents.filter { item ->
            item.isRunning || (now - item.updatedAt <= expiredAfterMs)
        }
    }

    val hasAny = liveSubagents.isNotEmpty() || visibleJobs.isNotEmpty()
    LaunchedEffect(hasAny) {
        while (hasAny) {
            kotlinx.coroutines.delay(1_000)
            tickMs = System.currentTimeMillis()
        }
    }
    LaunchedEffect(conversationId) {
        BackgroundLiveMonitorHub.focusConversation(conversationId)
    }
    var inspectingTaskId by rememberSaveable { mutableStateOf<String?>(null) }
    val inspectingItem = remember(visibleSubagents, inspectingTaskId) {
        inspectingTaskId?.let { id -> visibleSubagents.firstOrNull { it.taskId == id } }
    }

    AnimatedVisibility(
        visible = hasAny,
        modifier = modifier,
        enter = fadeIn(tween(180)) + expandVertically(tween(220)),
        exit = fadeOut(tween(140)) + shrinkVertically(tween(180)),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            liveSubagents.forEach { item ->
                LiveSubagentStripCard(
                    item = item,
                    onInspect = { inspectingTaskId = item.taskId },
                )
            }
            if (liveSubagents.isEmpty() && visibleJobs.size > 1) {
                Text(
                    text = stringResource(R.string.chat_live_clear_all),
                    style = InstrumentType.monoCaption.copy(fontSize = 10.sp),
                    color = LocalInstrumentPalette.current.textMuted,
                    modifier = Modifier
                        .align(Alignment.End)
                        .clickable { BackgroundLiveMonitorHub.clearJobs() }
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                )
            }
            visibleJobs.forEach { job ->
                LiveBackgroundJobStripCard(
                    job = job,
                    onDismiss = { BackgroundLiveMonitorHub.dismissJob(job.jobId) },
                )
            }
        }
    }

    val target = inspectingItem
    OverlayBottomSheet(
        show = target != null,
        title = target?.title ?: AppStrings.get(R.string.ibld_000),
        onDismissRequest = { inspectingTaskId = null },
    ) {
        if (target != null) {
            val snapshot = target.snapshot ?: SubagentActivitySnapshot(
                subagentId = target.taskId,
                subagentType = target.subagentType,
                description = target.title,
                status = target.status,
                currentAction = target.currentAction,
            )
            val failed = target.status in setOf(
                SubagentActivitySnapshot.STATUS_FAILED,
                "timed_out",
                SubagentActivitySnapshot.STATUS_CANCELLED,
            )
            SubagentInspectorContent(
                snapshot = snapshot,
                running = target.isRunning,
                failed = failed,
            )
        }
    }
}

@Composable
private fun LiveSubagentStripCard(
    item: BackgroundLiveMonitorHub.LiveSubagentItem,
    onInspect: () -> Unit,
) {
    val palette = LocalInstrumentPalette.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val elapsedSec = rememberLiveElapsedSeconds(item.startedAt, item.isRunning)
    val pulseAlpha = rememberLiveDotPulse(item.isRunning)

    val failed = item.status in setOf(
        SubagentActivitySnapshot.STATUS_FAILED,
        "timed_out",
        SubagentActivitySnapshot.STATUS_CANCELLED,
    )
    val dotColor = when {
        item.isRunning -> palette.accent
        failed -> StatusError
        else -> palette.ok
    }
    val stepCount = item.snapshot?.steps?.size ?: 0
    val liveLine = item.currentAction.ifBlank {
        item.snapshot?.steps?.lastOrNull()?.title ?: if (item.isRunning) {
            stringResource(R.string.chat_live_running)
        } else {
            stringResource(R.string.chat_live_completed)
        }
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(palette.surface.copy(alpha = 0.94f))
            .border(
                width = 0.75.dp,
                color = if (item.isRunning) palette.accent.copy(alpha = 0.55f) else palette.lineStrong,
                shape = RoundedCornerShape(14.dp),
            )
            .clickable(onClick = onInspect)
            .padding(horizontal = 11.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(
            modifier = Modifier
                .size(7.dp)
                .graphicsLayer { alpha = pulseAlpha }
                .clip(CircleShape)
                .background(dotColor),
        )

        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(5.dp))
                        .background(if (item.isRunning) palette.accentSoft else palette.code)
                        .padding(horizontal = 5.dp, vertical = 1.dp),
                ) {
                    Text(
                        text = item.subagentType.uppercase(),
                        style = InstrumentType.monoBadge.copy(fontSize = 9.5.sp),
                        color = if (item.isRunning) palette.accent else palette.textSecondary,
                        maxLines = 1,
                    )
                }
                Text(
                    text = item.title,
                    style = InstrumentType.rowTitle.copy(fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold),
                    color = palette.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (stepCount > 0) {
                    Text(
                        text = "STEP $stepCount",
                        style = InstrumentType.monoCaption.copy(fontSize = 9.5.sp),
                        color = palette.textMuted,
                        maxLines = 1,
                    )
                }
                Text(
                    text = "${elapsedSec}s",
                    style = InstrumentType.monoCaption.copy(fontSize = 10.sp),
                    color = if (item.isRunning) palette.accent else palette.textMuted,
                    maxLines = 1,
                )
            }

            Text(
                text = liveLine,
                style = InstrumentType.monoCaption.copy(fontSize = 11.sp),
                color = if (failed && !item.isRunning) StatusError else palette.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        if (item.isRunning) {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(7.dp))
                    .background(StatusError.copy(alpha = 0.14f))
                    .clickable {
                        scope.launch(Dispatchers.IO) {
                            SubagentTaskRuntime.cancel(context, item.taskId)
                        }
                    }
                    .padding(horizontal = 7.dp, vertical = 4.dp),
                contentAlignment = Alignment.Center,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Stop,
                        contentDescription = stringResource(R.string.chat_live_stop_subagent),
                        modifier = Modifier.size(11.dp),
                        tint = StatusError,
                    )
                    Text(
                        text = "STOP",
                        style = InstrumentType.monoBadge.copy(fontSize = 9.5.sp),
                        color = StatusError,
                    )
                }
            }
        } else {
            Box(
                modifier = Modifier
                    .size(22.dp)
                    .clip(CircleShape)
                    .clickable { BackgroundLiveMonitorHub.dismissSubagent(item.taskId) },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = stringResource(R.string.chat_live_dismiss_tip),
                    modifier = Modifier.size(13.dp),
                    tint = palette.textMuted,
                )
            }
        }

        Icon(
            imageVector = Icons.Rounded.ChevronRight,
            contentDescription = stringResource(R.string.chat_live_inspect),
            modifier = Modifier.size(15.dp),
            tint = palette.textMuted,
        )
    }
}

@Composable
private fun LiveBackgroundJobStripCard(
    job: BackgroundLiveMonitorHub.LiveCommandItem,
    onDismiss: () -> Unit = {},
) {
    val palette = LocalInstrumentPalette.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    @Suppress("DEPRECATION")
    val clipboardManager = LocalClipboardManager.current

    var expanded by rememberSaveable(job.jobId) { mutableStateOf(false) }
    var copied by remember(job.jobId) { mutableStateOf(false) }
    val elapsedSec = rememberLiveElapsedSeconds(job.startedAt, job.running, job.completedAt)
    val pulseAlpha = rememberLiveDotPulse(job.running)

    LaunchedEffect(copied) {
        if (copied) {
            delay(1_200L)
            copied = false
        }
    }

    val failed = !job.running && job.status != "completed"
    val dotColor = when {
        job.running -> palette.accent
        failed -> StatusError
        else -> palette.ok
    }
    val bgRunningHint = stringResource(R.string.chat_live_bg_running_hint)
    val bgExitedFmt = stringResource(R.string.chat_live_bg_exited)
    val bgStatusFmt = stringResource(R.string.chat_live_bg_status)
    val lastLogLine = remember(
        job.logTail, job.running, job.status, job.exitCode,
        bgRunningHint, bgExitedFmt, bgStatusFmt,
    ) {
        job.logTail.lineSequence()
            .map { it.trim() }
            .lastOrNull { it.isNotEmpty() }
            ?: when {
                job.running -> bgRunningHint
                job.exitCode != null -> bgExitedFmt.format(job.exitCode)
                else -> bgStatusFmt.format(job.status)
            }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(palette.surface.copy(alpha = 0.94f))
            .border(
                width = 0.75.dp,
                color = if (job.running) palette.accent.copy(alpha = 0.55f) else palette.lineStrong,
                shape = RoundedCornerShape(14.dp),
            ),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { expanded = !expanded }
                .padding(horizontal = 11.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .graphicsLayer { alpha = pulseAlpha }
                    .clip(CircleShape)
                    .background(dotColor),
            )

            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(5.dp))
                            .background(if (job.running) palette.accentSoft else palette.code)
                            .padding(horizontal = 5.dp, vertical = 1.dp),
                    ) {
                        Text(
                            text = "ASYNC · ${job.environment.uppercase()}",
                            style = InstrumentType.monoBadge.copy(fontSize = 9.5.sp),
                            color = if (job.running) palette.accent else palette.textSecondary,
                            maxLines = 1,
                        )
                    }
                    Text(
                        text = job.description.ifBlank { job.jobId },
                        style = InstrumentType.rowTitle.copy(fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold),
                        color = palette.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    Text(
                        text = "${elapsedSec}s",
                        style = InstrumentType.monoCaption.copy(fontSize = 10.sp),
                        color = if (job.running) palette.accent else palette.textMuted,
                        maxLines = 1,
                    )
                }

                Text(
                    text = lastLogLine,
                    style = InstrumentType.monoCaption.copy(fontSize = 11.sp),
                    color = if (failed) StatusError else palette.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            if (job.running) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(7.dp))
                        .background(StatusError.copy(alpha = 0.14f))
                        .clickable {
                            scope.launch {
                                withContext(Dispatchers.IO) {
                                    TerminalRuntime.backgroundJobs(context).stop(job.jobId)
                                }
                            }
                        }
                        .padding(horizontal = 7.dp, vertical = 4.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(3.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Stop,
                            contentDescription = stringResource(R.string.chat_live_stop_job),
                            modifier = Modifier.size(11.dp),
                            tint = StatusError,
                        )
                        Text(
                            text = "STOP",
                            style = InstrumentType.monoBadge.copy(fontSize = 9.5.sp),
                            color = StatusError,
                        )
                    }
                }
            }

            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(7.dp))
                    .clickable { onDismiss() }
                    .padding(horizontal = 4.dp, vertical = 2.dp),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = stringResource(R.string.chat_live_dismiss_job),
                    modifier = Modifier.size(12.dp),
                    tint = palette.textMuted,
                )
            }

            ExpandChevron(
                expanded = expanded,
                contentDescription = if (expanded) stringResource(R.string.chat_live_collapse_output) else stringResource(R.string.chat_live_expand_output),
            )
        }

        AnimatedVisibility(
            visible = expanded,
            enter = fadeIn(tween(150)) + expandVertically(tween(180)),
            exit = fadeOut(tween(110)) + shrinkVertically(tween(150)),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 11.dp, end = 11.dp, bottom = 9.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(0.5.dp)
                        .background(palette.lineSubtle),
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = "${job.jobId} · ${job.identity.uppercase()}",
                        style = InstrumentType.monoCaption.copy(fontSize = 10.sp),
                        color = palette.textMuted,
                    )
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .clickable {
                                @Suppress("DEPRECATION")
                                clipboardManager.setText(AnnotatedString(job.logTail.ifBlank { job.command }))
                                copied = true
                            }
                            .padding(horizontal = 6.dp, vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Icon(
                            imageVector = if (copied) Icons.Rounded.Check else Icons.Rounded.ContentCopy,
                            contentDescription = stringResource(R.string.chat_live_copy_log),
                            modifier = Modifier.size(12.dp),
                            tint = if (copied) palette.ok else palette.textSecondary,
                        )
                        Text(
                            text = if (copied) "COPIED" else "COPY",
                            style = InstrumentType.monoBadge.copy(fontSize = 9.5.sp),
                            color = if (copied) palette.ok else palette.textSecondary,
                        )
                    }
                }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(9.dp))
                        .background(palette.code)
                        .border(0.5.dp, palette.lineSubtle, RoundedCornerShape(9.dp))
                        .padding(horizontal = 9.dp, vertical = 7.dp),
                ) {
                    SelectionContainer {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                text = "$ ${job.command}",
                                style = InstrumentType.monoBody.copy(fontSize = 11.sp),
                                color = palette.ok,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.horizontalScroll(rememberScrollState()),
                            )
                            val tailLines = remember(job.logTail) {
                                job.logTail.lines()
                                    .filter { it.isNotBlank() }
                                    .takeLast(10)
                                    .joinToString("\n")
                            }
                            if (tailLines.isNotBlank()) {
                                Text(
                                    text = tailLines,
                                    style = InstrumentType.monoBody.copy(
                                        fontSize = 11.sp,
                                        fontFamily = FontFamily.Monospace,
                                    ),
                                    color = palette.textPrimary,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun rememberLiveElapsedSeconds(
    startedAtMillis: Long,
    running: Boolean,
    completedAtMillis: Long? = null,
): Long {
    if (!running) {
        val end = completedAtMillis ?: System.currentTimeMillis()
        return ((end - startedAtMillis).coerceAtLeast(0L)) / 1_000L
    }
    var now by remember(startedAtMillis) { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(startedAtMillis, running) {
        while (running) {
            now = System.currentTimeMillis()
            delay(1_000L)
        }
    }
    return ((now - startedAtMillis).coerceAtLeast(0L)) / 1_000L
}

@Composable
private fun rememberLiveDotPulse(active: Boolean): Float {
    if (!active) return 1f
    val transition = rememberInfiniteTransition(label = "live_deck_dot_pulse")
    val alpha by transition.animateFloat(
        initialValue = 0.4f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(750, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "live_deck_dot_alpha",
    )
    return alpha
}
