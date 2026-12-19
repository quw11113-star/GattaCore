package io.gatta.core.agent.model

import org.json.JSONArray
import org.json.JSONObject

internal object AgentToolSchema {
    fun coordinateSpace(): JSONObject =
        enumStr(
            "必填。normalized（推荐）：x、y 取 0–999，相对整块屏幕的比例，看截图时用它，不受图片缩放影响；" +
                "screen：真实屏幕像素，ui_nodes 的 center/bounds 就是这个坐标；" +
                "screenshot：最近一次附图的原始像素，仅当你确定看到的是未缩放原图时使用。",
            "normalized", "screen", "screenshot",
        )

    fun function(
        name: String,
        description: String,
        parameters: JSONObject,
    ): JSONObject =
        JSONObject()
            .put("type", "function")
            .put(
                "function",
                JSONObject()
                    .put("name", name)
                    .put("description", description)
                    .put("parameters", parameters),
            )

    fun tool(
        name: String,
        description: String,
        properties: JSONObject = JSONObject(),
        vararg required: String,
        additionalProperties: Boolean? = null,
    ): JSONObject = function(
        name = name,
        description = description,
        parameters = JSONObject()
            .put("type", "object")
            .put("properties", properties)
            .also { schema ->
                if (required.isNotEmpty()) schema.put("required", JSONArray(required.toList()))
                if (additionalProperties != null) schema.put("additionalProperties", additionalProperties)
            },
    )

    fun props(vararg entries: Pair<String, JSONObject>): JSONObject =
        JSONObject().also { target -> entries.forEach { (key, schema) -> target.put(key, schema) } }

    fun str(description: String? = null, maxLength: Int? = null, minLength: Int? = null): JSONObject =
        JSONObject().put("type", "string").apply {
            if (minLength != null) put("minLength", minLength)
            if (maxLength != null) put("maxLength", maxLength)
            if (description != null) put("description", description)
        }

    fun enumStr(description: String? = null, vararg values: String): JSONObject =
        str(description).put("enum", JSONArray(values.toList()))

    fun int(description: String? = null, min: Int? = null, max: Int? = null, default: Int? = null): JSONObject =
        JSONObject().put("type", "integer").apply {
            if (min != null) put("minimum", min)
            if (max != null) put("maximum", max)
            if (default != null) put("default", default)
            if (description != null) put("description", description)
        }

    fun num(description: String? = null, min: Number? = null, max: Number? = null): JSONObject =
        JSONObject().put("type", "number").apply {
            if (min != null) put("minimum", min)
            if (max != null) put("maximum", max)
            if (description != null) put("description", description)
        }

    fun bool(description: String? = null): JSONObject =
        JSONObject().put("type", "boolean").apply {
            if (description != null) put("description", description)
        }

    fun arr(
        items: JSONObject,
        description: String? = null,
        maxItems: Int? = null,
        uniqueItems: Boolean = false,
        minItems: Int? = null,
    ): JSONObject = JSONObject().put("type", "array").put("items", items).apply {
        if (uniqueItems) put("uniqueItems", true)
        if (minItems != null) put("minItems", minItems)
        if (maxItems != null) put("maxItems", maxItems)
        if (description != null) put("description", description)
    }
}
