package io.gatta.core.ui.screens.characters

import io.gatta.core.AppStrings
import io.gatta.core.R
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.gatta.core.ui.app.CharacterLibraryStore
import io.gatta.core.ui.components.GattaTextButton
import io.gatta.core.ui.components.MiuixScaffoldPage
import top.yukonga.miuix.kmp.basic.ButtonDefaults

@Composable
internal fun CharacterPersonaScreen(store: CharacterLibraryStore, onBack: () -> Unit) {
    MiuixScaffoldPage(title = AppStrings.get(R.string.ccs2_000), onBack = onBack, modifier = Modifier.imePadding()) {
        item { CharacterPageMessage(AppStrings.get(R.string.ccs2_001)) }
        item(key = "name") { CharacterTextField(AppStrings.get(R.string.ccs2_002), store.personaDraft.name, { store.updatePersona(name = it) }, !store.busy, singleLine = true) }
        item(key = "persona") { CharacterTextField(AppStrings.get(R.string.ccs2_003), store.personaDraft.description, { store.updatePersona(description = it) }, !store.busy, minLines = 6) }
        item(key = "save") {
            GattaTextButton(AppStrings.get(R.string.ccs2_004), onClick = { store.savePersona(onBack) }, enabled = !store.busy,
                modifier = Modifier.fillMaxWidth().padding(16.dp), colors = ButtonDefaults.textButtonColorsPrimary())
        }
    }
}

@Composable
internal fun CharacterMemoryScreen(id: String, store: CharacterLibraryStore, onBack: () -> Unit) {
    MiuixScaffoldPage(title = AppStrings.get(R.string.ccs2_005), onBack = onBack, modifier = Modifier.imePadding()) {
        item { CharacterPageMessage(AppStrings.get(R.string.ccs2_006)) }
        item(key = "memory") {
            CharacterTextField(AppStrings.get(R.string.ccs2_007), store.memoryDraft, store::updateMemory, !store.busy, minLines = 10)
        }
        item(key = "actions") {
            Row(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                GattaTextButton(AppStrings.get(R.string.ccs2_008), onClick = { store.loadMemory(id, force = true) }, enabled = !store.busy, modifier = Modifier.weight(1f))
                GattaTextButton(AppStrings.get(R.string.ccs2_009), onClick = { store.saveMemory(id) }, enabled = !store.busy, modifier = Modifier.weight(1f), colors = ButtonDefaults.textButtonColorsPrimary())
            }
        }
    }
}
