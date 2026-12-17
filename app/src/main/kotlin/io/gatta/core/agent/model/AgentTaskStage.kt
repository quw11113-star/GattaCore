package io.gatta.core.agent.model

import org.json.JSONObject

/** Only runtime-observed receipt counters; never a model claim or raw tool content. */
internal data class AgentTaskStage(val round: Int, val batches: Int, val receipts: Long, val confirmed: Long) {
    fun encode(): String = JSONObject().put("round", round).put("batches", batches)
        .put("receipts", receipts).put("confirmed", confirmed).toString()

    fun display(): String = "上次确认的阶段：第 $round 轮工具批次已记录，共 $batches 批、$receipts 条回执，" +
        "其中 $confirmed 条明确成功。任务目标未确认完成；继续前先核对未确认结果，不要重放动作。"

    companion object {
        fun decode(value: String): AgentTaskStage? = runCatching {
            val json = JSONObject(value)
            AgentTaskStage(json.getInt("round"), json.getInt("batches"), json.getLong("receipts"), json.getLong("confirmed"))
                .takeIf { it.round > 0 && it.batches > 0 && it.confirmed in 0..it.receipts }
        }.getOrNull()
    }
}
