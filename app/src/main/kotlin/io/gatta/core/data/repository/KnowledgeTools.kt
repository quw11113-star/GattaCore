package io.gatta.core.data.repository

import io.gatta.core.data.model.KnowledgeEntry

/**
 * 给 AI 用的知识库读写接口。
 *
 * 全部返回纯文本，方便直接作为工具结果塞回模型上下文。
 * 这一层不做权限判断——调用方（工具层）负责决定是否暴露给模型。
 *
 * 与「文件工具」的区别：这里按知识库语义操作（分类、条目、frontmatter），
 * AI 不需要自己拼目录路径和格式，也不会误写到 `_inbox/`。
 */
internal object KnowledgeTools {

    /** 分类 + 条目清单，带每篇的标题、标签、更新时间。 */
    fun listText(): String {
        val sections = KnowledgeRepository.sections()
        if (sections.isEmpty()) {
            return "知识库为空。可以先用 knowledge_write 写入第一篇文档，或让用户上传材料。"
        }
        return buildString {
            append("知识库共 ${sections.sumOf { it.count }} 篇，分 ${sections.size} 类：\n\n")
            sections.forEach { section ->
                append("## ${section.name}（${section.count}）\n")
                section.entries.forEach { entry ->
                    append("- `").append(entry.id).append("` ").append(entry.title)
                    if (entry.tags.isNotEmpty()) append("  [").append(entry.tags.joinToString(", ")).append("]")
                    entry.updated?.takeIf { it.isNotBlank() }?.let { append("  ").append(it) }
                    append("\n")
                }
                append("\n")
            }
            val ext = KnowledgeExternalSource.statusText()
            append("外部目录：").append(ext).append("\n")
            append("收件箱待整理：").append(KnowledgeRepository.inboxFiles().size).append(" 个文件\n")
        }
    }

    /** 读一篇全文。参数用 `分类/slug` 形式。 */
    fun readText(entryId: String): String {
        val trimmed = entryId.trim().trim('/', '`')
        val section = trimmed.substringBefore('/', missingDelimiterValue = "")
        val slug = trimmed.substringAfter('/', missingDelimiterValue = "")
        if (section.isBlank() || slug.isBlank()) {
            return "参数格式应为 `分类/slug`，例如 `01-排错经验/adb-pairing-fail`。"
        }
        val entry = KnowledgeRepository.find(section, slug)
            ?: return "没有找到 `$trimmed`。用 knowledge_list 看可用条目。"
        return buildString {
            append("# ").append(entry.title).append("\n\n")
            append("分类：").append(entry.section)
            entry.updated?.takeIf { it.isNotBlank() }?.let { append(" · ").append(it) }
            if (entry.tags.isNotEmpty()) append(" · ").append(entry.tags.joinToString(" / "))
            append("\n\n")
            append(entry.body)
        }
    }

    /**
     * 写入一篇。`markdown` 必须带 frontmatter；缺了就补一个最小可用的。
     * 返回写入结果与最终路径。
     */
    fun writeText(section: String, slug: String, markdown: String): String {
        val cleanSection = section.trim().ifBlank { return "分类不能为空" }
        val cleanSlug = slug.trim()
            .replace(" ", "-")
            .replace("/", "-")
            .ifBlank { return "slug 不能为空" }
        val body = markdown.trim()
        if (body.isBlank()) return "内容为空，未写入"

        val finalContent = if (body.startsWith("---")) {
            body
        } else {
            buildString {
                append("---\n")
                append("title: ").append(cleanSlug).append("\n")
                append("section: ").append(cleanSection).append("\n")
                append("status: active\n")
                append("---\n\n")
                append(body)
            }
        }

        val ok = KnowledgeRepository.write(cleanSection, cleanSlug, finalContent)
        return if (ok) {
            "已写入 `$cleanSection/$cleanSlug.md`，分类「$cleanSection」现有 " +
                (KnowledgeRepository.sections().firstOrNull { it.name == cleanSection }?.count ?: 0) + " 篇。"
        } else {
            "写入失败：知识库根目录不可用（应用未初始化或私有目录不可写）。"
        }
    }

    /** 全文检索。 */
    fun searchText(query: String): String {
        val needle = query.trim()
        if (needle.isBlank()) return "搜索词不能为空"
        val hits = KnowledgeRepository.search(needle)
        if (hits.isEmpty()) return "没有匹配「$needle」的文档。"
        return buildString {
            append("匹配「").append(needle).append("」共 ").append(hits.size).append(" 篇：\n\n")
            hits.take(MAX_SEARCH_HITS).forEach { entry: KnowledgeEntry ->
                append("- `").append(entry.id).append("` ").append(entry.title).append("\n")
            }
            if (hits.size > MAX_SEARCH_HITS) {
                append("\n（只列出前 $MAX_SEARCH_HITS 条）")
            }
        }
    }

    /** 收件箱清单：文件名 + 大小 + 开头摘要，方便 AI 决定怎么整理。 */
    fun inboxText(): String {
        val files = KnowledgeRepository.inboxFiles()
        if (files.isEmpty()) return "收件箱为空，没有待整理材料。"
        return buildString {
            append("收件箱有 ").append(files.size).append(" 个待整理文件：\n\n")
            files.take(MAX_INBOX_PREVIEW).forEach { file ->
                val preview = runCatching {
                    file.readText().take(200).replace("\n", " ")
                }.getOrDefault("")
                append("- `").append(file.name).append("`  ").append(file.length()).append(" 字节\n")
                append("  ").append(preview).append("\n\n")
            }
            if (files.size > MAX_INBOX_PREVIEW) {
                append("（只预览前 $MAX_INBOX_PREVIEW 个，其余用文件工具读取）\n")
            }
        }
    }

    private const val MAX_SEARCH_HITS = 20
    private const val MAX_INBOX_PREVIEW = 10
}
