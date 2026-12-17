package io.gatta.core.ui.screens.knowledge

import io.gatta.core.AppStrings
import io.gatta.core.R
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Search
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.gatta.core.data.model.KnowledgeEntry
import io.gatta.core.data.model.KnowledgeSection
import io.gatta.core.data.repository.KnowledgeIngest
import io.gatta.core.data.repository.KnowledgeOrganizer
import io.gatta.core.data.repository.KnowledgeRepository
import io.gatta.core.ui.components.InstrumentCard
import io.gatta.core.ui.components.InstrumentPrimaryButton
import io.gatta.core.ui.components.InstrumentSectionHeader
import io.gatta.core.ui.components.InstrumentSubpageTopBar
import io.gatta.core.ui.components.InstrumentTextFieldBox
import io.gatta.core.ui.components.InstrumentType
import io.gatta.core.ui.components.LocalInstrumentPalette
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Text

/**
 * 极简仪器风知识库页：完全遵循 LocalInstrumentPalette（INK / PAPER / VEIL）。
 */
@Composable
internal fun KnowledgeScreen(
    onBack: () -> Unit,
    onUseInChat: (KnowledgeEntry) -> Unit = {},
    onOrganize: (String) -> Unit = {},
) {
    val palette = LocalInstrumentPalette.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var sections by remember { mutableStateOf<List<KnowledgeSection>>(emptyList()) }
    var query by remember { mutableStateOf("") }
    var activeSection by remember { mutableStateOf<String?>(null) }
    var detail by remember { mutableStateOf<KnowledgeEntry?>(null) }
    var inboxCount by remember { mutableIntStateOf(0) }
    var notice by remember { mutableStateOf<String?>(null) }
    var refreshKey by remember { mutableIntStateOf(0) }

    LaunchedEffect(refreshKey) {
        sections = withContext(Dispatchers.IO) { KnowledgeRepository.sections() }
        inboxCount = withContext(Dispatchers.IO) { KnowledgeRepository.inboxFiles().size }
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val result = withContext(Dispatchers.IO) { KnowledgeIngest.ingest(context, uri) }
            notice = result.message
            refreshKey++
        }
    }

    val visible = remember(sections, query, activeSection) {
        val needle = query.trim()
        sections
            .filter { activeSection == null || it.name == activeSection }
            .mapNotNull { section ->
                val hits = if (needle.isEmpty()) {
                    section.entries
                } else {
                    section.entries.filter {
                        it.title.contains(needle, true) ||
                            it.body.contains(needle, true) ||
                            it.tags.any { tag -> tag.contains(needle, true) }
                    }
                }
                if (hits.isEmpty()) null else KnowledgeSection(section.name, hits)
            }
    }

    BackHandler {
        if (detail != null) detail = null else onBack()
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(palette.canvas),
    ) {
        InstrumentSubpageTopBar(
            title = detail?.title ?: "KNOWLEDGE BASE",
            subtitle = if (detail == null) "${sections.sumOf { it.count }} ENTRIES" else detail?.section,
            onBack = { if (detail != null) detail = null else onBack() },
            rightAction = if (detail == null) {
                {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        if (inboxCount > 0) {
                            Text(
                                text = AppStrings.get(R.string.ks_000, inboxCount),
                                style = InstrumentType.monoCaption.copy(fontWeight = FontWeight.SemiBold),
                                color = palette.textPrimary,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(palette.surface)
                                    .border(0.75.dp, palette.lineStrong, RoundedCornerShape(8.dp))
                                    .clickable { onOrganize(KnowledgeOrganizer.prompt()) }
                                    .padding(horizontal = 8.dp, vertical = 5.dp),
                            )
                        }
                        Text(
                            text = AppStrings.get(R.string.ks_001),
                            style = InstrumentType.monoCaption.copy(fontWeight = FontWeight.SemiBold),
                            color = Color.White,
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(palette.accent)
                                .clickable {
                                    picker.launch(
                                        arrayOf(
                                            "text/markdown", "text/plain", "application/json",
                                            "application/zip", "application/x-zip-compressed", "*/*",
                                        ),
                                    )
                                }
                                .padding(horizontal = 9.dp, vertical = 5.dp),
                        )
                    }
                }
            } else {
                null
            },
        )

        val current = detail
        if (current != null) {
            InstrumentKnowledgeDetail(entry = current, onUse = { onUseInChat(current) })
            return@Column
        }

        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            InstrumentTextFieldBox(
                value = query,
                onValueChange = { query = it },
                placeholder = AppStrings.get(R.string.ks_002),
                leadingIcon = Icons.Rounded.Search,
            )

            if (sections.isNotEmpty()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                ) {
                    KnowledgeFilterChip(
                        label = "ALL ${sections.sumOf { it.count }}",
                        active = activeSection == null,
                        onClick = { activeSection = null },
                    )
                    sections.forEach { section ->
                        KnowledgeFilterChip(
                            label = "${section.name} ${section.count}",
                            active = activeSection == section.name,
                            onClick = {
                                activeSection = if (activeSection == section.name) null else section.name
                            },
                        )
                    }
                }
            }

            notice?.let { text ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(palette.accentSoft)
                        .border(0.75.dp, palette.accent.copy(alpha = 0.55f), RoundedCornerShape(12.dp))
                        .padding(horizontal = 12.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = text,
                        style = InstrumentType.monoCaption,
                        color = palette.textPrimary,
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "✕",
                        style = InstrumentType.monoCaption,
                        color = palette.accent,
                        modifier = Modifier.clickable { notice = null }.padding(4.dp),
                    )
                }
            }

            when {
                sections.isEmpty() -> InstrumentCard {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text("EMPTY KNOWLEDGE BASE", style = InstrumentType.sectionHeader, color = palette.accent)
                        Text(
                            text = AppStrings.get(R.string.ks_003),
                            style = InstrumentType.monoCaption,
                            color = palette.textSecondary,
                        )
                    }
                }
                visible.isEmpty() -> InstrumentCard {
                    Box(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 24.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(AppStrings.get(R.string.ks_004), style = InstrumentType.monoBody, color = palette.textMuted)
                    }
                }
                else -> visible.forEach { section ->
                    InstrumentSectionHeader(title = section.name, trailingText = "${section.count}")
                    section.entries.forEach { entry ->
                        InstrumentCard(
                            modifier = Modifier.clickable { detail = entry },
                        ) {
                            Text(
                                text = entry.title,
                                style = InstrumentType.rowTitle.copy(fontWeight = FontWeight.SemiBold),
                                color = palette.textPrimary,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (entry.summary.isNotBlank()) {
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    text = entry.summary,
                                    style = InstrumentType.monoCaption,
                                    color = palette.textSecondary,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            if (entry.tags.isNotEmpty()) {
                                Spacer(Modifier.height(6.dp))
                                Text(
                                    text = entry.tags.take(4).joinToString("  ") { "#$it" },
                                    style = InstrumentType.monoCaption,
                                    color = palette.accent,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}

@Composable
private fun KnowledgeFilterChip(label: String, active: Boolean, onClick: () -> Unit) {
    val palette = LocalInstrumentPalette.current
    Text(
        text = label,
        style = InstrumentType.monoCaption.copy(fontWeight = if (active) FontWeight.Bold else FontWeight.Medium),
        color = if (active) Color.White else palette.textSecondary,
        modifier = Modifier
            .clip(CircleShape)
            .background(if (active) palette.accent else palette.surface)
            .border(0.75.dp, if (active) palette.accent else palette.lineSubtle, CircleShape)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 6.dp),
    )
}

@Composable
private fun InstrumentKnowledgeDetail(entry: KnowledgeEntry, onUse: () -> Unit) {
    val palette = LocalInstrumentPalette.current
    Column(
        modifier = Modifier
            .fillMaxSize()
            .navigationBarsPadding(),
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = buildString {
                    append(entry.section.uppercase())
                    entry.updated?.takeIf { it.isNotBlank() }?.let { append(" · ").append(it) }
                },
                style = InstrumentType.sectionHeader,
                color = palette.textMuted,
            )
            if (entry.tags.isNotEmpty()) {
                Text(
                    text = entry.tags.joinToString("  ") { "#$it" },
                    style = InstrumentType.monoCaption,
                    color = palette.accent,
                )
            }
            SelectionContainer {
                Text(
                    text = entry.body,
                    style = InstrumentType.monoBody.copy(
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Normal,
                        lineHeight = 22.sp,
                    ),
                    color = palette.textPrimary,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(palette.code)
                        .border(0.75.dp, palette.lineSubtle, RoundedCornerShape(14.dp))
                        .padding(14.dp),
                )
            }
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .background(palette.headerBg)
                .padding(horizontal = 16.dp, vertical = 10.dp),
        ) {
            InstrumentPrimaryButton(
                text = AppStrings.get(R.string.ks_005),
                onClick = onUse,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}
