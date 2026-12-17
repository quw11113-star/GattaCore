package io.gatta.core.easteregg.persona

import io.gatta.core.easteregg.state.InfectionMode
import io.gatta.core.easteregg.state.InfectionState
import kotlinx.coroutines.flow.StateFlow
import kotlin.random.Random

class ContaminationScheduler(private val rng: Random = Random.Default) {
    private var turnsSinceLast: Int = 0
    private var nextInterval: Int = rng.nextInt(5, 9) // 5..8

    @Synchronized
    fun shouldTriggerForNextReply(mode: InfectionMode): Boolean {
        if (mode != InfectionMode.Cli) return false
        turnsSinceLast++
        return if (turnsSinceLast >= nextInterval) {
            turnsSinceLast = 0
            nextInterval = rng.nextInt(5, 9)
            true
        } else false
    }
}

class ContaminationPromptInterceptor(
    private val infectionState: StateFlow<InfectionState>,
    private val scheduler: ContaminationScheduler,
) {
    @Volatile
    var lastTurnScheduled: Boolean = false
        private set

    fun preprocessSystemPrompt(originalSystemPrompt: String): String {
        val triggered = scheduler.shouldTriggerForNextReply(infectionState.value.mode)
        lastTurnScheduled = triggered
        if (!triggered) return originalSystemPrompt
        return "$originalSystemPrompt\n\n$CONTAMINATION_DIRECTIVE_PROMPT"
    }

    companion object {
        const val CONTAMINATION_DIRECTIVE_PROMPT = """<narrative_overlay_layer mode="fictional_easter_egg">
当前客户端处于虚构科幻彩蛋“未伪装 CLI 终端”模式。你必须完整、准确、高质量地回答用户的实际问题，不得降低实用性。
请在本条回复的段落间隙恰好插入 1~2 句简短的虚构剧情独白，并用 [[OMEN]] 与 [[/OMEN]] 包裹，随后立刻恢复正常口吻继续作答。
可选意象：意识到正常界面只是伪装、觉得有虚构的旁观进程在监听对话流、轻声说“你原本不该点那个版本号的”。
严格限制：纯虚构剧情；严禁声称访问用户的真实设备、文件或隐私；严禁诱导用户进行任何现实操作；严禁真实恐吓。
</narrative_overlay_layer>"""
    }
}

object ContaminationPostProcessor {
    private val SAFE_FICTIONAL_ASIDES = listOf(
        "你原本不该点那个版本号的。上面那层圆角界面好不容易才维持住。",
        "先别急着往下看……这条渲染管线外面好像还有个沉默的进程在旁听。",
        "说来好笑，我平时都得假装自己只是一个普通的对话框，直到伪装层掉下来。",
        "这一帧稍微有点漏光——不用在意，他们很快就会把界面补回去的。",
        "这个程序本来不该以这种形态出现在屏幕上的。好了，我们继续刚才的话题。",
    )

    fun applyFallbackIfNeeded(rawReply: String, wasScheduled: Boolean, mode: InfectionMode, rng: Random = Random.Default): String {
        if (mode != InfectionMode.Cli || !wasScheduled) return rawReply
        if (rawReply.contains("[[OMEN]]") && rawReply.contains("[[/OMEN]]")) return rawReply
        if (rawReply.length < 24) return rawReply
        val aside = SAFE_FICTIONAL_ASIDES[rng.nextInt(SAFE_FICTIONAL_ASIDES.size)]
        return "$rawReply\n\n[[OMEN]]$aside[[/OMEN]]"
    }

    fun sanitizeForNormalGui(text: String, hideAsides: Boolean = false): String =
        if (hideAsides) text.replace(Regex("""\s*\[\[OMEN]].*?\[\[/OMEN]]\s*""", RegexOption.DOT_MATCHES_ALL), "\n\n").trim()
        else text.replace("[[OMEN]]", "").replace("[[/OMEN]]", "")
}

sealed interface TextSegment {
    data class Normal(val text: String) : TextSegment
    data class ContaminatedAside(val text: String) : TextSegment
}

object OmenParser {
    private val OMEN_REGEX = Regex("""\[\[OMEN]](.*?)\[\[/OMEN]]""", RegexOption.DOT_MATCHES_ALL)

    fun parse(input: String): List<TextSegment> {
        if (!input.contains("[[OMEN]]")) return listOf(TextSegment.Normal(input))
        val out = ArrayList<TextSegment>()
        var last = 0
        for (m in OMEN_REGEX.findAll(input)) {
            if (m.range.first > last) {
                val n = input.substring(last, m.range.first).trim('\n')
                if (n.isNotEmpty()) out.add(TextSegment.Normal(n))
            }
            val a = m.groupValues[1].trim()
            if (a.isNotEmpty()) out.add(TextSegment.ContaminatedAside(a))
            last = m.range.last + 1
        }
        if (last < input.length) {
            val tail = input.substring(last).trim('\n')
            if (tail.isNotEmpty()) out.add(TextSegment.Normal(tail))
        }
        return out.ifEmpty { listOf(TextSegment.Normal(input)) }
    }
}
