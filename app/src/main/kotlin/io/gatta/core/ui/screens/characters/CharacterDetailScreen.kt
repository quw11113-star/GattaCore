package io.gatta.core.ui.screens.characters

import io.gatta.core.AppStrings
import io.gatta.core.R
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.gatta.core.agent.roleplay.CharacterCardFormat
import io.gatta.core.agent.roleplay.CharacterMacros
import io.gatta.core.agent.roleplay.RoleplayBinding
import io.gatta.core.ui.app.CharacterLibraryStore
import io.gatta.core.ui.components.GattaArrowPreference
import io.gatta.core.ui.components.GattaPreferenceDivider
import io.gatta.core.ui.components.GattaPreferenceGroup
import io.gatta.core.ui.components.GattaPreferenceGroupTitle
import io.gatta.core.ui.components.GattaSwitchPreference
import io.gatta.core.ui.components.GattaWindowDialog
import io.gatta.core.ui.components.ItemDescriptionDialog
import io.gatta.core.ui.components.MiuixDialogActions
import io.gatta.core.ui.components.MiuixScaffoldPage
import io.gatta.core.ui.navigation.AppRoute
import top.yukonga.miuix.kmp.basic.BasicComponentColors
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme


internal fun greetingTitle(index: Int) = if (index == 0) AppStrings.get(R.string.cds_000) else AppStrings.get(R.string.cds_001, index + 1)

private data class CharacterTextPreview(val title: String, val text: String)

@Composable
internal fun CharacterDetailScreen(
    id: String,
    store: CharacterLibraryStore,
    onNavigate: (AppRoute) -> Unit,
    onBack: () -> Unit,
    onStart: (RoleplayBinding, String) -> Unit,
) {
    var showCompatibility by rememberSaveable(id) { mutableStateOf(false) }
    var showDeleteConfirm by rememberSaveable(id) { mutableStateOf(false) }
    var preview by remember(id) { mutableStateOf<CharacterTextPreview?>(null) }
    val pngExporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("image/png")) {
        if (it != null) store.export(id, CharacterCardFormat.PNG, it)
    }
    val jsonExporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) {
        if (it != null) store.export(id, CharacterCardFormat.JSON, it)
    }
    val avatarPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) store.changeAvatar(id, uri)
    }
    val profile = store.selected?.takeIf { it.id == id }
    MiuixScaffoldPage(title = "", onBack = onBack, compactTitle = true) {
        if (profile == null) {
            item { CharacterPageMessage(if (store.busy) AppStrings.get(R.string.cds_002) else AppStrings.get(R.string.cds_003)) }
            return@MiuixScaffoldPage
        }
        val userName = if (store.usePersona) store.persona.name.ifBlank { AppStrings.get(R.string.cds_004) } else AppStrings.get(R.string.cds_005)
        item(key = "hero") {
            CharacterHero(
                profile = profile,
                busy = store.busy,
                onChangeAvatar = { avatarPicker.launch("image/*") },
                onToggleFavorite = { store.toggleFavorite(id) },
                onStart = { store.startConversation(id, onStart) },
                onReadDescription = {
                    preview = CharacterTextPreview(
                        AppStrings.get(R.string.cds_006),
                        CharacterMacros.expand(profile.card.description, profile.card, userName),
                    )
                },
                userName = userName,
            )
        }
        item(key = "persona") {
            GattaPreferenceGroup {
                GattaSwitchPreference(
                    title = AppStrings.get(R.string.cds_007),
                    summary = store.persona.name.ifBlank { AppStrings.get(R.string.cds_008) },
                    checked = store.usePersona,
                    onCheckedChange = { store.usePersona = it },
                )
                GattaPreferenceDivider(hasLeading = false)
                GattaArrowPreference(title = AppStrings.get(R.string.cds_009), onClick = { onNavigate(AppRoute.CharacterPersona) })
            }
        }
        item(key = "greetings-title") { GattaPreferenceGroupTitle(AppStrings.get(R.string.cds_010)) }
        item(key = "greetings") {
            // 预览与开始对话后看到的文本一致：宏按当前是否使用人设展开。
            val greetings = remember(profile.card, userName) {
                (listOf(profile.card.firstMessage) + profile.card.alternateGreetings)
                    .map { CharacterMacros.expand(it, profile.card, userName) }
            }
            GreetingPager(
                greetings = greetings,
                selected = store.greetingIndex,
                onSelect = { store.greetingIndex = it },
                onRead = { index -> preview = CharacterTextPreview(greetingTitle(index), greetings[index]) },
            )
        }
        item(key = "management-title") { GattaPreferenceGroupTitle(AppStrings.get(R.string.cds_011)) }
        item(key = "management") {
            GattaPreferenceGroup {
                GattaArrowPreference(title = AppStrings.get(R.string.cds_012), enabled = !store.busy, onClick = {
                    store.discardEditor()
                    onNavigate(AppRoute.CharacterEditor(id))
                })
                GattaPreferenceDivider(hasLeading = false)
                GattaArrowPreference(title = AppStrings.get(R.string.cds_013), summary = AppStrings.get(R.string.cds_014), onClick = {
                    onNavigate(AppRoute.CharacterMemory(id))
                })
                GattaPreferenceDivider(hasLeading = false)
                GattaArrowPreference(title = AppStrings.get(R.string.cds_015), enabled = !store.busy, onClick = {
                    store.duplicate(id) { onNavigate(AppRoute.CharacterDetail(it)) }
                })
                GattaPreferenceDivider(hasLeading = false)
                GattaArrowPreference(
                    title = AppStrings.get(R.string.cds_016),
                    enabled = !store.busy,
                    onClick = { pngExporter.launch(characterExportName(profile.card.name, "png")) },
                )
                GattaPreferenceDivider(hasLeading = false)
                GattaArrowPreference(
                    title = AppStrings.get(R.string.cds_017),
                    enabled = !store.busy,
                    onClick = { jsonExporter.launch(characterExportName(profile.card.name, "json")) },
                )
            }
        }
        if (store.compatibilityWarnings.isNotEmpty()) {
            item(key = "compatibility") {
                GattaPreferenceGroup {
                    GattaArrowPreference(
                        title = AppStrings.get(R.string.cds_018),
                        summary = AppStrings.get(R.string.cds_019, store.compatibilityWarnings.size),
                        onClick = { showCompatibility = !showCompatibility },
                    )
                    if (showCompatibility) {
                        store.compatibilityWarnings.forEach { warning ->
                            Text(
                                text = warning,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                                style = MiuixTheme.textStyles.body2,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            )
                        }
                    }
                }
            }
        }
        // 破坏性操作单独成组并放在页面末尾，与日常管理操作拉开距离。
        item(key = "danger") {
            GattaPreferenceGroup {
                GattaArrowPreference(
                    title = AppStrings.get(R.string.cds_020),
                    titleColor = BasicComponentColors(
                        color = MiuixTheme.colorScheme.error,
                        disabledColor = MiuixTheme.colorScheme.disabledOnSurface,
                    ),
                    enabled = !store.busy,
                    onClick = { showDeleteConfirm = true },
                )
            }
        }
    }

    if (showDeleteConfirm && profile != null) {
        GattaWindowDialog(
            show = true,
            title = AppStrings.get(R.string.cds_021),
            summary = AppStrings.get(R.string.cds_022, profile.card.name),
            onDismissRequest = { showDeleteConfirm = false },
        ) {
            MiuixDialogActions(
                confirmText = AppStrings.get(R.string.cds_023),
                destructive = true,
                confirmEnabled = !store.busy,
                onCancel = { showDeleteConfirm = false },
                onConfirm = {
                    showDeleteConfirm = false
                    store.delete(id) { onBack() }
                },
            )
        }
    }

    preview?.let { current ->
        ItemDescriptionDialog(
            title = current.title,
            description = current.text,
            onDismiss = { preview = null },
        )
    }
}

private fun characterExportName(name: String, extension: String): String {
    val basename = name.map { if (it.isISOControl() || it in "\\/:*?\"<>|") '_' else it }
        .joinToString("").trim().trimEnd('.').take(64).ifBlank { AppStrings.get(R.string.cds_024) }
    return "$basename.$extension"
}
