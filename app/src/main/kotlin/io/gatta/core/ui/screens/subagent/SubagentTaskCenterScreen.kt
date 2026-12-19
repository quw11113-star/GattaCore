package io.gatta.core.ui.screens.subagent

import io.gatta.core.AppStrings
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.gatta.core.R
import io.gatta.core.ui.components.InstrumentCard
import io.gatta.core.ui.components.InstrumentElevation
import io.gatta.core.ui.components.InstrumentHairlineSweep
import io.gatta.core.ui.components.InstrumentPrimaryButton
import io.gatta.core.ui.components.InstrumentSectionHeader
import io.gatta.core.ui.components.InstrumentSegmentedTabs
import io.gatta.core.ui.components.InstrumentStatusBadge
import io.gatta.core.ui.components.InstrumentSubpageTopBar
import io.gatta.core.ui.components.InstrumentTaskProgressCard
import io.gatta.core.ui.components.InstrumentType
import io.gatta.core.ui.components.LocalInstrumentPalette
import io.gatta.core.ui.components.canvasBrush
import io.gatta.core.ui.components.instrumentSurface
import io.gatta.core.ui.components.verticalEdgeFade
import io.gatta.core.ui.model.SubagentTaskStatusUi
import io.gatta.core.ui.model.SubagentTaskUi
import io.gatta.core.ui.model.SubagentTasksUiState
import top.yukonga.miuix.kmp.basic.Text

@Composable
internal fun SubagentTaskCenterScreen(
    state: SubagentTasksUiState,
    currentConversationKey: String? = null,
    onBack: () -> Unit,
    onOpenTask: (String) -> Unit,
    onCancelTask: (String) -> Unit,
) {
    val palette = LocalInstrumentPalette.current
    var tabIndex by rememberSaveable { mutableIntStateOf(0) } // 0=进行中, 1=结果, 2=全部
    val activeTasks = remember(state.tasks) { state.tasks.filter { it.status.isActive } }
    val resultTasks = remember(state.tasks) { state.tasks.filterNot { it.status.isActive } }
    val shown = when (tabIndex) {
        0 -> activeTasks
        1 -> resultTasks
        else -> state.tasks
    }

    val bgModifier = palette.canvasBrush()?.let { Modifier.background(it) } ?: Modifier.background(palette.canvas)
    val listState = rememberLazyListState()
    val topBarElevated by remember(listState) { derivedStateOf { listState.canScrollBackward } }
    val hasMoreBelow by remember(listState) { derivedStateOf { listState.canScrollForward } }
    val topFade by animateFloatAsState(if (topBarElevated) 1f else 0f, tween(160), label = "subagentListTopEdge")
    val bottomFade by animateFloatAsState(if (hasMoreBelow) 1f else 0f, tween(160), label = "subagentListBottomEdge")
    Column(
        modifier = Modifier
            .fillMaxSize()
            .then(bgModifier),
    ) {
        InstrumentSubpageTopBar(
            title = stringResource(R.string.route_task_center),
            subtitle = "${activeTasks.size} RUNNING · ${resultTasks.size} DONE",
            elevated = topBarElevated,
            onBack = onBack,
        )

        LazyColumn(
            state = listState,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .navigationBarsPadding()
                .verticalEdgeFade(top = { topFade }, bottom = { bottomFade }, edgeHeight = 28.dp),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item(key = "filter_tabs") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    InstrumentSegmentedTabs(
                        tabs = listOf(
                            "${stringResource(R.string.subagent_task_filter_active)} (${activeTasks.size})",
                            "${stringResource(R.string.subagent_task_filter_results)} (${resultTasks.size})",
                            stringResource(R.string.subagent_task_filter_all),
                        ),
                        selectedIndex = tabIndex,
                        onSelect = { tabIndex = it },
                    )
                }
            }

            if (shown.isEmpty()) {
                item(key = "empty") {
                    InstrumentCard {
                        Box(
                            modifier = Modifier.fillMaxWidth().padding(vertical = 28.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = AppStrings.get(R.string.stcs_000),
                                style = InstrumentType.label,
                                color = palette.textMuted,
                            )
                        }
                    }
                }
            } else {
                items(shown, key = { it.id }) { task ->
                    val isOther = currentConversationKey != null && task.conversationKey != currentConversationKey
                    val summary = when {
                        task.status.isActive -> task.currentAction
                        task.error.isNotBlank() -> task.error.lineSequence().firstOrNull().orEmpty()
                        else -> task.output.lineSequence().firstOrNull().orEmpty()
                    }
                    InstrumentTaskProgressCard(
                        title = task.title.ifBlank { task.subagentType },
                        subtitle = buildString {
                            append(task.subagentType.uppercase())
                            if (isOther) {
                                append(" · ")
                                append(stringResource(R.string.subagent_task_other_conversation))
                            }
                        },
                        statusLabel = stringResource(task.status.labelRes()),
                        isRunning = task.status.isActive,
                        isSuccess = task.status == SubagentTaskStatusUi.Completed,
                        logPreview = summary,
                        onClick = { onOpenTask(task.id) },
                        onStop = if (task.status.isActive) { { onCancelTask(task.id) } } else null,
                    )
                }
            }
        }
    }
}

@Composable
internal fun SubagentTaskDetailScreen(
    task: SubagentTaskUi?,
    onBack: () -> Unit,
    onCancelTask: (String) -> Unit,
) {
    val palette = LocalInstrumentPalette.current

    val bgModifier = palette.canvasBrush()?.let { Modifier.background(it) } ?: Modifier.background(palette.canvas)
    val detailListState = rememberLazyListState()
    val detailTopBarElevated by remember(detailListState) { derivedStateOf { detailListState.canScrollBackward } }
    val detailHasMoreBelow by remember(detailListState) { derivedStateOf { detailListState.canScrollForward } }
    val detailTopFade by animateFloatAsState(if (detailTopBarElevated) 1f else 0f, tween(160), label = "subagentDetailTopEdge")
    val detailBottomFade by animateFloatAsState(if (detailHasMoreBelow) 1f else 0f, tween(160), label = "subagentDetailBottomEdge")
    Column(
        modifier = Modifier
            .fillMaxSize()
            .then(bgModifier),
    ) {
        InstrumentSubpageTopBar(
            title = stringResource(R.string.subagent_task_detail_title),
            subtitle = task?.subagentType?.uppercase(),
            elevated = detailTopBarElevated,
            onBack = onBack,
        )

        if (task == null) {
            Box(modifier = Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                Text(
                    text = stringResource(R.string.subagent_task_not_found),
                    style = InstrumentType.label,
                    color = palette.textMuted,
                )
            }
            return@Column
        }

        LazyColumn(
            state = detailListState,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .navigationBarsPadding()
                .verticalEdgeFade(top = { detailTopFade }, bottom = { detailBottomFade }, edgeHeight = 28.dp),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item(key = "overview") {
                val shape = RoundedCornerShape(18.dp)
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .instrumentSurface(
                            shape = shape,
                            elevation = InstrumentElevation.Raised,
                            borderColor = if (task.status.isActive) palette.accent.copy(alpha = 0.55f) else null,
                        ),
                ) {
                    InstrumentHairlineSweep(active = task.status.isActive)
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            InstrumentStatusBadge(
                                text = stringResource(task.status.labelRes()),
                                accent = task.status.isActive || task.status == SubagentTaskStatusUi.Failed,
                                ok = task.status == SubagentTaskStatusUi.Completed,
                            )
                            Text(
                                text = task.subagentType.uppercase(),
                                style = InstrumentType.monoCaption,
                                color = palette.textMuted,
                            )
                        }
                        Text(
                            text = task.title.ifBlank { task.subagentType },
                            style = InstrumentType.cardTitle.copy(fontSize = 16.sp),
                            color = palette.textPrimary,
                        )
                        if (task.status.isActive) {
                            Spacer(Modifier.height(2.dp))
                            InstrumentPrimaryButton(
                                text = AppStrings.get(R.string.stcs_001),
                                onClick = { onCancelTask(task.id) },
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                }
            }

            if (task.status.isActive && task.currentAction.isNotBlank()) {
                item(key = "progress") {
                    InstrumentTaskLogBlock(
                        title = stringResource(R.string.subagent_task_current_action),
                        body = task.currentAction,
                        accent = true,
                    )
                }
            }

            if (task.prompt.isNotBlank()) {
                item(key = "prompt") {
                    InstrumentTaskLogBlock(
                        title = stringResource(R.string.subagent_task_prompt),
                        body = task.prompt,
                    )
                }
            }

            if (task.error.isNotBlank()) {
                item(key = "error") {
                    InstrumentTaskLogBlock(
                        title = stringResource(R.string.subagent_task_error),
                        body = task.error,
                        bodyColor = palette.accent,
                        accent = true,
                    )
                }
            }

            if (!task.status.isActive) {
                item(key = "result") {
                    InstrumentTaskLogBlock(
                        title = stringResource(R.string.subagent_task_result),
                        body = task.output.ifBlank { stringResource(R.string.subagent_task_no_output) },
                    )
                }
            }
        }
    }
}

@Composable
private fun InstrumentTaskLogBlock(
    title: String,
    body: String,
    bodyColor: Color? = null,
    accent: Boolean = false,
) {
    val palette = LocalInstrumentPalette.current
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        InstrumentSectionHeader(title = title)
        SelectionContainer {
            Text(
                text = body,
                style = InstrumentType.monoBody.copy(
                    fontWeight = FontWeight.Normal,
                    lineHeight = 19.sp,
                ),
                color = bodyColor ?: palette.textPrimary,
                modifier = Modifier
                    .fillMaxWidth()
                    .instrumentSurface(
                        shape = RoundedCornerShape(16.dp),
                        elevation = InstrumentElevation.Raised,
                        borderColor = if (accent) palette.accent.copy(alpha = 0.45f) else null,
                    )
                    .padding(14.dp),
            )
        }
    }
}

private fun SubagentTaskStatusUi.labelRes(): Int = when (this) {
    SubagentTaskStatusUi.Queued -> R.string.subagent_task_status_queued
    SubagentTaskStatusUi.Running -> R.string.subagent_task_status_running
    SubagentTaskStatusUi.Completed -> R.string.subagent_task_status_completed
    SubagentTaskStatusUi.Failed -> R.string.subagent_task_status_failed
    SubagentTaskStatusUi.TimedOut -> R.string.subagent_task_status_timed_out
    SubagentTaskStatusUi.Interrupted -> R.string.subagent_task_status_interrupted
    SubagentTaskStatusUi.Cancelled -> R.string.subagent_task_status_cancelled
}
