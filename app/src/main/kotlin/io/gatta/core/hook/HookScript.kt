package io.gatta.core.hook

import org.json.JSONArray
import org.json.JSONObject

/**
 * 可以挂钩的位置。
 *
 * 只覆盖 Gatta 自己组件内部的数据流：工具参数、工具结果、模型请求体、系统提示词、
 * 战棋行动。**不碰系统进程**，不注入 Zygote、system_server 或 SystemUI——那是
 * LSPosed 层的职责，而这里的脚本永远只在 App 自己的进程里跑。
 */
internal enum class HookPoint(val key: String, val label: String) {
    TOOL_ARGUMENTS("tool.arguments", "工具调用参数"),
    TOOL_RESULT("tool.result", "工具返回结果"),
    MODEL_REQUEST("model.request", "模型请求体"),
    SYSTEM_PROMPT("prompt.system", "系统提示词"),
    WAR_ACTION("war.action", "战棋行动"),
    CUSTOM("custom", "自定义");

    companion object {
        fun from(key: String): HookPoint =
            HookPoint.values().firstOrNull { it.key == key } ?: CUSTOM
    }
}

/** 判定条件。路径用点分写法，例如 `arguments.command`。 */
internal enum class HookOperator(val key: String, val label: String) {
    EXISTS("exists", "存在"),
    EQUALS("equals", "等于"),
    CONTAINS("contains", "包含"),
    NUMERIC_GREATER("gt", "大于"),
    REGEX("regex", "正则匹配");

    companion object {
        fun from(key: String): HookOperator =
            HookOperator.values().firstOrNull { it.key == key } ?: EQUALS
    }
}

/** 命中后要做的事。 */
internal enum class HookActionType(val key: String, val label: String) {
    SET("set", "改写为"),
    APPEND("append", "追加"),
    REMOVE("remove", "删除"),
    BLOCK("block", "阻断调用");

    companion object {
        fun from(key: String): HookActionType =
            HookActionType.values().firstOrNull { it.key == key } ?: SET
    }
}

internal data class HookCondition(
    /** 空路径表示判定整份载荷。 */
    val path: String = "",
    val op: HookOperator = HookOperator.EXISTS,
    val value: String = "",
) {
    fun describe(): String = when (op) {
        HookOperator.EXISTS -> "$path 存在"
        else -> "$path ${op.label} $value"
    }
}

internal data class HookAction(
    val type: HookActionType = HookActionType.SET,
    val path: String = "",
    val value: String = "",
    /** 阻断时给调用方看的原因。 */
    val note: String = "",
) {
    fun describe(): String = when (type) {
        HookActionType.BLOCK -> "阻断：${note.ifBlank { "被脚本拦截" }}"
        HookActionType.REMOVE -> "删除 $path"
        else -> "${type.label} $path = $value"
    }
}

/**
 * 一份脚本。
 *
 * [enabled] 关着时完全不会被读取，等价于不存在——这是「临时」两个字的要求：
 * 写坏了先关掉，不用删。
 */
internal data class HookScript(
    val id: String,
    val name: String,
    val description: String = "",
    val point: HookPoint = HookPoint.TOOL_ARGUMENTS,
    val enabled: Boolean = false,
    /** 数值小的先执行；同序时按 id 稳定排序。 */
    val priority: Int = 100,
    val conditions: List<HookCondition> = emptyList(),
    val actions: List<HookAction> = emptyList(),
) {
    fun summary(): String = buildString {
        append(point.label)
        if (conditions.isNotEmpty()) append(" · 条件 ").append(conditions.size)
        if (actions.isNotEmpty()) append(" · 动作 ").append(actions.size)
    }
}

/** 脚本的 JSON 编解码。未知字段忽略，缺字段给默认值，坏脚本整条丢弃而不是炸掉整份列表。 */
internal object HookScriptCodec {

    fun encode(script: HookScript): JSONObject = JSONObject()
        .put("id", script.id)
        .put("name", script.name)
        .put("description", script.description)
        .put("point", script.point.key)
        .put("enabled", script.enabled)
        .put("priority", script.priority)
        .put("conditions", JSONArray().also { array ->
            script.conditions.forEach { condition ->
                array.put(
                    JSONObject()
                        .put("path", condition.path)
                        .put("op", condition.op.key)
                        .put("value", condition.value),
                )
            }
        })
        .put("actions", JSONArray().also { array ->
            script.actions.forEach { action ->
                array.put(
                    JSONObject()
                        .put("type", action.type.key)
                        .put("path", action.path)
                        .put("value", action.value)
                        .put("note", action.note),
                )
            }
        })

    fun decode(json: JSONObject): HookScript? {
        val id = json.optString("id").takeIf { it.isNotBlank() } ?: return null
        val name = json.optString("name").takeIf { it.isNotBlank() } ?: id
        val conditions = json.optJSONArray("conditions").toList { entry ->
            HookCondition(
                path = entry.optString("path"),
                op = HookOperator.from(entry.optString("op")),
                value = entry.optString("value"),
            )
        }
        val actions = json.optJSONArray("actions").toList { entry ->
            HookAction(
                type = HookActionType.from(entry.optString("type")),
                path = entry.optString("path"),
                value = entry.optString("value"),
                note = entry.optString("note"),
            )
        }
        return HookScript(
            id = id,
            name = name,
            description = json.optString("description"),
            point = HookPoint.from(json.optString("point")),
            enabled = json.optBoolean("enabled", false),
            priority = json.optInt("priority", 100),
            conditions = conditions,
            actions = actions,
        )
    }

    fun encodeList(scripts: List<HookScript>): String =
        JSONArray().also { array -> scripts.forEach { array.put(encode(it)) } }.toString(2)

    /** 解析失败返回 null，让调用方保留旧文件，而不是用空列表覆盖掉用户的心血。 */
    fun decodeList(raw: String): List<HookScript>? = runCatching {
        val array = JSONArray(raw)
        (0 until array.length()).mapNotNull { index ->
            array.optJSONObject(index)?.let(::decode)
        }
    }.getOrNull()

    private fun <T> JSONArray?.toList(transform: (JSONObject) -> T): List<T> {
        if (this == null) return emptyList()
        return (0 until length()).mapNotNull { index -> optJSONObject(index)?.let(transform) }
    }
}
