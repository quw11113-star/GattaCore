package io.gatta.core.ui.screens.characters

import io.gatta.core.R
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import io.gatta.core.agent.preset.PromptPresetFiles
import io.gatta.core.agent.preset.PromptPresetImporter
import io.gatta.core.ui.app.CharacterLibraryStore
import io.gatta.core.ui.components.GattaArrowPreference
import io.gatta.core.ui.components.GattaCard
import io.gatta.core.ui.components.GattaPreferenceGroup
import io.gatta.core.ui.components.GattaPreferenceGroupTitle
import io.gatta.core.ui.components.GattaTextButton
import io.gatta.core.ui.components.MiuixScaffoldPage
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
internal fun CharacterEditorScreen(
    id: String?,
    store: CharacterLibraryStore,
    onBack: () -> Unit,
    onSaved: (String) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var promptImportStatus by rememberSaveable { mutableStateOf<String?>(null) }
    var promptAppendMode by rememberSaveable { mutableStateOf(true) }
    val promptImporter = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            scope.launch {
                runCatching { PromptPresetFiles.readText(context, uri) }
                    .onSuccess { raw ->
                        val prompt = PromptPresetImporter.toPromptText(raw)
                        if (prompt.isBlank()) {
                            promptImportStatus = context.getString(R.string.ced_000)
                        } else {
                            val append = promptAppendMode
                            store.updateDraft { card ->
                                val existing = card.systemPrompt.trim()
                                val next = if (append && existing.isNotEmpty()) "$existing\n\n$prompt" else prompt
                                card.withEdits(systemPrompt = next)
                            }
                            promptImportStatus = if (append) {
                                context.getString(R.string.ced_001, prompt.length)
                            } else {
                                context.getString(R.string.ced_002, prompt.length)
                            }
                        }
                    }
                    .onFailure { promptImportStatus = context.getString(R.string.ced_003, it.message) }
            }
        }
    }
    var advanced by rememberSaveable { mutableStateOf(false) }
    var worldbookExpanded by rememberSaveable { mutableStateOf(false) }
    var worldbookEntry by rememberSaveable { mutableStateOf<Int?>(null) }
    val card = store.draft
    MiuixScaffoldPage(
        title = if (id == null) context.getString(R.string.ced_004) else context.getString(R.string.ced_005),
        onBack = onBack,
        modifier = Modifier.imePadding(),
        actions = {
            IconButton(
                onClick = { store.saveEditor(onSaved) },
                enabled = !store.busy && store.draftName.isNotBlank(),
            ) {
                Icon(Icons.Rounded.Check, contentDescription = context.getString(R.string.ced_006))
            }
        },
    ) {
        if (card == null) {
            item { CharacterPageMessage(if (store.busy) context.getString(R.string.ced_007) else context.getString(R.string.ced_008)) }
            return@MiuixScaffoldPage
        }
        item(key = "name") { CharacterTextField(context.getString(R.string.ced_009), store.draftName, store::updateName, !store.busy, singleLine = true) }
        item(key = "description-title") { GattaPreferenceGroupTitle(context.getString(R.string.ced_010)) }
        item(key = "description") { CharacterTextField(context.getString(R.string.ced_011), card.description, { value -> store.updateDraft { it.withEdits(description = value) } }, !store.busy, minLines = 5) }
        item(key = "greeting-title") { GattaPreferenceGroupTitle(context.getString(R.string.ced_012)) }
        item(key = "greeting") { CharacterTextField(context.getString(R.string.ced_013), card.firstMessage, { value -> store.updateDraft { it.withEdits(firstMessage = value) } }, !store.busy) }
        itemsIndexed(card.alternateGreetings, key = { index, _ -> "alternate-$index" }) { index, value ->
            Row(
                modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextField(
                    value = value,
                    onValueChange = { updated ->
                        store.updateDraft { it.withEdits(alternateGreetings = it.alternateGreetings.toMutableList().apply { this[index] = updated }) }
                    },
                    label = context.getString(R.string.ced_014, index + 2),
                    enabled = !store.busy,
                    minLines = 2,
                    maxLines = 14,
                    modifier = Modifier.weight(1f).padding(vertical = 4.dp),
                )
                IconButton(
                    onClick = {
                        store.updateDraft { it.withEdits(alternateGreetings = it.alternateGreetings.filterIndexed { i, _ -> i != index }) }
                    },
                    enabled = !store.busy,
                    minWidth = 36.dp,
                    minHeight = 36.dp,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = context.getString(R.string.ced_015),
                        tint = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                }
            }
        }
        item(key = "add-greeting") {
            GattaTextButton(
                context.getString(R.string.ced_016),
                onClick = { store.updateDraft { it.withEdits(alternateGreetings = it.alternateGreetings + "") } },
                enabled = !store.busy,
                modifier = Modifier.padding(start = 16.dp, top = 2.dp),
            )
        }
        item(key = "advanced") {
            GattaPreferenceGroup(modifier = Modifier.padding(horizontal = CharacterCardPadding, vertical = 8.dp)) {
                GattaArrowPreference(
                    title = context.getString(R.string.ced_017),
                    summary = context.getString(R.string.ced_018),
                    onClick = { advanced = !advanced },
                )
            }
        }
        if (advanced) {
            item(key = "personality") { CharacterTextField(context.getString(R.string.ced_019), card.personality, { value -> store.updateDraft { it.withEdits(personality = value) } }, !store.busy) }
            item(key = "scenario") { CharacterTextField(context.getString(R.string.ced_020), card.scenario, { value -> store.updateDraft { it.withEdits(scenario = value) } }, !store.busy) }
            item(key = "examples") { CharacterTextField(context.getString(R.string.ced_021), card.exampleMessages, { value -> store.updateDraft { it.withEdits(exampleMessages = value) } }, !store.busy, minLines = 4) }
            item(key = "prompts-title") { GattaPreferenceGroupTitle(context.getString(R.string.ced_022)) }
            item(key = "system") { CharacterTextField(context.getString(R.string.ced_023), card.systemPrompt, { value -> store.updateDraft { it.withEdits(systemPrompt = value) } }, !store.busy) }
            item(key = "system-tools") {
                Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 2.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        GattaTextButton(
                            text = context.getString(R.string.ced_024),
                            onClick = {
                                promptAppendMode = true
                                promptImporter.launch(arrayOf("application/json", "text/plain", "application/octet-stream"))
                            },
                            enabled = !store.busy,
                        )
                        GattaTextButton(
                            text = context.getString(R.string.ced_025),
                            onClick = {
                                promptAppendMode = false
                                promptImporter.launch(arrayOf("application/json", "text/plain", "application/octet-stream"))
                            },
                            enabled = !store.busy,
                        )
                    }
                    promptImportStatus?.let { message ->
                        Text(
                            text = message,
                            style = MiuixTheme.textStyles.footnote2,
                            color = MiuixTheme.colorScheme.primary,
                            modifier = Modifier.padding(top = 4.dp),
                        )
                    }
                }
            }
            item(key = "post-history") { CharacterTextField(context.getString(R.string.ced_026), card.postHistoryInstructions, { value -> store.updateDraft { it.withEdits(postHistoryInstructions = value) } }, !store.busy) }
            item(key = "credits-title") { GattaPreferenceGroupTitle(context.getString(R.string.ced_027)) }
            item(key = "creator-notes") { CharacterTextField(context.getString(R.string.ced_028), card.creatorNotes, { value -> store.updateDraft { it.withEdits(creatorNotes = value) } }, !store.busy) }
            item(key = "tags") { CharacterTextField(context.getString(R.string.ced_029), card.tags.joinToString("\n"), { value -> store.updateDraft { it.withEdits(tags = value.lines()) } }, !store.busy) }
            item(key = "creator") { CharacterTextField(context.getString(R.string.ced_030), card.creator, { value -> store.updateDraft { it.withEdits(creator = value) } }, !store.busy, singleLine = true) }
            item(key = "version") { CharacterTextField(context.getString(R.string.ced_031), card.version, { value -> store.updateDraft { it.withEdits(version = value) } }, !store.busy, singleLine = true) }
            characterWorldbookEditor(
                store = store, expanded = worldbookExpanded, expandedEntry = worldbookEntry,
                onToggleExpanded = { worldbookExpanded = !worldbookExpanded },
                onExpandEntry = { worldbookEntry = it },
            )
            item(key = "compatibility") { CharacterPageMessage(context.getString(R.string.ced_032)) }
        }
        item(key = "save") {
            GattaTextButton(
                text = if (store.busy) context.getString(R.string.ced_033) else context.getString(R.string.ced_034),
                onClick = { store.saveEditor(onSaved) },
                enabled = !store.busy && store.draftName.isNotBlank(),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = CharacterCardPadding, vertical = 12.dp),
                colors = ButtonDefaults.textButtonColorsPrimary(),
            )
        }
    }
}

@Composable
internal fun CharacterTextField(
    label: String,
    value: String,
    onChange: (String) -> Unit,
    enabled: Boolean,
    singleLine: Boolean = false,
    minLines: Int = 2,
) {
    TextField(
        value = value, onValueChange = onChange, label = label, enabled = enabled,
        singleLine = singleLine, minLines = if (singleLine) 1 else minLines,
        maxLines = if (singleLine) 1 else 14,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
    )
}

@Composable
internal fun CharacterFieldGroupLabel(text: String) {
    Text(
        text = text,
        style = MiuixTheme.textStyles.footnote1,
        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp),
    )
}
