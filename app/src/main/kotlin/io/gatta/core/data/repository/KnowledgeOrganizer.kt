package io.gatta.core.data.repository

/**
 * 知识库整理任务的编排信息。
 *
 * 前端只需要两件事：`hasPending()` 决定要不要显示按钮，`prompt()` 拿到要发给模型的任务。
 * 提示词放在后端，避免 UI 重写时散落在各个组件里。
 */
internal object KnowledgeOrganizer {

    fun inboxCount(): Int = KnowledgeRepository.inboxFiles().size

    fun hasPending(): Boolean = inboxCount() > 0

    /**
     * 交给当前会话模型的整理指令。
     *
     * 刻意写死分类清单和格式要求，让不同模型产出一致的结果。
     */
    fun prompt(): String =
        """
        请读取知识库收件箱 `files/knowledge/_inbox/` 里的全部文件（用 list_directory 和 read_file），
        把每份原始材料整理成结构化的知识文档，写入 `files/knowledge/<分类>/<slug>.md`。

        建议直接用 knowledge_inbox 查看清单、knowledge_write 写入，这两个工具会替你处理路径和 frontmatter。

        格式要求（每篇文首必须有 YAML frontmatter）：
        ---
        title: 具体标题
        section: 分类名
        status: active
        updated: <今天日期>
        tags: [标签1, 标签2]
        ---

        分类请从这些里选，没有合适的就新建一个带序号的分类：
        - 01-排错经验
        - 02-设备手册
        - 03-项目笔记
        - 04-资料摘录

        整理要求：
        1. 保留原文的关键事实、步骤、坑点、结论，不要泛泛概括成空话
        2. 一份原始材料对应一篇文档，标题要具体，能看出内容
        3. 正文用 Markdown，步骤写成列表，坑点单独标注
        4. 写完后列出新增了哪些文档（分类 + 标题）
        5. 处理完的材料留在收件箱，不用删除
        """.trimIndent()
}
