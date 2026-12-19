package io.gatta.core.agent.tool

import io.gatta.core.agent.context.PersonalSearchTools
import io.gatta.core.agent.model.AgentToolSchema
import org.json.JSONArray
import org.json.JSONObject

internal object AgentPersonalSearchToolCatalog {
    fun appendTo(tools: JSONArray) {
        PersonalSearchTools.searches.forEach { spec ->
            tools.put(
                function(
                    spec.name,
                    spec.description + "结果来自历史索引，可能延迟；返回 ref 可读取详情。",
                    searchProperties(),
                )
            )
        }
        tools.put(
            function(
                "read_personal_item",
                "使用个人数据查询返回的 ref 读取索引详情；不能用该引用直接修改原始记录。",
                AgentToolSchema.props("ref" to AgentToolSchema.str("查询结果中的 ref", maxLength = 160)),
                "ref",
            )
        )
        val summary =
            searchProperties().also {
                it.remove("limit")
                it.remove("offset")
                it.remove("sort")
            }
        tools.put(
            function(
                "summarize_bills",
                "精确汇总匹配的账单索引，区分收入、支出、转账和未知类型；最多完整汇总1000条，范围过大时失败而不返回部分总额。",
                summary,
            )
        )
    }

    fun searchProperties(): JSONObject =
        AgentToolSchema.props(
            "query" to AgentToolSchema.str("可选关键词", maxLength = 200),
            "start_time" to AgentToolSchema.str("包含的起始时间，带时区偏移的 ISO 8601", maxLength = 64),
            "end_time" to AgentToolSchema.str("不包含的结束时间，带时区偏移的 ISO 8601", maxLength = 64),
            "limit" to AgentToolSchema.int(min = 1, max = 30),
            "offset" to AgentToolSchema.int(min = 0, max = 10000),
            "sort" to AgentToolSchema.enumStr(null, "newest", "oldest"),
        )

    fun function(
        name: String,
        description: String,
        properties: JSONObject,
        vararg required: String,
    ): JSONObject =
        AgentToolSchema.function(
            name,
            description,
            JSONObject()
                .put("type", "object")
                .put("properties", properties)
                .put("required", JSONArray(required.toList()))
                .put("additionalProperties", false),
        )
}
