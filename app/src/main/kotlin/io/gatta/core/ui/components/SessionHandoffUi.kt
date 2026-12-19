package io.gatta.core.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.gatta.core.R
import io.gatta.core.agent.handoff.SessionHandoffBrief
import io.gatta.core.agent.handoff.SessionHandoffDirective
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Surface
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
internal fun SessionHandoffParentBanner(
    parentConversationId: String,
    handoffDepth: Int,
    handoffBriefJson: String,
    onOpenParent: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val brief = remember(handoffBriefJson) { SessionHandoffBrief.decodeOrNull(handoffBriefJson) }
    var expanded by remember { mutableStateOf(false) }

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp),
        shape = RoundedCornerShape(12.dp),
        color = MiuixTheme.colorScheme.secondaryContainer.copy(alpha = 0.72f),
    ) {
        Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                    contentDescription = null,
                    tint = MiuixTheme.colorScheme.primary,
                    modifier = Modifier.clickable(onClick = onOpenParent),
                )
                Text(
                    text = stringResource(R.string.handoff_parent_banner_title, handoffDepth + 1),
                    style = MiuixTheme.textStyles.footnote1,
                    fontWeight = FontWeight.Medium,
                    color = MiuixTheme.colorScheme.onSecondaryContainer,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .weight(1f)
                        .clickable { if (brief != null) expanded = !expanded else onOpenParent() },
                )
                Text(
                    text = stringResource(R.string.handoff_open_parent),
                    style = MiuixTheme.textStyles.footnote1,
                    color = MiuixTheme.colorScheme.primary,
                    modifier = Modifier.clickable(onClick = onOpenParent),
                )
                if (brief != null) {
                    Icon(
                        imageVector = if (expanded) Icons.Rounded.KeyboardArrowUp else Icons.Rounded.KeyboardArrowDown,
                        contentDescription = null,
                        tint = MiuixTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.clickable { expanded = !expanded },
                    )
                }
            }
            AnimatedVisibility(visible = expanded && brief != null) {
                if (brief != null) {
                    Column(
                        modifier = Modifier.padding(top = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.handoff_brief_goal, brief.originalGoal),
                            style = MiuixTheme.textStyles.footnote2,
                            color = MiuixTheme.colorScheme.onSecondaryContainer,
                        )
                        if (brief.completedSummary.isNotBlank()) {
                            Text(
                                text = stringResource(R.string.handoff_brief_done, brief.completedSummary),
                                style = MiuixTheme.textStyles.footnote2,
                                color = MiuixTheme.colorScheme.onSecondaryContainer,
                            )
                        }
                        if (brief.pitfallsAndDeadEnds.isNotEmpty()) {
                            Text(
                                text = stringResource(
                                    R.string.handoff_brief_pitfalls,
                                    brief.pitfallsAndDeadEnds.joinToString("；"),
                                ),
                                style = MiuixTheme.textStyles.footnote2,
                                color = MiuixTheme.colorScheme.error,
                            )
                        }
                        if (brief.nextSteps.isNotEmpty()) {
                            Text(
                                text = stringResource(
                                    R.string.handoff_brief_next,
                                    brief.nextSteps.joinToString(" / "),
                                ),
                                style = MiuixTheme.textStyles.footnote2,
                                color = MiuixTheme.colorScheme.onSecondaryContainer,
                            )
                        }
                        if (brief.pcSnapshot.isNotBlank()) {
                            Text(
                                text = stringResource(R.string.handoff_brief_snapshot, brief.pcSnapshot.take(400)),
                                style = MiuixTheme.textStyles.footnote2,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun SessionHandoffActionBar(
    pendingDirectiveJson: String,
    childConversationId: String?,
    onAcceptPending: () -> Unit,
    onOpenChild: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val pending = remember(pendingDirectiveJson) { SessionHandoffDirective.decodeOrNull(pendingDirectiveJson) }
    if (pending == null && childConversationId.isNullOrBlank()) return

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp),
        shape = RoundedCornerShape(12.dp),
        color = MiuixTheme.colorScheme.primaryContainer.copy(alpha = 0.85f),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(modifier = Modifier.weight(1f)) {
                if (pending != null) {
                    Text(
                        text = stringResource(R.string.handoff_pending_title, pending.brief.title),
                        style = MiuixTheme.textStyles.footnote1,
                        fontWeight = FontWeight.Medium,
                        color = MiuixTheme.colorScheme.onPrimaryContainer,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = stringResource(R.string.handoff_pending_summary),
                        style = MiuixTheme.textStyles.footnote2,
                        color = MiuixTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.8f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                } else {
                    Text(
                        text = stringResource(R.string.handoff_child_banner_title),
                        style = MiuixTheme.textStyles.footnote1,
                        fontWeight = FontWeight.Medium,
                        color = MiuixTheme.colorScheme.onPrimaryContainer,
                    )
                }
            }
            if (pending != null) {
                Text(
                    text = stringResource(R.string.handoff_continue_new_chat),
                    style = MiuixTheme.textStyles.footnote1,
                    fontWeight = FontWeight.SemiBold,
                    color = MiuixTheme.colorScheme.primary,
                    modifier = Modifier.clickable(onClick = onAcceptPending),
                )
            } else if (!childConversationId.isNullOrBlank()) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.clickable { onOpenChild(childConversationId) },
                ) {
                    Text(
                        text = stringResource(R.string.handoff_open_child),
                        style = MiuixTheme.textStyles.footnote1,
                        fontWeight = FontWeight.SemiBold,
                        color = MiuixTheme.colorScheme.primary,
                    )
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.ArrowForward,
                        contentDescription = null,
                        tint = MiuixTheme.colorScheme.primary,
                    )
                }
            }
        }
    }
}
