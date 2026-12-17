package io.gatta.core.agent.memory

/**
 * 会话要点的生成与落盘规格（P8 的「自动摘要」部分）。
 *
 * 分工：
 * - `requirement()` 判断今天该不该写一条情境记忆（纯读，不改文件）
 * - `instruction()` 给模型一段收尾指令（由调用方注入，本模块不自己发请求）
 * - `parse()` 把模型输出解析成要点（容忍代码块、编号、项目符号）
 * - `render()` 渲染成 `## yyyy-MM-dd · 标题` 块，交给 `memory_write(mode=append, section=情境记忆)`
 *
 * **没有接线到主循环**：触发时机（会话结束、上下文压缩后、用户手动）属于
 * `agent/runtime` 与 `agent/model` 的地盘，本轮按用户要求不动那些板块。
 * 接线时只需在收尾处依次调 `requirement` → `instruction` →（模型）→ `parse` → 写入，
 * 不涉及本文件之外的结构改动。
 */
internal object AgentMemoryDigest {
    /** 情境记忆的分类标题，必须与 `AgentMemoryLayers` 的约定一致。 */
    val SECTION_TITLE: String = MemoryLayer.EPISODIC.title
    const val MAX_BULLETS = 8
    const val MAX_BULLET_CHARS = 200

    private val DATE = Regex("""^\d{4}-\d{2}-\d{2}$""")
    private val BULLET = Regex("""^\s*(?:[-*•·]|\d+[.、)）])\s*(.+)$""")
    private val FENCE = Regex("""^\s*```""")

    internal data class Requirement(
        val due: Boolean,
        val reason: String,
        val lastDate: String?,
    )

    fun requirement(content: String, today: String): Requirement {
        require(DATE.matches(today)) { "today 必须是 yyyy-MM-dd" }
        val layout = AgentMemoryLayers.parse(content)
        if (layout.hasEntryOn(MemoryLayer.EPISODIC, today)) {
            return Requirement(
                due = false,
                reason = "今天（$today）已经写过情境记忆",
                lastDate = today,
            )
        }
        val lastDate = layout.latestDate(MemoryLayer.EPISODIC)
        return Requirement(
            due = true,
            reason = if (lastDate == null) {
                "还没有任何情境记忆条目"
            } else {
                "最近一条情境记忆是 $lastDate"
            },
            lastDate = lastDate,
        )
    }

    fun instruction(date: String): String = buildString {
        appendLine("## 本次收尾：写一条情境记忆（$date）")
        appendLine()
        appendLine("把这次对话里**跨对话仍然有用**的内容压成 3–$MAX_BULLETS 条要点，用 `- ` 开头的列表回答，")
        appendLine("不要标题、不要代码块、不要复述对话。")
        appendLine()
        appendLine("应该写：做出的决定、确认的事实、卡住的点和下一步、用户明确表达的偏好。")
        appendLine("不要写：过程流水、临时状态、凭据与验证码、已经写进核心记忆的内容。")
        append("每条不超过 $MAX_BULLET_CHARS 字。")
    }

    /**
     * 解析模型输出。只认列表项，所以「它回了一大段散文」不会被误当成要点写进记忆。
     * 返回空列表表示没解析出东西，调用方应视为失败而不是写一条空记录。
     */
    fun parse(raw: String): List<String> {
        if (raw.isBlank()) return emptyList()
        val bullets = LinkedHashSet<String>()
        var inFence = false
        raw.split('\n').forEach { line ->
            if (FENCE.containsMatchIn(line)) {
                inFence = !inFence
                return@forEach
            }
            if (inFence) return@forEach
            val match = BULLET.matchEntire(line) ?: return@forEach
            val text = match.groupValues[1]
                .trim()
                .trim('。', '；', ';', ' ')
                .take(MAX_BULLET_CHARS)
            if (text.isNotEmpty()) bullets += text
        }
        return bullets.take(MAX_BULLETS)
    }

    fun render(date: String, title: String?, bullets: List<String>): String {
        if (bullets.isEmpty()) return ""
        val heading = if (title.isNullOrBlank()) "## $date" else "## $date · ${title.trim()}"
        return buildString {
            appendLine(heading)
            bullets.take(MAX_BULLETS).forEach { bullet ->
                appendLine("- ${bullet.trim().take(MAX_BULLET_CHARS)}")
            }
        }.trimEnd('\n')
    }

    /** 便利方法：解析 + 渲染一次做完；解析失败返回 null。 */
    fun block(date: String, title: String?, raw: String): String? =
        parse(raw).takeIf { it.isNotEmpty() }?.let { render(date, title, it) }

    /**
     * 模型收尾回复 → `memory_write` 的实参。
     *
     * 接线方（`agent/runtime` 的收尾钩子）拿到模型回复、当前 revision 与日期后调这一个方法，
     * 把返回值原样喂给 `memory_write` 即可，不必自己拼 `mode` / `section` / `content`。
     * 这里**不发起请求、不写文件**：它只是把「该写什么」变成「怎么写」。
     *
     * 返回 null 表示**不该写**（今天已经写过，或模型没给出列表），调用方据此跳过，不得写空记录。
     */
    fun writeArguments(
        content: String,
        today: String,
        revision: String,
        modelReply: String,
        title: String? = null,
    ): Map<String, Any>? {
        if (!requirement(content, today).due) return null
        val block = block(today, title, modelReply) ?: return null
        return mapOf(
            "mode" to "append",
            "section" to SECTION_TITLE,
            "revision" to revision,
            "content" to block,
        )
    }
}
