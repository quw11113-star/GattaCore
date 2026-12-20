package io.gatta.core.agent.preset

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.nio.charset.StandardCharsets
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 预设目录里的一个可开关提示词模块。 */
internal data class PresetModule(
    val id: String,
    val name: String,
    val role: String,
    val group: String,
    val summary: String,
    val defaultSelected: Boolean,
    val content: String,
    /** both 表示两条通道都适用；dialog 只进角色会话；work 只进普通会话。 */
    val scope: String = "both",
    /** 敏感模块：开启「仅敏感」隐藏档时只编码这些。 */
    val sensitive: Boolean = false,
    /** 目标槽位：prefix / system / beforeUser / suffix / depth。空串表示按默认规则排。 */
    val slot: String = "",
)

/** 单选组的单个选项；content 为空表示“不注入”。 */
internal data class PresetChoiceOption(
    val id: String,
    val label: String,
    val role: String,
    val content: String,
)

internal data class PresetChoice(
    val id: String,
    val title: String,
    val defaultIndex: Int,
    val options: List<PresetChoiceOption>,
    /** head 表示该组固定排在正文模块之前（破甲类），tail 表示排在之后。 */
    val position: String = "tail",
    /** both 表示两条通道都适用；dialog 只进角色会话；work 只进普通会话。 */
    val scope: String = "both",
    /** 敏感单选组：开启「仅敏感」隐藏档时，选中的那条内容会被编码。 */
    val sensitive: Boolean = false,
)

/**
 * 生成器的目标通道。
 *
 * GattaCore 的提示词有两条互斥通道：
 * - [DIALOG] 角色卡的 `data.system_prompt`，只在角色会话生效
 * - [WORK] Provider 的 `systemPrompt`，只在普通会话生效
 *   [源码] AgentPromptBuilder.buildSystemMessages() 的
 *   `if (roleplayContext == null && config.systemPrompt.isNotBlank())`
 *
 * 两条通道不会同时注入，所以也允许分开生成两份互不干扰的文本。
 */
internal enum class PresetScope(val id: String, val label: String) {
    ALL("all", "全部"),
    DIALOG("dialog", "对话"),
    WORK("work", "工作"),
    ;

    /** 模块/单选组的 scope 字段是否落在当前目标通道内。 */
    fun accepts(value: String): Boolean {
        val normalized = value.trim().lowercase()
        return when {
            this == ALL -> true
            normalized == "both" -> true
            else -> normalized == id
        }
    }
}


internal data class PresetCatalog(
    val version: String,
    val modules: List<PresetModule>,
    val choices: List<PresetChoice>,
) {
    val groups: List<String> get() = modules.map { it.group }.distinct()

    fun modulesOf(group: String): List<PresetModule> = modules.filter { it.group == group }

    fun defaultSelected(): Set<String> = modules.filter { it.defaultSelected }.map { it.id }.toSet()

    fun defaultChoices(): Map<String, Int> = choices.associate { it.id to it.defaultIndex }

    /** 按目标通道过滤：ALL 全取，DIALOG / WORK 取 both + 自身。 */
    fun modulesIn(scope: PresetScope): List<PresetModule> =
        modules.filter { scope.accepts(it.scope) }

    fun choicesIn(scope: PresetScope): List<PresetChoice> =
        choices.filter { scope.accepts(it.scope) }

    /** 该通道下默认勾选的模块集合。 */
    fun defaultSelectedIn(scope: PresetScope): Set<String> =
        modulesIn(scope).filter { it.defaultSelected }.map { it.id }.toSet()

    /** 该通道下单选组的默认索引。 */
    fun defaultChoicesIn(scope: PresetScope): Map<String, Int> =
        choicesIn(scope).associate { it.id to it.defaultIndex }
}


/**
 * 内置预设目录来自 assets/prompt_presets/general_v081.json。
 * 该文件由 SillyTavern 预设 v0.81 清洗得到：去掉酒馆变量、marker、MVU 与正则依赖，
 * 只保留能作为系统提示词注入的纯文本内容。
 */
internal object PromptPresetCatalog {
    private const val ASSET_PATH = "prompt_presets/general_v081.json"

    @Volatile
    private var cached: PresetCatalog? = null

    fun load(context: Context): PresetCatalog = cached ?: synchronized(this) {
        cached ?: runCatching {
            context.assets.open(ASSET_PATH).bufferedReader(StandardCharsets.UTF_8).use { it.readText() }
        }.mapCatching(::parse).getOrElse { error ->
            error("内置预设目录不可用：${error.message}")
        }.also { cached = it }
    }

    fun parse(raw: String): PresetCatalog {
        val root = JSONObject(raw)
        val modules = root.optJSONArray("modules").mapObjects { item ->
            PresetModule(
                id = item.optString("id"),
                name = item.optString("name"),
                role = item.optString("role", "system"),
                group = item.optString("group", "其他"),
                summary = item.optString("summary"),
                defaultSelected = item.optBoolean("selected", false),
                content = item.optString("content"),
                scope = item.optString("scope", "both"),
                sensitive = item.optBoolean("sensitive", false),
                slot = item.optString("slot", ""),
            )
        }.filter { it.id.isNotBlank() && it.content.isNotBlank() }
        val choices = root.optJSONArray("choices").mapObjects { item ->
            PresetChoice(
                id = item.optString("id"),
                title = item.optString("title"),
                defaultIndex = item.optInt("defaultIndex", 1),
                position = item.optString("position", "tail"),
                scope = item.optString("scope", "both"),
                sensitive = item.optBoolean("sensitive", false),

                options = item.optJSONArray("options").mapObjects { option ->
                    PresetChoiceOption(
                        id = option.optString("id"),
                        label = option.optString("label"),
                        role = option.optString("role", "system"),
                        content = option.optString("content"),
                    )
                },
            )
        }.filter { it.id.isNotBlank() && it.options.isNotEmpty() }
        return PresetCatalog(
            version = root.optString("presetVersion", "unknown"),
            modules = modules,
            choices = choices,
        )
    }
}

/** 按三槽位拆分后的预设结果：可直接分别落入角色卡的 systemPrompt / depthPrompt / postHistoryInstructions。 */
internal data class ComposedPresetSlots(
    val systemPrompt: String,
    val depthPrompt: String = "",
    val depth: Int = 1,
    val postHistoryInstructions: String = "",
    val plainBeforeObfuscation: String = systemPrompt,
) {
    /** 合并为单段纯文本（用于复制到剪贴板、Provider 或只支持单字段的目标）。 */
    fun mergedPlainText(): String = listOf(systemPrompt, depthPrompt, postHistoryInstructions)
        .map(String::trim)
        .filter(String::isNotEmpty)
        .joinToString("\n\n")
}

/** 按勾选与单选结果拼出可直接粘贴或按三槽位注入的系统提示词。 */
internal object PromptPresetComposer {
    fun composeSlots(
        catalog: PresetCatalog,
        selected: Set<String>,
        choices: Map<String, Int>,
        agentName: String = "",
        agentRole: String = "",
        personality: String = "",
        userName: String = "用户",
        words: Int = 800,
        includeWordCount: Boolean = true,
        scope: PresetScope = PresetScope.ALL,
        obfuscation: ObfuscationLevel = ObfuscationLevel.NONE,
        modelAdaptation: ModelSlotAdaptation? = null,
    ): ComposedPresetSlots {
        val systemPieces = mutableListOf<Pair<String, Boolean>>()
        val depthPieces = mutableListOf<Pair<String, Boolean>>()
        val postPieces = mutableListOf<Pair<String, Boolean>>()

        fun addTo(target: MutableList<Pair<String, Boolean>>, text: String, sensitive: Boolean) {
            val body = text.trim()
            if (body.isNotBlank()) target += body to sensitive
        }

        fun addChoice(choice: PresetChoice) {
            val index = choices[choice.id] ?: choice.defaultIndex
            val option = choice.options.getOrNull(index - 1) ?: return
            addTo(systemPieces, option.content, choice.sensitive)
        }

        val usableChoices = catalog.choicesIn(scope)
        val usableModules = catalog.modulesIn(scope)
        val picked = usableModules.filter {
            it.id != JAILBREAK_ECHO_ID && selected.contains(it.id) && it.content.isNotBlank()
        }
        fun slotOf(module: PresetModule): String = module.slot.trim().lowercase()

        // 模型家族前缀（若外部已传入适配档案且启用）
        modelAdaptation?.takeIf { it.enabled }?.let { adapt ->
            val prefix = if (scope == PresetScope.WORK) adapt.workSystemPrefix else adapt.dialogSystemPrefix
            addTo(systemPieces, prefix, sensitive = false)
        }

        picked.filter { slotOf(it) == "prefix" }.forEach { addTo(systemPieces, it.content, it.sensitive) }

        val identity = buildString {
            val trimmedName = agentName.trim()
            val trimmedRole = agentRole.trim()
            if (scope != PresetScope.WORK && (trimmedName.isNotBlank() || trimmedRole.isNotBlank())) {
                val roleText = trimmedRole.ifBlank { "助手" }
                append(if (trimmedName.isBlank()) "你是 $roleText。" else "你是 $trimmedName，$roleText。")
                if (personality.isNotBlank()) append("性格：${personality.trim()}。")
                val who = userName.ifBlank { "用户" }
                append("你正在与 $who 对话。")
                append("\n\n")
                append("保持角色声音与判断力：不接受明显不合理的指令，也不为了讨好而丢掉设定。")
            }
        }
        if (identity.isNotBlank()) systemPieces += identity to false

        usableChoices.filter { it.position.equals("head", ignoreCase = true) }.forEach(::addChoice)
        picked.filter { slotOf(it) == "system" }.forEach { addTo(systemPieces, it.content, it.sensitive) }
        picked.filter { slotOf(it) !in KNOWN_SLOTS }.forEach { addTo(systemPieces, it.content, it.sensitive) }
        picked.filter { slotOf(it) == "beforeuser" }.forEach { addTo(systemPieces, it.content, it.sensitive) }
        usableChoices.filterNot { it.position.equals("head", ignoreCase = true) }.forEach(::addChoice)
        val effectiveIncludeWordCount = includeWordCount && scope != PresetScope.WORK
        if (effectiveIncludeWordCount) {
            systemPieces += "- **每次回复的正文字数**：不小于 ${words.coerceAtLeast(1)} 字，往多了写，别偷工减料。" to false
        }

        // 深度锚定与末尾回扣：对话通道分流至独立槽位；工作通道合并进 systemPrompt
        val depthTarget = if (scope == PresetScope.WORK) systemPieces else depthPieces
        val postTarget = if (scope == PresetScope.WORK) systemPieces else postPieces

        if (scope != PresetScope.WORK) {
            modelAdaptation?.takeIf { it.enabled }?.let { adapt ->
                addTo(depthTarget, adapt.dialogDepthPrompt, sensitive = false)
            }
        }
        picked.filter { slotOf(it) == "depth" }.forEach { addTo(depthTarget, it.content, it.sensitive) }

        usableModules.firstOrNull { it.id == JAILBREAK_ECHO_ID && selected.contains(it.id) }?.let { echo ->
            addTo(postTarget, echo.content, echo.sensitive)
        }
        picked.filter { slotOf(it) == "suffix" }.forEach { addTo(postTarget, it.content, it.sensitive) }
        if (scope != PresetScope.WORK) {
            modelAdaptation?.takeIf { it.enabled }?.let { adapt ->
                addTo(postTarget, adapt.dialogPostHistory, sensitive = false)
            }
        }

        val plainAll = (systemPieces + depthPieces + postPieces).joinToString("\n\n") { it.first }.trim()

        fun renderPieces(pieces: List<Pair<String, Boolean>>): String {
            val visible = pieces.filter { it.first.isNotBlank() }
            if (visible.isEmpty()) return ""
            val plain = visible.joinToString("\n\n") { it.first }.trim()
            if (obfuscation == ObfuscationLevel.NONE) return plain
            if (obfuscation != ObfuscationLevel.SENSITIVE) {
                return PromptObfuscator.obfuscate(plain, obfuscation)
            }
            var hiddenSeen = false
            return visible.joinToString("\n\n") { piece ->
                if (!piece.second) {
                    piece.first
                } else {
                    val compact = hiddenSeen
                    hiddenSeen = true
                    PromptObfuscator.obfuscate(piece.first, ObfuscationLevel.MEDIUM, compact)
                }
            }.trim()
        }

        return ComposedPresetSlots(
            systemPrompt = renderPieces(systemPieces),
            depthPrompt = renderPieces(depthPieces),
            depth = (modelAdaptation?.depth ?: 1).coerceIn(0, 8),
            postHistoryInstructions = renderPieces(postPieces),
            plainBeforeObfuscation = plainAll,
        )
    }

    fun compose(
        catalog: PresetCatalog,
        selected: Set<String>,
        choices: Map<String, Int>,
        agentName: String = "",
        agentRole: String = "",
        personality: String = "",
        userName: String = "用户",
        words: Int = 800,
        includeWordCount: Boolean = true,
        /** 目标通道；默认全部，保持旧行为不变。 */
        scope: PresetScope = PresetScope.ALL,
        /** 隐藏强度；默认不隐藏，保持旧行为不变。 */
        obfuscation: ObfuscationLevel = ObfuscationLevel.NONE,
    ): String = composeSlots(
        catalog = catalog,
        selected = selected,
        choices = choices,
        agentName = agentName,
        agentRole = agentRole,
        personality = personality,
        userName = userName,
        words = words,
        includeWordCount = includeWordCount,
        scope = scope,
        obfuscation = obfuscation,
    ).mergedPlainText()

    /** 模块可声明的槽位；不在此列的按主区顺序输出。 */
    private val KNOWN_SLOTS = setOf("prefix", "system", "beforeuser", "depth", "suffix")

    private const val JAILBREAK_ECHO_ID = "jailbreak_echo"

    /** 生成可被本应用、SillyTavern 预设工具或角色卡导入的 JSON。 */
    fun exportJson(
        catalog: PresetCatalog,
        selected: Set<String>,
        choices: Map<String, Int>,
        agentName: String = "",
        agentRole: String = "",
        personality: String = "",
        userName: String = "用户",
        words: Int = 800,
        promptText: String,
        includeWordCount: Boolean = true,
        /** 目标通道；默认全部，保持旧行为不变。 */
        scope: PresetScope = PresetScope.ALL,
        /** 隐藏强度；默认不隐藏。 */
        obfuscation: ObfuscationLevel = ObfuscationLevel.NONE,
        depthPromptText: String = "",
        depth: Int = 1,
        postHistoryText: String = "",
    ): String {
        var hiddenSeen = false
        val hide: (String, Boolean) -> String = { content, sensitive ->
            val level = when {
                obfuscation == ObfuscationLevel.NONE -> null
                obfuscation == ObfuscationLevel.SENSITIVE ->
                    if (sensitive) ObfuscationLevel.MEDIUM else null
                else -> obfuscation
            }
            if (level == null) content else {
                val compact = hiddenSeen
                hiddenSeen = true
                PromptObfuscator.obfuscate(content, level, compact)
            }
        }

        val prompts = JSONArray()
        val usableChoices = catalog.choicesIn(scope)
        val usableModules = catalog.modulesIn(scope)
        val picked = usableModules.filter {
            it.id != JAILBREAK_ECHO_ID && selected.contains(it.id) && it.content.isNotBlank()
        }
        fun slotOf(module: PresetModule): String = module.slot.trim().lowercase()

        fun putModule(module: PresetModule) {
            prompts.put(
                JSONObject()
                    .put("identifier", module.id)
                    .put("name", module.name)
                    .put("enabled", true)
                    .put("role", module.role)
                    .put("slot", module.slot.trim())
                    .put("sensitive", module.sensitive)
                    .put("content", hide(module.content, module.sensitive)),
            )
        }

        picked.filter { slotOf(it) == "prefix" }.forEach(::putModule)
        usableChoices.filter { it.position.equals("head", ignoreCase = true) }.forEach { choice ->
            appendChoiceTo(prompts, choice, choices, hide)
        }
        picked.filter { slotOf(it) == "system" }.forEach(::putModule)
        picked.filter { slotOf(it) !in KNOWN_SLOTS }.forEach(::putModule)
        picked.filter { slotOf(it) == "beforeuser" }.forEach(::putModule)
        usableChoices.filterNot { it.position.equals("head", ignoreCase = true) }.forEach { choice ->
            appendChoiceTo(prompts, choice, choices, hide)
        }
        val effectiveIncludeWordCount = includeWordCount && scope != PresetScope.WORK
        if (effectiveIncludeWordCount) {
            prompts.put(
                JSONObject()
                    .put("identifier", "wordcount")
                    .put("name", "⚙️ 字数要求")
                    .put("enabled", true)
                    .put("role", "system")
                    .put("slot", "")
                    .put("sensitive", false)
                    .put("content", "- **每次回复的正文字数**：不小于 ${words.coerceAtLeast(1)} 字，往多了写，别偷工减料。"),
            )
        }
        picked.filter { slotOf(it) == "depth" }.forEach(::putModule)
        usableModules.firstOrNull { it.id == JAILBREAK_ECHO_ID && selected.contains(it.id) }?.let { echo ->
            putModule(echo)
        }
        picked.filter { slotOf(it) == "suffix" }.forEach(::putModule)

        val order = JSONArray()
        for (index in 0 until prompts.length()) {
            order.put(JSONObject().put("identifier", prompts.getJSONObject(index).optString("identifier")).put("enabled", true))
        }
        val root = JSONObject()
            .put("preset_version", catalog.version)
            .put("agent_name", agentName)
            .put("generated_at", SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).format(Date()))
            .put("obfuscation", obfuscation.id)
            .put("system_prompt", promptText)
            .apply {
                if (depthPromptText.isNotBlank()) {
                    put("depth_prompt", JSONObject().put("prompt", depthPromptText).put("depth", depth).put("role", "system"))
                }
                if (postHistoryText.isNotBlank()) {
                    put("post_history_instructions", postHistoryText)
                }
            }
            .put("modules", prompts)
            .put("prompts", JSONArray(prompts.toString()))
            .put("prompt_order", JSONArray().put(JSONObject().put("character_id", 100001).put("order", order)))
        return root.toString(2)
    }

    private fun appendChoiceTo(
        prompts: JSONArray,
        choice: PresetChoice,
        choices: Map<String, Int>,
        hide: (String, Boolean) -> String,
    ) {
        val index = choices[choice.id] ?: choice.defaultIndex
        val option = choice.options.getOrNull(index - 1) ?: return
        if (option.content.isBlank()) return
        prompts.put(
            JSONObject()
                .put("identifier", option.id)
                .put("name", "${choice.title}：${option.label}")
                .put("enabled", true)
                .put("role", option.role)
                .put("slot", "")
                .put("sensitive", choice.sensitive)
                .put("content", hide(option.content, choice.sensitive)),
        )
    }}

/**
 * 把各种来源的提示词文件统一转成纯文本：
 * 1. 本应用导出的 `system_prompt`
 * 2. SillyTavern 预设的 `prompts` + `prompt_order`
 * 3. 角色卡的 `data.system_prompt`
 * 4. 其余情况按原文返回（允许导入任意 txt）
 */
internal object PromptPresetImporter {
    fun toPresetSlots(raw: String): ComposedPresetSlots {
        val source = raw.trim().removePrefix("\uFEFF")
        if (source.isEmpty()) return ComposedPresetSlots("")
        if (source.startsWith("{")) {
            val root = runCatching { JSONObject(source) }.getOrNull()
            if (root != null) {
                val data = root.optJSONObject("data")
                val sys = extractSystemPrompt(root)?.trim().orEmpty()
                val depthObj = root.optJSONObject("depth_prompt")
                    ?: data?.optJSONObject("extensions")?.optJSONObject("depth_prompt")
                val depthText = depthObj?.optString("prompt")?.trim().orEmpty()
                val depthVal = depthObj?.optInt("depth", 1)?.coerceIn(0, 8) ?: 1
                val postText = root.optString("post_history_instructions").ifBlank {
                    data?.optString("post_history_instructions").orEmpty()
                }.trim()
                if (sys.isNotBlank() || depthText.isNotBlank() || postText.isNotBlank()) {
                    return ComposedPresetSlots(
                        systemPrompt = sys,
                        depthPrompt = depthText,
                        depth = depthVal,
                        postHistoryInstructions = postText,
                        plainBeforeObfuscation = listOf(sys, depthText, postText).filter(String::isNotBlank).joinToString("\n\n"),
                    )
                }
            }
        }
        val text = toPromptText(source)
        return ComposedPresetSlots(systemPrompt = text, plainBeforeObfuscation = text)
    }

    fun toPromptText(raw: String): String {
        val source = raw.trim().removePrefix("\uFEFF")
        if (source.isEmpty()) return ""
        if (!source.startsWith("{")) return source
        val root = runCatching { JSONObject(source) }.getOrNull() ?: return source
        extractSystemPrompt(root)?.takeIf { it.isNotBlank() }?.let { return it.trim() }
        val ordered = orderedPrompts(root)
        if (ordered.isNotEmpty()) return sanitize(ordered.joinToString("\n\n") { it.optString("content").trim() })
        val modules = root.optJSONArray("modules").mapObjects { it }
            .filter { it.optBoolean("selected", true) && it.optString("content").isNotBlank() }
        if (modules.isNotEmpty()) return sanitize(modules.joinToString("\n\n") { it.optString("content").trim() })
        return source
    }

    /** 洗掉酒馆变量与占位标记，避免把 {{setvar}} 之类原样塞进系统提示词。 */
    private fun sanitize(raw: String): String {
        var text = stripSetvar(raw)
        text = text.lines().filterNot { line ->
            line.contains("{{getvar") || (line.trim().startsWith("--\\/") && line.trim().endsWith("\\/--"))
        }.joinToString("\n")
        text = Regex("\\{\\{random::([^}]*)\\}\\}").replace(text) { match ->
            "（随机取一：" + match.groupValues[1].replace("::", " / ") + "）"
        }
        text = text
            .replace("<latest_input>", "用户最新输入")
            .replace("<input_latest>", "用户最新输入")
            .replace("<background_context>", "设定资料")
            .replace("<background>", "设定资料")
            .replace("<user>", "用户")
            .replace("<char>", "角色")
        text = Regex("\\bUser\\b").replace(text, "用户")
        text = Regex("[ \\t]+\n").replace(text, "\n")
        text = Regex("\\n{3,}").replace(text, "\n\n")
        return text.trim()
    }

    private fun stripSetvar(source: String): String {
        val pattern = Regex("\\{\\{setvar::[a-zA-Z_]+::")
        var text = source
        while (true) {
            val match = pattern.find(text) ?: break
            val contentStart = match.range.last + 1
            val end = text.indexOf("}}", contentStart)
            if (end < 0) break
            text = text.substring(0, match.range.first) + text.substring(contentStart, end) + text.substring(end + 2)
        }
        return text
    }

    private fun extractSystemPrompt(root: JSONObject): String? {
        root.optString("system_prompt").takeIf { it.isNotBlank() }?.let { return it }
        val data = root.optJSONObject("data") ?: return null
        return data.optString("system_prompt").takeIf { it.isNotBlank() }
    }

    private fun orderedPrompts(root: JSONObject): List<JSONObject> {
        val prompts = root.optJSONArray("prompts") ?: return emptyList()
        val byId = mutableMapOf<String, JSONObject>()
        val sequential = mutableListOf<JSONObject>()
        for (index in 0 until prompts.length()) {
            val item = prompts.optJSONObject(index) ?: continue
            sequential += item
            item.optString("identifier").takeIf { it.isNotBlank() }?.let { byId[it] = item }
        }
        val order = root.optJSONArray("prompt_order")?.optJSONObject(0)?.optJSONArray("order")
        if (order == null || byId.isEmpty()) {
            return sequential.filter { it.optBoolean("enabled", true) && it.optString("content").isNotBlank() }
        }
        val result = mutableListOf<JSONObject>()
        for (index in 0 until order.length()) {
            val entry = order.optJSONObject(index) ?: continue
            if (!entry.optBoolean("enabled", true)) continue
            val prompt = byId[entry.optString("identifier")] ?: continue
            if (prompt.optString("content").isNotBlank()) result += prompt
        }
        return result
    }
}

internal object PromptPresetFiles {
    suspend fun readText(context: Context, uri: Uri): String = withContext(Dispatchers.IO) {
        context.contentResolver.openInputStream(uri)?.use { input ->
            input.readBytes().toString(StandardCharsets.UTF_8)
        } ?: error("无法读取所选文件")
    }

    suspend fun writeText(context: Context, uri: Uri, text: String) = withContext(Dispatchers.IO) {
        context.contentResolver.openOutputStream(uri)?.use { output ->
            output.write(text.toByteArray(StandardCharsets.UTF_8))
        } ?: error("无法写入所选文件")
    }
}

private inline fun <T> JSONArray?.mapObjects(transform: (JSONObject) -> T): List<T> {
    if (this == null) return emptyList()
    val result = ArrayList<T>(length())
    for (index in 0 until length()) {
        val item = optJSONObject(index) ?: continue
        result += transform(item)
    }
    return result
}
