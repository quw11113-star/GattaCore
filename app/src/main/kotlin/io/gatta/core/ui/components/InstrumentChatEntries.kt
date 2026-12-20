package io.gatta.core.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ChevronLeft
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Contrast
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.gatta.core.R
import io.gatta.core.agent.model.AgentFileReferencePromptCodec
import io.gatta.core.agent.model.AssistantReplySanitizer
import io.gatta.core.ui.markdown.MarkdownTone
import io.gatta.core.ui.markdown.StaticMarkdown
import io.gatta.core.ui.markdown.StreamingMarkdown
import io.gatta.core.ui.markdown.StreamingMarkdownState
import io.gatta.core.ui.model.AgentMessageUi
import io.gatta.core.ui.model.UserMessageUi
import io.gatta.core.ui.voice.SpeechReadAloudButton
import kotlinx.coroutines.delay
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.RichTooltip
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TooltipAnchorPosition
import top.yukonga.miuix.kmp.basic.TooltipBox
import top.yukonga.miuix.kmp.basic.TooltipDefaults
import top.yukonga.miuix.kmp.basic.rememberTooltipState
import top.yukonga.miuix.kmp.theme.MiuixTheme


// =============================================================================
// 3. 极简仪器顶栏（内置 statusBarsPadding 防止与状态栏重叠）
// =============================================================================

@Composable
internal fun InstrumentChatTopBar(
    agentTitle: String,
    modelSubtitle: String,
    isStreaming: Boolean,
    surfaceMode: InstrumentSurfaceMode,
    onCycleSurfaceMode: () -> Unit,
    onOpenConversationPane: () -> Unit,
    modifier: Modifier = Modifier,
    homeCharacter: RoleplayChatUi? = null,
    onOpenCharacter: () -> Unit = {},
    actions: @Composable RowScope.() -> Unit,
) {
    val palette = LocalInstrumentPalette.current
    val wallpaperBackdrop = LocalWallpaperBackdrop.current
    val context = LocalContext.current
    val topBarMetaStyle = remember { MonoMetaStyle.copy(fontSize = 9.5.sp, lineHeight = 12.sp, letterSpacing = 0.5.sp) }
    var showMatrixStudio by remember { mutableStateOf(false) }
    LaunchedEffect(context) { DotMatrixStore.init(context) }
    val liveMatrixState = DotMatrixStore.liveState
    val effectiveMatrixState = when {
        liveMatrixState != DotMatrixState.IDLE -> liveMatrixState
        isStreaming -> DotMatrixState.RUNNING
        else -> DotMatrixState.IDLE
    }
    val statusActive = effectiveMatrixState != DotMatrixState.IDLE && effectiveMatrixState != DotMatrixState.SUCCESS
    val statusPulse = rememberActivePulse(active = statusActive || isStreaming, label = "topbar_status_pulse")
    val barShape = RoundedCornerShape(22.dp)
    Box(
        modifier = modifier
            .fillMaxWidth()
            .then(
                if (surfaceMode == InstrumentSurfaceMode.VEIL) {
                    Modifier.background(
                        Brush.verticalGradient(
                            listOf(palette.headerBg.copy(alpha = 0.45f), Color.Transparent),
                        ),
                    )
                } else {
                    Modifier
                },
            )
            .statusBarsPadding()
            .padding(start = 14.dp, end = 14.dp, top = 2.dp, bottom = 2.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(44.dp)
                .instrumentFloatingBar(barShape)
                .padding(horizontal = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            LiveDotMatrixCore(
                state = effectiveMatrixState,
                canvasSize = 26.dp,
                onPulseClick = { showMatrixStudio = true },
            )
            Spacer(Modifier.width(7.dp))

            Row(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(10.dp))
                    .clickable(onClick = if (homeCharacter != null) onOpenCharacter else onOpenConversationPane)
                    .padding(horizontal = 4.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (homeCharacter != null) {
                    CharacterAvatar(
                        name = homeCharacter.characterName,
                        avatarPath = homeCharacter.avatarPath,
                        size = 24.dp,
                        shape = CircleShape,
                    )
                    Spacer(Modifier.width(8.dp))
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = homeCharacter?.characterName ?: agentTitle,
                        style = TextStyle(
                            fontSize = 14.sp,
                            lineHeight = 16.sp,
                            fontWeight = FontWeight.SemiBold,
                            letterSpacing = 0.sp,
                        ),
                        color = palette.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        Text(
                            text = modelSubtitle,
                            style = TextStyle(fontSize = 10.5.sp, lineHeight = 13.sp),
                            color = palette.textSecondary,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        val dotColor = when (effectiveMatrixState) {
                            DotMatrixState.IDLE, DotMatrixState.SUCCESS -> palette.ok
                            else -> palette.accent
                        }
                        Box(
                            modifier = Modifier
                                .size(5.dp)
                                .graphicsLayer { alpha = if (statusActive || isStreaming) statusPulse else 1f }
                                .clip(CircleShape)
                                .background(dotColor),
                        )
                        Text(
                            text = when {
                                effectiveMatrixState != DotMatrixState.IDLE -> effectiveMatrixState.tag
                                isStreaming -> "RUNNING"
                                else -> "READY"
                            },
                            style = topBarMetaStyle,
                            maxLines = 1,
                            softWrap = false,
                            color = palette.textMuted,
                        )
                    }
                }
            }

            IconButton(
                onClick = onCycleSurfaceMode,
                minWidth = 34.dp,
                minHeight = 34.dp,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Contrast,
                    contentDescription = stringResource(R.string.chat_topbar_action_switch_surface, surfaceMode.name),
                    modifier = Modifier.size(17.dp),
                    tint = palette.textSecondary,
                )
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                content = actions,
            )
        }
    }
    DotMatrixStudioDialog(
        visible = showMatrixStudio,
        currentState = effectiveMatrixState,
        onDismiss = { showMatrixStudio = false },
    )
}

// =============================================================================
// 4. 编年体手稿消息条目（无气泡 · 全高贯通左侧引导竖线）
// =============================================================================

@Composable
internal fun InstrumentUserEntry(
    turnIndex: Int,
    message: UserMessageUi,
    actionsEnabled: Boolean,
    isEditing: Boolean,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalInstrumentPalette.current
    @Suppress("DEPRECATION")
    val clipboardManager = LocalClipboardManager.current
    val haptic = LocalHapticFeedback.current
    val tooltipState = rememberTooltipState(isPersistent = true)
    val visiblePrompt = remember(message.content) {
        AgentFileReferencePromptCodec.parse(message.content)
    }
    val bubbleShape = RoundedCornerShape(20.dp, 20.dp, 6.dp, 20.dp)

    LaunchedEffect(actionsEnabled) {
        if (!actionsEnabled) tooltipState.dismiss()
    }

    TooltipBox(
        positionProvider = TooltipDefaults.rememberTooltipPositionProvider(
            positioning = TooltipAnchorPosition.Below,
        ),
        tooltip = {
            RichTooltip(insideMargin = PaddingValues(horizontal = 8.dp, vertical = 6.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    InstrumentTooltipAction(Icons.Rounded.ContentCopy, stringResource(R.string.ui_copy_4edd1d)) {
                        @Suppress("DEPRECATION")
                        clipboardManager.setText(AnnotatedString(message.content))
                        haptic.performHapticFeedback(HapticFeedbackType.Confirm)
                        tooltipState.dismiss()
                    }
                    InstrumentTooltipAction(Icons.Rounded.Edit, stringResource(R.string.ui_edit_a7f814)) {
                        tooltipState.dismiss()
                        onEdit()
                    }
                    InstrumentTooltipAction(Icons.Rounded.Delete, stringResource(R.string.ui_delete_3755f5)) {
                        tooltipState.dismiss()
                        onDelete()
                    }
                }
            }
        },
        state = tooltipState,
        focusable = true,
        enableUserInput = actionsEnabled,
    ) {
        Column(
            modifier = modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp),
            horizontalAlignment = Alignment.End,
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Box(
                modifier = Modifier.fillMaxWidth(),
                contentAlignment = Alignment.CenterEnd,
            ) {
                Column(
                    modifier = Modifier
                        .widthIn(max = 320.dp)
                        .instrumentSurface(
                            shape = bubbleShape,
                            elevation = InstrumentElevation.Raised,
                            borderColor = if (isEditing) palette.accent.copy(alpha = 0.6f) else null,
                        )
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                ) {
                    if (message.images.isNotEmpty()) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.padding(bottom = 8.dp),
                        ) {
                            message.images.forEach { dataUrl ->
                                val bitmap = rememberDataUrlBitmap(dataUrl)
                                if (bitmap != null) {
                                    Image(
                                        bitmap = bitmap,
                                        contentDescription = stringResource(R.string.chat_image_attachment),
                                        modifier = Modifier
                                            .size(88.dp)
                                            .clip(RoundedCornerShape(12.dp))
                                            .border(0.5.dp, palette.lineStrong, RoundedCornerShape(12.dp)),
                                        contentScale = ContentScale.Crop,
                                    )
                                }
                            }
                        }
                    }
                    if (visiblePrompt.references.isNotEmpty()) {
                        SentFileReferenceFlow(
                            references = visiblePrompt.references,
                            modifier = Modifier.padding(
                                bottom = if (visiblePrompt.request.isNotBlank()) 8.dp else 0.dp,
                            ),
                        )
                    }
                    if (visiblePrompt.request.isNotBlank()) {
                        SelectionContainer {
                            Text(
                                text = visiblePrompt.request,
                                style = MiuixTheme.textStyles.body1.copy(
                                    fontWeight = FontWeight.Normal,
                                    lineHeight = 23.sp,
                                ),
                                color = palette.textPrimary,
                            )
                        }
                    }
                }
            }
            if (message.isEdited) {
                Text(
                    text = stringResource(R.string.ui_edited_c36776),
                    style = TextStyle(fontSize = 11.sp),
                    color = palette.textMuted,
                    modifier = Modifier.padding(end = 6.dp),
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun InstrumentAgentEntry(
    turnIndex: Int,
    agentLabel: String,
    message: AgentMessageUi,
    retainedStreamingState: StreamingMarkdownState?,
    showCopyAction: Boolean,
    showMessageActions: Boolean,
    messageActionsEnabled: Boolean,
    onDelete: () -> Unit,
    onRegenerate: () -> Unit,
    onEdit: () -> Unit = {},
    onSelectCandidate: (Int) -> Unit = {},
    onActionClick: (String) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val palette = LocalInstrumentPalette.current
    @Suppress("DEPRECATION")
    val clipboardManager = LocalClipboardManager.current
    val haptic = LocalHapticFeedback.current
    var copied by remember(message.id) { mutableStateOf(false) }

    val character = LocalRoleplayChat.current
    val roomSpeaker = remember(message.content) {
        io.gatta.core.agent.subagent.AgentRoomSpeakerCodec.parseHeader(message.content)
    }
    val structured = remember(message.content, message.isStreaming, roomSpeaker != null) {
        AssistantReplySanitizer.parseStructuredDisplay(
            raw = message.content,
            isStreaming = message.isStreaming,
            stripRoomSpeakerHeader = roomSpeaker != null,
        )
    }
    val displayContent = structured.bodyMarkdown

    val keepStreamingMarkdown = remember(message.id) { message.isStreaming }
    DisposableEffect(retainedStreamingState) {
        retainedStreamingState?.attachContent()
        onDispose { retainedStreamingState?.detachContent() }
    }
    var streamingRevealComplete by remember(message.id) {
        mutableStateOf(!keepStreamingMarkdown)
    }
    val streamingState = if (keepStreamingMarkdown) {
        retainedStreamingState ?: remember(message.id) { StreamingMarkdownState() }
    } else {
        null
    }
    val completedDocument = (streamingState ?: retainedStreamingState)
        ?.snapshot?.completedDocumentFor(displayContent)
    val revealComplete = streamingRevealComplete && !message.isStreaming &&
        (streamingState == null || completedDocument != null)

    LaunchedEffect(retainedStreamingState, revealComplete, displayContent) {
        retainedStreamingState?.revealedContent = displayContent.takeIf { revealComplete }
    }
    LaunchedEffect(copied) {
        if (copied) {
            delay(1_400)
            copied = false
        }
    }

    val usageBadge = remember(message.isStreaming, message.usage, message.elapsedMs) {
        if (message.isStreaming) {
            null
        } else {
            val tokens = message.usage?.outputTokens
            val elapsedMs = message.elapsedMs
            if (tokens != null && elapsedMs != null && elapsedMs > 0L) {
                val sec = elapsedMs / 1000.0
                val tps = message.usage?.tokensPerSecond ?: if (sec > 0) tokens / sec else 0.0
                "$tokens TOK · ${"%.1f".format(tps)} T/S"
            } else {
                null
            }
        }
    }

    val speakerAccent = remember(roomSpeaker, palette.accent, palette.ok) {
        when (roomSpeaker?.slotIndex) {
            1 -> Color(0xFF38BDF8)
            2 -> palette.ok
            3 -> Color(0xFFF5A524)
            4 -> Color(0xFFC084FC)
            else -> palette.accent
        }
    }
    val displayLabel = roomSpeaker?.displayBadge ?: (character?.characterName ?: agentLabel)
    val orbColor = if (roomSpeaker != null) speakerAccent else palette.accent

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (character != null && roomSpeaker == null) {
                CharacterAvatar(
                    name = character.characterName,
                    avatarPath = character.avatarPath,
                    size = 18.dp,
                    shape = CircleShape,
                )
            } else {
                Box(
                    modifier = Modifier
                        .size(16.dp)
                        .clip(CircleShape)
                        .background(
                            Brush.radialGradient(
                                listOf(orbColor, orbColor.copy(alpha = 0.35f)),
                            ),
                        ),
                )
            }
            Text(
                text = displayLabel,
                style = TextStyle(
                    fontSize = 12.5.sp,
                    fontWeight = if (roomSpeaker != null) FontWeight.SemiBold else FontWeight.Medium,
                ),
                color = if (roomSpeaker != null) speakerAccent else palette.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = 220.dp),
            )
        }

        Column(
            modifier = Modifier.fillMaxWidth(),
        ) {
            structured.sceneTime?.takeIf(String::isNotBlank)?.let { sceneTime ->
                SceneTimeChip(text = sceneTime, modifier = Modifier.padding(bottom = 8.dp))
            }
            structured.preFolds.forEachIndexed { idx, fold ->
                StructuredFoldCard(
                    key = "${message.id}-pre-$idx-${fold.kind}",
                    title = fold.title,
                    content = fold.content,
                    modifier = Modifier.padding(bottom = 8.dp),
                )
            }
            when {
                displayContent.isBlank() && message.isStreaming -> {
                    InstrumentHairlineSweep(
                        active = true,
                        modifier = Modifier
                            .fillMaxWidth(0.45f)
                            .padding(vertical = 8.dp),
                    )
                }
                displayContent.isBlank() -> Unit
                streamingState != null && !revealComplete -> {
                    StreamingMarkdown(
                        state = streamingState,
                        content = displayContent,
                        isStreaming = message.isStreaming,
                        tone = MarkdownTone.Answer,
                        onRevealCompleteChange = { streamingRevealComplete = it },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                message.renderMarkdown -> {
                    SelectionContainer {
                        StaticMarkdown(
                            content = displayContent,
                            tone = MarkdownTone.Answer,
                            parsed = completedDocument,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
                else -> {
                    SelectionContainer {
                        Text(
                            text = displayContent,
                            style = MiuixTheme.textStyles.body1.copy(lineHeight = 24.sp),
                            color = palette.textPrimary,
                        )
                    }
                }
            }
            structured.postFolds.forEachIndexed { idx, fold ->
                StructuredFoldCard(
                    key = "${message.id}-post-$idx-${fold.kind}",
                    title = fold.title,
                    content = fold.content,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
            if (structured.actions.isNotEmpty() && !message.isStreaming) {
                FlowRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    structured.actions.forEach { option ->
                        val enabled = messageActionsEnabled
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier
                                .clip(RoundedCornerShape(12.dp))
                                .background(palette.code)
                                .border(0.75.dp, palette.lineSubtle, RoundedCornerShape(12.dp))
                                .clickable(enabled = enabled) {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    onActionClick(option.prompt)
                                }
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                        ) {
                            Text(
                                text = option.badge,
                                style = MonoMetaStyle.copy(fontSize = 12.sp),
                                color = palette.accent,
                            )
                            Text(
                                text = option.label,
                                style = MiuixTheme.textStyles.body2.copy(
                                    fontSize = 13.sp,
                                    lineHeight = 18.sp,
                                ),
                                color = palette.textPrimary,
                            )
                        }
                    }
                }
            }

            message.searchSuggestionsHtml.forEach { html ->
                SearchSuggestionsView(html = html, modifier = Modifier.padding(top = 8.dp))
            }

            AnimatedVisibility(
                visible = showCopyAction && !message.isStreaming && structured.copyAndSpeakText.isNotBlank() && revealComplete,
                enter = fadeIn(tween(180, easing = InstrumentMotion.Emphasized)) + expandVertically(tween(180, easing = InstrumentMotion.Emphasized)),
                exit = fadeOut(tween(120, easing = InstrumentMotion.EmphasizedAccelerate)) + shrinkVertically(tween(120)),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    InstrumentActionButton(
                        icon = if (copied) Icons.Rounded.Check else Icons.Rounded.ContentCopy,
                        contentDescription = stringResource(if (copied) R.string.copy_copied else R.string.copy_answer),
                        tint = if (copied) palette.ok else palette.textMuted,
                        onClick = {
                            @Suppress("DEPRECATION")
                            clipboardManager.setText(AnnotatedString(structured.copyAndSpeakText))
                            haptic.performHapticFeedback(HapticFeedbackType.Confirm)
                            copied = true
                        },
                    )
                    SpeechReadAloudButton(message.id, structured.copyAndSpeakText)
                    if (showMessageActions) {
                        if (message.characterEditable) {
                            InstrumentActionButton(
                                icon = Icons.Rounded.Edit,
                                contentDescription = stringResource(R.string.chat_edit_character_reply),
                                enabled = messageActionsEnabled,
                                onClick = onEdit,
                            )
                        }
                        InstrumentActionButton(
                            icon = Icons.Rounded.Refresh,
                            contentDescription = stringResource(R.string.ui_regenerate_reply_84a7d9),
                            enabled = messageActionsEnabled,
                            onClick = onRegenerate,
                        )
                        InstrumentActionButton(
                            icon = Icons.Rounded.Delete,
                            contentDescription = stringResource(R.string.ui_delete_this_conversation_3f351b),
                            enabled = messageActionsEnabled,
                            onClick = onDelete,
                        )
                        if (message.characterEditable && message.candidateCount > 1) {
                            Spacer(Modifier.width(4.dp))
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .background(palette.code)
                                    .border(0.5.dp, palette.lineSubtle, CircleShape)
                                    .padding(horizontal = 2.dp),
                            ) {
                                InstrumentActionButton(
                                    icon = Icons.Rounded.ChevronLeft,
                                    contentDescription = stringResource(R.string.chat_previous_candidate),
                                    enabled = messageActionsEnabled && message.selectedCandidate > 0,
                                    onClick = { onSelectCandidate(message.selectedCandidate - 1) },
                                )
                                Text(
                                    text = "${message.selectedCandidate + 1}/${message.candidateCount}",
                                    style = MonoMetaStyle.copy(fontSize = 10.sp),
                                    color = palette.textSecondary,
                                    maxLines = 1,
                                )
                                InstrumentActionButton(
                                    icon = Icons.Rounded.ChevronRight,
                                    contentDescription = stringResource(R.string.chat_next_candidate),
                                    enabled = messageActionsEnabled && message.selectedCandidate < message.candidateCount - 1,
                                    onClick = { onSelectCandidate(message.selectedCandidate + 1) },
                                )
                            }
                        }
                    }
                    if (usageBadge != null) {
                        Spacer(Modifier.weight(1f))
                        Text(
                            text = usageBadge,
                            style = MonoMetaStyle.copy(fontSize = 10.sp, letterSpacing = 0.4.sp),
                            color = palette.textMuted,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SceneTimeChip(
    text: String,
    modifier: Modifier = Modifier,
) {
    val palette = LocalInstrumentPalette.current
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
        modifier = modifier
            .clip(CircleShape)
            .background(palette.code)
            .border(0.5.dp, palette.lineSubtle, CircleShape)
            .padding(horizontal = 10.dp, vertical = 4.dp),
    ) {
        Icon(
            imageVector = Icons.Rounded.Schedule,
            contentDescription = null,
            tint = palette.textMuted,
            modifier = Modifier.size(12.dp),
        )
        Text(
            text = text,
            style = MonoMetaStyle.copy(fontSize = 10.5.sp, letterSpacing = 0.2.sp),
            color = palette.textSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun StructuredFoldCard(
    key: String,
    title: String,
    content: String,
    modifier: Modifier = Modifier,
) {
    val palette = LocalInstrumentPalette.current
    var expanded by remember(key) { mutableStateOf(false) }
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(palette.code.copy(alpha = 0.65f))
            .border(0.5.dp, palette.lineSubtle, RoundedCornerShape(10.dp)),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .clickable { expanded = !expanded }
                .padding(horizontal = 12.dp, vertical = 8.dp),
        ) {
            Text(
                text = title,
                style = MonoMetaStyle.copy(fontSize = 11.sp, fontWeight = FontWeight.Medium),
                color = palette.textSecondary,
                modifier = Modifier.weight(1f),
            )
            Icon(
                imageVector = if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                contentDescription = null,
                tint = palette.textMuted,
                modifier = Modifier.size(16.dp),
            )
        }
        AnimatedVisibility(
            visible = expanded,
            enter = fadeIn(tween(150)) + expandVertically(tween(180)),
            exit = fadeOut(tween(120)) + shrinkVertically(tween(150)),
        ) {
            SelectionContainer {
                Text(
                    text = content,
                    style = MiuixTheme.textStyles.body2.copy(fontSize = 12.5.sp, lineHeight = 19.sp),
                    color = palette.textSecondary,
                    modifier = Modifier.padding(start = 12.dp, end = 12.dp, bottom = 10.dp),
                )
            }
        }
    }
}

