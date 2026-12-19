package io.gatta.core.agent.handoff

import java.util.concurrent.atomic.AtomicReference
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

internal enum class HandoffMode(val wireValue: String) {
    AUTO("auto"),
    CONFIRM("confirm"),
    OFF("off");

    companion object {
        fun fromWireValue(value: String?): HandoffMode =
            entries.firstOrNull { it.wireValue.equals(value?.trim(), ignoreCase = true) } ?: AUTO
    }
}

@Serializable
internal data class SessionHandoffBrief(
    val title: String,
    val originalGoal: String,
    val completedSummary: String,
    val touchedFiles: List<String> = emptyList(),
    val pitfallsAndDeadEnds: List<String> = emptyList(),
    val nextSteps: List<String> = emptyList(),
    val carryBgJobIds: List<String> = emptyList(),
    val pcSnapshot: String = "",
    val parentConversationId: String = "",
    val handoffDepth: Int = 0,
    val createdAt: Long = System.currentTimeMillis(),
) {
    fun toContinuationPrompt(): String = buildString {
        append("[Gatta Core 会话接力 · 第 ")
        append(handoffDepth + 1)
        append(" 棒]\n")
        append("你正在一个全新的干净上下文中接力上一会话未完成的任务。请直接基于下面的结构化交接单推进，不要向用户重复寒暄，也不要重新摸底已明确完成的部分。\n\n")
        append("## 用户原始目标与验收标准\n")
        append(originalGoal.trim()).append("\n\n")
        append("## 已完成事项\n")
        append(completedSummary.trim()).append("\n\n")
        if (touchedFiles.isNotEmpty()) {
            append("## 关键/已改动文件\n")
            touchedFiles.forEach { append("- ").append(it).append('\n') }
            append('\n')
        }
        if (pitfallsAndDeadEnds.isNotEmpty()) {
            append("## 已排除的死胡同（切勿重踩）\n")
            pitfallsAndDeadEnds.forEach { append("- ").append(it).append('\n') }
            append('\n')
        }
        if (carryBgJobIds.isNotEmpty()) {
            append("## 仍在运行的后台任务\n")
            carryBgJobIds.forEach { append("- ").append(it).append('\n') }
            append('\n')
        }
        if (pcSnapshot.isNotBlank()) {
            append("## PC 端客观现场快照（交接瞬间自动抓取）\n")
            append(pcSnapshot.trim()).append("\n\n")
        }
        append("## 第一步行动清单（Next Steps）\n")
        nextSteps.forEachIndexed { index, step ->
            append(index + 1).append(". ").append(step).append('\n')
        }
        append("\n如需核对上一会话的某个具体旧日志或决策细节，可按需调用 conversation_history(scope=\"parent\", query=...) 分页回查，不要整段搬入上下文。")
    }

    fun toUserFacingSummary(autoStart: Boolean): String = buildString {
        append("已整理结构化交接单")
        if (title.isNotBlank()) append("：「").append(title).append("」")
        if (autoStart) {
            append("，正在自动切换至全新干净会话（第 ").append(handoffDepth + 1).append(" 棒）继续推进。")
        } else {
            append("。已暂停自动切换，你可以在下方卡片点击「切新会话继续」。")
        }
    }

    companion object {
        private val json = Json {
            ignoreUnknownKeys = true
            encodeDefaults = false
        }

        fun encode(brief: SessionHandoffBrief): String = json.encodeToString(brief)

        fun decodeOrNull(raw: String?): SessionHandoffBrief? {
            if (raw.isNullOrBlank()) return null
            return runCatching { json.decodeFromString<SessionHandoffBrief>(raw) }.getOrNull()
        }
    }
}

@Serializable
internal data class SessionHandoffDirective(
    val brief: SessionHandoffBrief,
    val autoStart: Boolean,
    val reason: String = "model_handoff",
) {
    fun encode(): String = json.encodeToString(this)

    companion object {
        private val json = Json {
            ignoreUnknownKeys = true
            encodeDefaults = false
        }

        fun decodeOrNull(raw: String?): SessionHandoffDirective? {
            if (raw.isNullOrBlank()) return null
            return runCatching { json.decodeFromString<SessionHandoffDirective>(raw) }.getOrNull()
        }
    }
}

/** 单次 run 内捕获模型发起的会话交接指令，供 AgentLoop 立即收尾退出。 */
internal class SessionHandoffCapture {
    private val ref = AtomicReference<SessionHandoffDirective?>(null)

    fun record(directive: SessionHandoffDirective): Boolean = ref.compareAndSet(null, directive)

    fun peek(): SessionHandoffDirective? = ref.get()

    fun consume(): SessionHandoffDirective? = ref.getAndSet(null)
}
