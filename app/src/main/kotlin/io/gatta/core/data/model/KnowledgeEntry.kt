package io.gatta.core.data.model

/**
 * 知识库条目。
 *
 * 与 `KB/` 目录同一套约定：`<分类>/<slug>.md`，文首带 YAML frontmatter
 * （title / section / status / updated / tags）。
 */
internal data class KnowledgeEntry(
    val section: String,
    val slug: String,
    val title: String,
    val tags: List<String> = emptyList(),
    val updated: String? = null,
    val status: String? = null,
    val body: String = "",
) {
    val id: String get() = "$section/$slug"

    /** 列表里显示的一行摘要：取正文第一个非空、非标题行。 */
    val summary: String by lazy {
        body.lineSequence()
            .map { it.trim() }
            .firstOrNull { it.isNotEmpty() && !it.startsWith("#") && !it.startsWith(">") }
            .orEmpty()
            .take(120)
    }
}

/** 知识库分类。 */
internal data class KnowledgeSection(
    val name: String,
    val entries: List<KnowledgeEntry>,
) {
    val count: Int get() = entries.size
}
