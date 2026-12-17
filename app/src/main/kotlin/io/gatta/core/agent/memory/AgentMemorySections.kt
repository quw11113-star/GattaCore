package io.gatta.core.agent.memory

/**
 * 往指定一级分类里追加内容。
 *
 * 解决的问题：`memory_write(mode=append)` 只能接在文件末尾，于是「情境记忆」这类
 * 按日期累积的分类早晚会被后来的追加挤到中间，再往后就成了散落各处的一堆块。
 * 这里让它总能落到自己分类的末尾。
 *
 * 纯字符串运算，不碰文件；调用方负责 revision 校验与落盘。
 */
internal object AgentMemorySections {
    /**
     * 分类已存在 → 插在该分类最后一行之后（也就是下一个一级标题之前）；
     * 分类不存在 → 在文件末尾新建该分类。
     */
    fun insert(content: String, sectionTitle: String, block: String): String {
        val heading = normalizeHeading(sectionTitle)
        val body = block.trim('\n')
        if (body.isBlank()) return content
        val layer = AgentMemoryLayers.layerOf(heading)
        val layout = AgentMemoryLayers.parse(content)
        val category = layout.categories.firstOrNull { candidate ->
            candidate.heading.trim() == heading ||
                (layer != MemoryLayer.OTHER && candidate.layer == layer &&
                    candidate.heading.trimStart('#').trim().contains(heading.trimStart('#').trim()))
        }
        if (content.isBlank()) {
            return "$heading\n\n$body\n"
        }
        val lines = content.split('\n').toMutableList()
        if (category == null) {
            while (lines.isNotEmpty() && lines.last().isBlank()) lines.removeAt(lines.lastIndex)
            lines += listOf("", heading, "", body)
            return lines.joinToString("\n") + "\n"
        }
        // 分类末尾：endLine 是该分类最后一行（1 起始），插在它后面。
        var insertAt = category.endLine
        while (insertAt > category.startLine && lines[insertAt - 1].isBlank()) insertAt--
        lines.addAll(insertAt, listOf("", body))
        return lines.joinToString("\n")
    }

    private fun normalizeHeading(sectionTitle: String): String {
        val trimmed = sectionTitle.trim()
        if (trimmed.isEmpty()) return trimmed
        return if (trimmed.startsWith("# ")) trimmed else "# ${trimmed.trimStart('#').trim()}"
    }
}
