package io.gatta.core.ui.screens.preset

import io.gatta.core.R
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import io.gatta.core.agent.preset.PresetChoice
import io.gatta.core.agent.preset.PresetScope
import io.gatta.core.agent.preset.ObfuscationLevel
import io.gatta.core.agent.preset.PromptObfuscator
import io.gatta.core.agent.preset.PromptPresetCatalog
import io.gatta.core.agent.preset.PromptPresetComposer
import io.gatta.core.agent.preset.PromptPresetFiles
import io.gatta.core.agent.preset.PromptPresetImporter
import io.gatta.core.ui.components.GattaSwitch
import io.gatta.core.ui.components.GattaPreferenceGroup
import io.gatta.core.ui.components.GattaPreferenceGroupTitle
import io.gatta.core.ui.components.GattaTextButton
import io.gatta.core.ui.components.MiuixScaffoldPage
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 提示词预设生成器：勾选模块、拼成一段系统提示词，
 * 既可以直接导出 JSON 交给新角色 / Provider 使用，也可以把已有文件导入回来继续编辑。
 */
@Composable
internal fun PromptPresetScreen(
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    val catalog = remember { runCatching { PromptPresetCatalog.load(context) }.getOrNull() }

    if (catalog == null) {
        MiuixScaffoldPage(title = context.getString(R.string.pps_000), onBack = onBack) {
            item(key = "missing") {
                Text(
                    text = context.getString(R.string.pps_001),
                    style = MiuixTheme.textStyles.footnote1,
                    modifier = Modifier.padding(16.dp),
                )
            }
        }
        return
    }

    var agentName by remember { mutableStateOf("") }
    var agentRole by remember { mutableStateOf("") }
    var personality by remember { mutableStateOf("") }
    var userName by remember { mutableStateOf(context.getString(R.string.pps_002)) }
    var wordsText by remember { mutableStateOf("800") }
    // 目标通道：对话（角色卡）与工作（Provider）分开产出，互不干扰。
    var presetScope by remember { mutableStateOf(PresetScope.DIALOG) }
    var selected by remember { mutableStateOf(catalog.defaultSelectedIn(PresetScope.DIALOG)) }
    var choices by remember { mutableStateOf(catalog.defaultChoicesIn(PresetScope.DIALOG)) }
    var preview by remember { mutableStateOf("") }
    var manual by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }
    // 隐藏强度：控制导出/拼接时是否对提示词编码，避免明文流出。
    var obfuscation by remember { mutableStateOf(ObfuscationLevel.NONE) }
    // 模块槽位覆盖：module id -> prefix/system/beforeuser/suffix，空串表示自动。
    var slotOverrides by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    // 模块敏感覆盖：module id -> 是否算敏感模块，只影响「仅敏感」隐藏档。
    var sensitiveOverrides by remember { mutableStateOf<Map<String, Boolean>>(emptyMap()) }

    val effectiveCatalog = catalog.copy(
        modules = catalog.modules.map { module ->
            module.copy(
                slot = slotOverrides[module.id] ?: module.slot,
                sensitive = sensitiveOverrides[module.id] ?: module.sensitive,
            )
        },
    )

    val rebuild: (Set<String>, Map<String, Int>, PresetScope) -> Unit = { nextSelected, nextChoices, nextScope ->
        preview = PromptPresetComposer.compose(
            catalog = effectiveCatalog,
            selected = nextSelected,
            choices = nextChoices,
            agentName = agentName,
            agentRole = agentRole,
            personality = personality,
            userName = userName,
            words = wordsText.toIntOrNull() ?: 800,
            scope = nextScope,
            obfuscation = obfuscation,
        )
    }

    /** 切换通道时重算默认勾选，并清掉不属于该通道的历史勾选，避免把只属于另一条通道的模块带过去。 */
    val switchScope: (PresetScope) -> Unit = { nextScope ->
        val allowedModules = catalog.modulesIn(nextScope).map { it.id }.toSet()
        val allowedChoices = catalog.choicesIn(nextScope).associate { it.id to it.defaultIndex }
        val nextSelected = (selected intersect allowedModules).ifEmpty { catalog.defaultSelectedIn(nextScope) }
        val nextChoices = choices.filterKeys { allowedChoices.containsKey(it) }
            .mapValues { (id, index) ->
                val choice = catalog.choicesIn(nextScope).firstOrNull { it.id == id }
                if (choice == null || index !in 1..choice.options.size) allowedChoices.getValue(id) else index
            }
            .toMutableMap()
            .apply { allowedChoices.forEach { (id, def) -> putIfAbsent(id, def) } }
        presetScope = nextScope
        selected = nextSelected
        choices = nextChoices
        manual = false
        rebuild(nextSelected, nextChoices, nextScope)
        status = context.getString(R.string.pps_003, nextScope.label)
    }

    LaunchedEffect(Unit) {
        if (preview.isBlank()) rebuild(selected, choices, presetScope)
    }


    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            coroutineScope.launch {
                runCatching { PromptPresetFiles.readText(context, uri) }
                    .onSuccess { raw ->
                        val prompt = PromptPresetImporter.toPromptText(raw)
                        if (prompt.isBlank()) {
                            status = context.getString(R.string.pps_004)
                        } else {
                            preview = prompt
                            manual = true
                            status = context.getString(R.string.pps_005, prompt.length)
                        }
                    }
                    .onFailure { status = context.getString(R.string.pps_006, it.message) }
            }
        }
    }

    val exporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) {
            coroutineScope.launch {
                val json = PromptPresetComposer.exportJson(
                    catalog = effectiveCatalog,
                    selected = selected,
                    choices = choices,
                    agentName = agentName,
                    agentRole = agentRole,
                    personality = personality,
                    userName = userName,
                    words = wordsText.toIntOrNull() ?: 800,
                    promptText = preview,
                    scope = presetScope,
                    obfuscation = obfuscation,
                )
                runCatching { PromptPresetFiles.writeText(context, uri, json) }
                    .onSuccess { status = context.getString(R.string.pps_007) }
                    .onFailure { status = context.getString(R.string.pps_008, it.message) }
            }
        }
    }

    MiuixScaffoldPage(
        title = context.getString(R.string.pps_009),
        onBack = onBack,
        modifier = Modifier.imePadding(),
        actions = {
            GattaTextButton(
                text = context.getString(R.string.pps_010),
                onClick = {
                    val safeName = agentName.ifBlank { "prompt_preset" } + "_" + presetScope.id
                    exporter.launch("${safeName}_preset.json")
                },
            )
        },
    ) {
        item(key = "intro") {
            Text(
                text = context.getString(R.string.pps_011),
                style = MiuixTheme.textStyles.footnote2,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
        }

        item(key = "scope-title") { GattaPreferenceGroupTitle(context.getString(R.string.pps_012)) }
        item(key = "scope") {
            Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    PresetScope.entries.forEach { option ->
                        GattaTextButton(
                            text = option.label,
                            onClick = { if (presetScope != option) switchScope(option) },
                            colors = if (presetScope == option) ButtonDefaults.textButtonColorsPrimary() else ButtonDefaults.textButtonColors(),
                        )
                    }
                }
                Text(
                    text = scopeHint(presetScope, context),
                    style = MiuixTheme.textStyles.footnote2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    modifier = Modifier.padding(top = 6.dp),
                )
            }
        }

        item(key = "hide-title") { GattaPreferenceGroupTitle(context.getString(R.string.pps_013)) }
        item(key = "hide") {
            Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    ObfuscationLevel.entries.chunked(3).forEach { line ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            line.forEach { option ->
                                GattaTextButton(
                                    text = option.label,
                                    onClick = {
                                        if (obfuscation != option) {
                                            obfuscation = option
                                            manual = false
                                            rebuild(selected, choices, presetScope)
                                            status = context.getString(R.string.pps_014, option.label)
                                        }
                                    },
                                    colors = if (obfuscation == option) ButtonDefaults.textButtonColorsPrimary()
                                    else ButtonDefaults.textButtonColors(),
                                )
                            }
                        }
                    }
                }
                Text(
                    text = obfuscation.hint,
                    style = MiuixTheme.textStyles.footnote2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    modifier = Modifier.padding(top = 6.dp),
                )
                PromptObfuscator.riskNote(preview, obfuscation)?.let { note ->
                    Text(
                        text = note,
                        style = MiuixTheme.textStyles.footnote2,
                        color = MiuixTheme.colorScheme.error,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
            }
        }

        item(key = "base-title") { GattaPreferenceGroupTitle(context.getString(R.string.pps_015)) }
        item(key = "agent-name") {
            PresetTextField(context.getString(R.string.pps_016), agentName, { agentName = it; if (!manual) rebuild(selected, choices, presetScope) }, singleLine = true)
        }
        item(key = "agent-role") {
            PresetTextField(context.getString(R.string.pps_017), agentRole, { agentRole = it; if (!manual) rebuild(selected, choices, presetScope) }, singleLine = true)
        }
        item(key = "personality") {
            PresetTextField(context.getString(R.string.pps_018), personality, { personality = it; if (!manual) rebuild(selected, choices, presetScope) })
        }
        item(key = "user-name") {
            PresetTextField(context.getString(R.string.pps_019), userName, { userName = it; if (!manual) rebuild(selected, choices, presetScope) }, singleLine = true)
        }
        item(key = "words") {
            PresetTextField(context.getString(R.string.pps_020), wordsText, {
                wordsText = it.filter { ch -> ch.isDigit() }.take(5)
                if (!manual) rebuild(selected, choices, presetScope)
            }, singleLine = true)
        }

        item(key = "scheme-title") { GattaPreferenceGroupTitle(context.getString(R.string.pps_021)) }
        item(key = "scheme") {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                GattaTextButton(
                    text = context.getString(R.string.pps_022),
                    onClick = {
                        val next = catalog.defaultSelectedIn(presetScope)
                        selected = next
                        manual = false
                        rebuild(next, choices, presetScope)
                        status = context.getString(R.string.pps_023, presetScope.label)
                    },
                )
                GattaTextButton(
                    text = context.getString(R.string.pps_024),
                    onClick = {
                        val next = catalog.modulesIn(presetScope).map { it.id }.toSet()
                        selected = next
                        manual = false
                        rebuild(next, choices, presetScope)
                        status = context.getString(R.string.pps_025, presetScope.label)
                    },
                )
                GattaTextButton(
                    text = context.getString(R.string.pps_026),
                    onClick = {
                        selected = emptySet()
                        manual = false
                        rebuild(emptySet(), choices, presetScope)
                        status = context.getString(R.string.pps_027)
                    },
                )
                GattaTextButton(
                    text = context.getString(R.string.pps_028),
                    onClick = {
                        manual = false
                        rebuild(selected, choices, presetScope)
                        status = context.getString(R.string.pps_029)
                    },
                    colors = ButtonDefaults.textButtonColorsPrimary(),
                )
            }
        }

        item(key = "scheme-hint") {
            Text(
                text = context.getString(R.string.pps_030),
                style = MiuixTheme.textStyles.footnote2,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp),
            )
        }

        item(key = "jailbreak-title") { GattaPreferenceGroupTitle(context.getString(R.string.pps_031)) }
        presetChoiceItems(
            groups = catalog.choicesIn(presetScope).filter { it.position.equals("head", ignoreCase = true) },
            selectedChoices = choices,
            context = context,
        ) { id, index ->
            val next = choices + (id to index)
            choices = next
            if (!manual) rebuild(selected, next, presetScope)
        }

        effectiveCatalog.modulesIn(presetScope).map { it.group }.distinct().forEach { group ->
            item(key = "group-$group") { GattaPreferenceGroupTitle(group) }
            effectiveCatalog.modulesIn(presetScope).filter { it.group == group }.forEach { module ->
                item(key = "module-${module.id}") {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        PresetToggleRow(
                            title = module.name,
                            summary = module.summary,
                            checked = selected.contains(module.id),
                            onCheckedChange = { checked ->
                                val next = if (checked) selected + module.id else selected - module.id
                                selected = next
                                if (!manual) rebuild(next, choices, presetScope)
                            },
                        )
                        if (selected.contains(module.id)) {
                            val currentSlot = module.slot.trim().lowercase()
                            Column(
                                modifier = Modifier.fillMaxWidth()
                                    .padding(start = 16.dp, end = 16.dp, bottom = 8.dp),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = context.getString(R.string.pps_032),
                                        style = MiuixTheme.textStyles.footnote2,
                                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                    )
                                    PresetSlotOptions.forEach { option ->
                                        GattaTextButton(
                                            text = context.getString(option.second),
                                            onClick = {
                                                slotOverrides = slotOverrides.toMutableMap()
                                                    .apply { put(module.id, option.first) }
                                                if (!manual) rebuild(selected, choices, presetScope)
                                            },
                                            colors = if (currentSlot == option.first) {
                                                ButtonDefaults.textButtonColorsPrimary()
                                            } else {
                                                ButtonDefaults.textButtonColors()
                                            },
                                        )
                                    }
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = context.getString(R.string.pps_033),
                                        style = MiuixTheme.textStyles.footnote2,
                                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                    )
                                    GattaTextButton(
                                        text = if (module.sensitive) context.getString(R.string.pps_034) else context.getString(R.string.pps_035),
                                        onClick = {
                                            sensitiveOverrides = sensitiveOverrides.toMutableMap()
                                                .apply { put(module.id, !module.sensitive) }
                                            if (!manual) rebuild(selected, choices, presetScope)
                                        },
                                        colors = if (module.sensitive) {
                                            ButtonDefaults.textButtonColorsPrimary()
                                        } else {
                                            ButtonDefaults.textButtonColors()
                                        },
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        item(key = "choice-title") { GattaPreferenceGroupTitle(context.getString(R.string.pps_036)) }
        presetChoiceItems(
            groups = catalog.choicesIn(presetScope).filterNot { it.position.equals("head", ignoreCase = true) },
            selectedChoices = choices,
            context = context,
        ) { id, index ->

            val next = choices + (id to index)
            choices = next
            if (!manual) rebuild(selected, next, presetScope)
        }

        item(key = "preview-title") { GattaPreferenceGroupTitle(context.getString(R.string.pps_037)) }
        item(key = "preview") {
            TextField(
                value = preview,
                onValueChange = {
                    preview = it
                    manual = true
                },
                label = context.getString(R.string.pps_038),
                minLines = 10,
                maxLines = 30,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
            )
        }

        item(key = "import-export") {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                GattaTextButton(
                    text = context.getString(R.string.pps_039),
                    onClick = {
                        importer.launch(arrayOf("application/json", "text/plain", "application/octet-stream"))
                    },
                )
                GattaTextButton(
                    text = context.getString(R.string.pps_040),
                    onClick = {
                        val safeName = agentName.ifBlank { "prompt_preset" } + "_" + presetScope.id
                        exporter.launch("${safeName}_preset.json")
                    },
                    colors = ButtonDefaults.textButtonColorsPrimary(),
                )
            }
        }

        item(key = "status") {
            Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
                Text(
                    text = status ?: context.getString(R.string.pps_041),
                    style = MiuixTheme.textStyles.footnote2,
                    color = if (status == null) MiuixTheme.colorScheme.onSurfaceVariantSummary else MiuixTheme.colorScheme.primary,
                )
            }
        }

        item(key = "usage") {
            GattaPreferenceGroup(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
            ) {
                Text(
                    text = context.getString(R.string.pps_042),
                    style = MiuixTheme.textStyles.footnote2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    modifier = Modifier.padding(12.dp),
                )
            }
        }
    }
}

/** 各通道的一句话说明，直接告诉用户这段文本会落到哪里。 */
private fun scopeHint(scope: PresetScope, context: android.content.Context): String = when (scope) {
    PresetScope.DIALOG ->
        context.getString(R.string.pps_043)
    PresetScope.WORK ->
        context.getString(R.string.pps_044)
    PresetScope.ALL ->
        context.getString(R.string.pps_045)
}

@Composable
private fun PresetTextField(
    label: String,
    value: String,
    onChange: (String) -> Unit,
    singleLine: Boolean = false,
) {
    TextField(
        value = value,
        onValueChange = onChange,
        label = label,
        singleLine = singleLine,
        minLines = if (singleLine) 1 else 2,
        maxLines = if (singleLine) 1 else 6,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
    )
}

@Composable
private fun PresetToggleRow(
    title: String,
    summary: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(text = title, style = MiuixTheme.textStyles.footnote1)
            if (summary.isNotBlank()) {
                Text(
                    text = summary,
                    style = MiuixTheme.textStyles.footnote2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
            }
        }
        GattaSwitch(checked = checked, onCheckedChange = onCheckedChange)
    }
}


private fun LazyListScope.presetChoiceItems(
    groups: List<PresetChoice>,
    selectedChoices: Map<String, Int>,
    context: android.content.Context,
    onSelect: (String, Int) -> Unit,
) {
    groups.forEach { choice ->
        item(key = "choice-title-${choice.id}") {
            Text(
                text = choice.title,
                style = MiuixTheme.textStyles.footnote1,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
            )
        }
        choice.options.forEachIndexed { index, option ->
            item(key = "choice-${option.id}") {
                PresetToggleRow(
                    title = option.label,
                    summary = if (option.content.isBlank()) context.getString(R.string.pps_046) else context.getString(R.string.pps_047, option.content.length),
                    checked = (selectedChoices[choice.id] ?: choice.defaultIndex) == index + 1,
                    onCheckedChange = { onSelect(choice.id, index + 1) },
                )
            }
        }
    }
}

/** 槽位选项：第一项为空串，表示按默认规则排序。 */
private val PresetSlotOptions: List<Pair<String, Int>> = listOf(
    "" to R.string.pps_048,
    "prefix" to R.string.pps_049,
    "system" to R.string.pps_050,
    "beforeuser" to R.string.pps_051,
    "suffix" to R.string.pps_052,
)
