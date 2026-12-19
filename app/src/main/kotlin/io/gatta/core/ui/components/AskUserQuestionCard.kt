package io.gatta.core.ui.components

import io.gatta.core.AppStrings
import io.gatta.core.R
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.ChevronLeft
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.runtime.Composable
import top.yukonga.miuix.kmp.basic.Icon
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.gatta.core.agent.ask.AskCardState
import io.gatta.core.agent.ask.AskUserQuestionHub
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** 追问卡片：浮在输入区上方，题干 + 选项 + 补充输入，可翻页。 */
@Composable
internal fun AskUserQuestionCard(
    state: AskCardState,
    modifier: Modifier = Modifier,
) {
    val pending = state.pending
    AnimatedVisibility(
        visible = pending != null,
        modifier = modifier,
        enter = fadeIn(tween(220, easing = InstrumentMotion.Emphasized)) + slideInVertically(InstrumentMotion.soft()) { it / 3 },
        exit = fadeOut(tween(160, easing = InstrumentMotion.EmphasizedAccelerate)) + slideOutVertically(tween(220, easing = InstrumentMotion.EmphasizedAccelerate)) { it / 3 },
    ) {
        val card = pending ?: return@AnimatedVisibility
        val palette = LocalInstrumentPalette.current
        val question = state.question ?: return@AnimatedVisibility
        var draft by remember(card.requestId, state.currentIndex) {
            mutableStateOf(state.noteOf(state.currentIndex))
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 6.dp)
                .instrumentSurface(
                    shape = RoundedCornerShape(22.dp),
                    elevation = InstrumentElevation.Overlay,
                )
                .padding(vertical = 4.dp),
        ) {
            AskCardHeader(state)
            AskCardQuestion(question.title, question.hint)

            if (question.options.isNotEmpty()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 288.dp)
                        .verticalScroll(rememberScrollState()),
                ) {
                    question.options.forEachIndexed { position, option ->
                        val picked = state.selectionOf(state.currentIndex).contains(option.index)
                        Column {
                            if (position > 0) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 20.dp)
                                        .height(1.dp)
                                        .background(palette.lineSubtle),
                                )
                            }
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        AskUserQuestionHub.updateCard { current ->
                                            val now = current.selections[current.currentIndex].orEmpty()
                                            val next = when {
                                                now.contains(option.index) -> now - option.index
                                                question.multiSelect -> now + option.index
                                                else -> setOf(option.index)
                                            }
                                            current.copy(
                                                selections = current.selections +
                                                    (current.currentIndex to next),
                                                notes = if (next.isNotEmpty()) {
                                                    current.notes - current.currentIndex
                                                } else {
                                                    current.notes
                                                },
                                            )
                                        }
                                    }
                                    .padding(vertical = 14.dp)
                                    .padding(horizontal = 20.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                OptionBadge(index = option.index, picked = picked)
                                Spacer(Modifier.width(14.dp))
                                Text(
                                    text = option.label,
                                    fontSize = 15.sp,
                                    color = MiuixTheme.colorScheme.onSurface,
                                )
                            }
                        }
                    }
                }
            }

            AskCardInput(
                draft = draft,
                canSend = state.currentHasContent(),
                onDraftChange = { input ->
                    draft = input
                    AskUserQuestionHub.updateCard { current ->
                        current.copy(
                            notes = current.notes + (current.currentIndex to input),
                            selections = if (input.isNotBlank()) {
                                current.selections - current.currentIndex
                            } else {
                                current.selections
                            },
                        )
                    }
                },
                onSubmit = {
                    val merged = AskUserQuestionHub.current().let { current ->
                        current.copy(notes = current.notes + (current.currentIndex to draft))
                    }
                    if (merged.isLast) {
                        AskUserQuestionHub.submit(merged.toAnswers())
                    } else {
                        AskUserQuestionHub.updateCard { it.copy(currentIndex = it.currentIndex + 1) }
                    }
                },
            )
        }
    }
}

@Composable
private fun AskCardHeader(state: AskCardState) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 14.dp, end = 8.dp, top = 8.dp, bottom = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PageArrow(enabled = !state.isFirst, isNext = false) {
            AskUserQuestionHub.updateCard { it.copy(currentIndex = it.currentIndex - 1) }
        }
        Text(
            text = "${state.currentIndex + 1}/${state.total}",
            style = MiuixTheme.textStyles.footnote2,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
        PageArrow(enabled = !state.isLast, isNext = true) {
            AskUserQuestionHub.updateCard { it.copy(currentIndex = it.currentIndex + 1) }
        }
        Spacer(Modifier.weight(1f))
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(50))
                .clickable { AskUserQuestionHub.skipAll() }
                .padding(horizontal = 10.dp, vertical = 6.dp),
        ) {
            Text(
                text = AppStrings.get(R.string.auqc_000),
                style = MiuixTheme.textStyles.footnote2,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
        }
    }
}

@Composable
private fun AskCardQuestion(title: String, hint: String) {
    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 6.dp)) {
        Text(
            text = title,
            fontSize = 16.5.sp,
            fontWeight = FontWeight.Medium,
            color = MiuixTheme.colorScheme.onSurface,
        )
        if (hint.isNotBlank()) {
            Text(
                text = hint,
                style = MiuixTheme.textStyles.footnote2,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
    }
}

@Composable
private fun AskCardInput(
    draft: String,
    canSend: Boolean,
    onDraftChange: (String) -> Unit,
    onSubmit: () -> Unit,
) {
    val palette = LocalInstrumentPalette.current
    val sendFill = if (canSend) palette.accent else palette.surface
    val sendGlyph = if (canSend) Color.White else palette.textMuted
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 10.dp, top = 6.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .weight(1f)
                .clip(RoundedCornerShape(14.dp))
                .background(palette.code)
                .padding(horizontal = 12.dp, vertical = 10.dp),
        ) {
            if (draft.isBlank()) {
                Text(
                    text = AppStrings.get(R.string.auqc_001),
                    style = MiuixTheme.textStyles.footnote2,
                    color = palette.textMuted,
                )
            }
            BasicTextField(
                value = draft,
                onValueChange = onDraftChange,
                textStyle = MiuixTheme.textStyles.footnote1.copy(
                    color = palette.textPrimary,
                ),
                cursorBrush = SolidColor(palette.accent),
                modifier = Modifier.fillMaxWidth(),
            )
        }
        Spacer(Modifier.width(8.dp))
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(CircleShape)
                .background(sendFill)
                .clickable(enabled = canSend, onClick = onSubmit),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.ArrowForward,
                contentDescription = stringResource(R.string.chat_send),
                modifier = Modifier.size(17.dp),
                tint = sendGlyph,
            )
        }
    }
}

@Composable
private fun PageArrow(enabled: Boolean, isNext: Boolean, onClick: () -> Unit) {
    val palette = LocalInstrumentPalette.current
    Box(
        modifier = Modifier
            .size(28.dp)
            .clip(CircleShape)
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = if (isNext) Icons.Rounded.ChevronRight else Icons.Rounded.ChevronLeft,
            contentDescription = null,
            modifier = Modifier.size(18.dp),
            tint = if (enabled) palette.textPrimary else palette.textMuted.copy(alpha = 0.4f),
        )
    }
}

@Composable
private fun OptionBadge(index: Int, picked: Boolean) {
    val palette = LocalInstrumentPalette.current
    Box(
        modifier = Modifier
            .size(27.dp)
            .clip(CircleShape)
            .background(
                if (picked) {
                    SolidColor(palette.accent)
                } else {
                    SolidColor(palette.code)
                },
            ),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = index.toString(),
            fontSize = 12.sp,
            color = if (picked) Color.White else palette.textSecondary,
        )
    }
}
