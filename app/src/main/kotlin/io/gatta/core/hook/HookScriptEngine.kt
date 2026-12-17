package io.gatta.core.hook

import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener

/**
 * 表达式求值的预留位。
 *
 * 现在只有 [Literal]：所有值按字面量处理，`{{ }}` 包裹的表达式原样保留。
 * 以后要挂受限 JS 沙箱时，实现这个接口并在这里换掉即可——
 * **脚本文件格式、引擎、界面都不用改**，这是「先立声明式、再挂可执行」的分界点。
 *
 * 约定：返回 null 表示「这个表达式我不会算」，调用方退回字面量处理，
 * 绝不因为表达式算不出来就丢掉整条脚本。
 */
internal interface HookEvaluator {

    fun evaluate(expression: String, context: JSONObject): String?

    companion object {
        /** 默认实现：不识别任何表达式。 */
        val Literal: HookEvaluator = object : HookEvaluator {
            override fun evaluate(expression: String, context: JSONObject): String? = null
        }

        /** 取掉 `{{ }}` 外壳；不是表达式时返回 null。 */
        fun expressionBody(raw: String): String? {
            val trimmed = raw.trim()
            if (!trimmed.startsWith("{{") || !trimmed.endsWith("}}")) return null
            return trimmed.removePrefix("{{").removeSuffix("}}").trim().takeIf { it.isNotEmpty() }
        }
    }
}

/**
 * 声明式 hook 引擎。
 *
 * 只做三件事：判断条件、改一份载荷的副本、必要时阻断。
 * 它不执行任意代码，不联网，不读文件——正因为如此，脚本写坏了最多是参数不对，
 * 最坏结果是被调用方丢弃，而不是把进程带走。
 */
internal class HookScriptEngine(
    private val evaluator: HookEvaluator = HookEvaluator.Literal,
) {

    data class Outcome(
        val payload: JSONObject,
        val applied: List<String> = emptyList(),
        val blocked: String? = null,
        val failed: List<String> = emptyList(),
    ) {
        val changed: Boolean get() = applied.isNotEmpty() || blocked != null
    }

    fun apply(point: HookPoint, payload: JSONObject, scripts: List<HookScript>): Outcome {
        val candidates = scripts
            .filter { it.enabled && it.point == point && it.actions.isNotEmpty() }
            .sortedWith(compareBy({ it.priority }, { it.id }))
        if (candidates.isEmpty()) return Outcome(payload)

        val working = JSONObject(payload.toString())
        val applied = mutableListOf<String>()
        val failed = mutableListOf<String>()
        var blocked: String? = null

        for (script in candidates) {
            if (!matches(script, working)) continue
            for (action in script.actions) {
                if (action.type == HookActionType.BLOCK) {
                    blocked = action.note.ifBlank { "被脚本「${script.name}」拦截" }
                    applied += "${script.name}：${action.describe()}"
                    break
                }
                val path = action.path.trim()
                if (path.isEmpty()) {
                    failed += "${script.name}：动作缺少路径"
                    continue
                }
                val ok = runCatching {
                    when (action.type) {
                        HookActionType.SET -> write(working, path, resolveValue(action.value, working))
                        HookActionType.APPEND -> append(working, path, resolveValue(action.value, working))
                        HookActionType.REMOVE -> remove(working, path)
                        HookActionType.BLOCK -> Unit
                    }
                    true
                }.getOrDefault(false)
                if (ok) applied += "${script.name}：${action.describe()}" else failed += "${script.name}：${action.describe()} 失败"
            }
            if (blocked != null) break
        }

        return Outcome(
            payload = if (blocked == null) working else payload,
            applied = applied,
            blocked = blocked,
            failed = failed,
        )
    }

    private fun matches(script: HookScript, payload: JSONObject): Boolean =
        script.conditions.all { condition -> test(condition, payload) }

    private fun test(condition: HookCondition, payload: JSONObject): Boolean {
        val path = condition.path.trim()
        val actual: Any = if (path.isEmpty()) payload else (read(payload, path) ?: return false)
        val text = actual.toString()
        return when (condition.op) {
            HookOperator.EXISTS -> true
            HookOperator.EQUALS -> text == condition.value ||
                actual.toString().toDoubleOrNull()?.let { it == condition.value.toDoubleOrNull() } == true
            HookOperator.CONTAINS -> text.contains(condition.value)
            HookOperator.NUMERIC_GREATER ->
                actual.toString().toDoubleOrNull()?.let { it > (condition.value.toDoubleOrNull() ?: return false) } == true
            HookOperator.REGEX -> runCatching { Regex(condition.value).containsMatchIn(text) }.getOrDefault(false)
        }
    }

    private fun resolveValue(raw: String, payload: JSONObject): Any {
        HookEvaluator.expressionBody(raw)?.let { body ->
            evaluator.evaluate(body, payload)?.let { return it }
        }
        return parseLiteral(raw)
    }

    /** 先按 JSON 试一次：`500` 要变成数字，`true` 要变成布尔，不能统统当字符串。 */
    private fun parseLiteral(raw: String): Any = runCatching {
        val token = JSONTokener(raw).nextValue()
        if (token == null || token == JSONObject.NULL) raw else token
    }.getOrDefault(raw)

    private fun resolveParent(root: JSONObject, path: String): Pair<Any, String>? {
        val segments = path.split('.').filter { it.isNotEmpty() }
        if (segments.isEmpty()) return null
        var current: Any = root
        for (index in 0 until segments.size - 1) {
            val key = segments[index]
            current = when (val node = current) {
                is JSONObject -> node.opt(key) ?: JSONObject().also { node.put(key, it) }
                is JSONArray -> key.toIntOrNull()?.let { position ->
                    node.opt(position) ?: JSONObject().also { node.put(position, it) }
                } ?: return null
                else -> return null
            }
        }
        return current to segments.last()
    }

    private fun read(root: JSONObject, path: String): Any? {
        var current: Any = root
        for (segment in path.split('.').filter { it.isNotEmpty() }) {
            current = when (val node = current) {
                is JSONObject -> node.opt(segment) ?: return null
                is JSONArray -> node.opt(segment.toIntOrNull() ?: return null) ?: return null
                else -> return null
            }
        }
        return current
    }

    private fun write(root: JSONObject, path: String, value: Any) {
        val (parent, key) = resolveParent(root, path) ?: return
        when (parent) {
            is JSONObject -> parent.put(key, value)
            is JSONArray -> key.toIntOrNull()?.let { parent.put(it, value) }
        }
    }

    private fun append(root: JSONObject, path: String, value: Any) {
        when (val existing = read(root, path)) {
            is String -> write(root, path, existing + value.toString())
            is JSONArray -> existing.put(value)
            null -> write(root, path, value)
            else -> write(root, path, existing.toString() + value.toString())
        }
    }

    private fun remove(root: JSONObject, path: String) {
        val (parent, key) = resolveParent(root, path) ?: return
        when (parent) {
            is JSONObject -> parent.remove(key)
            is JSONArray -> key.toIntOrNull()?.let { parent.remove(it) }
        }
    }
}
