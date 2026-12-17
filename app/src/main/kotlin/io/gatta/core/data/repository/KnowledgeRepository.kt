package io.gatta.core.data.repository

import android.content.Context
import io.gatta.core.data.model.KnowledgeEntry
import io.gatta.core.data.model.KnowledgeSection
import java.io.File

/**
 * 本地知识库：`files/knowledge/<分类>/<slug>.md`。
 *
 * 结构（后端约定，前端按这个接线）：
 * - **内置**：`files/knowledge/`，只放一篇 README 说明格式
 * - **收件箱**：`files/knowledge/_inbox/`，上传的原始材料先落这里
 * - **外部目录**：见 [KnowledgeExternalSource]，只读参与合并，不复制不改动
 *
 * 设计要点：
 * - 不用 lateinit，任何入口都做空值兜底，初始化没走到也只返回空
 * - 不抛异常，读写全部 runCatching，失败返回空 / false
 * - `revision()` 提供目录时间戳，前端据此判断是否需要刷新列表
 */
internal object KnowledgeRepository {

    private const val SEED_ASSET_DIR = "knowledge"
    private const val INBOX = "_inbox"
    private const val ROOT_SECTION = "00-说明"

    @Volatile
    private var root: File? = null

    /** 兼容旧调用；实际来源是 [KnowledgeExternalSource]。 */
    @Volatile
    var externalRoot: File? = null
        private set

    fun init(context: Context) {
        val dir = File(context.applicationContext.filesDir, "knowledge")
        root = dir
        runCatching {
            if (!dir.exists()) dir.mkdirs()
            File(dir, INBOX).let { if (!it.exists()) it.mkdirs() }
            seedFromAssets(context, dir)
        }
        KnowledgeExternalSource.load(context)
        externalRoot = KnowledgeExternalSource.rootDir()
    }

    fun baseDir(): File? = root

    fun inboxDir(): File? = root?.let { File(it, INBOX).apply { if (!exists()) mkdirs() } }

    fun externalDir(): File? {
        externalRoot = KnowledgeExternalSource.rootDir()
        return externalRoot
    }

    /**
     * 列表版本号：内置目录、收件箱、外部目录的最新修改时间之和。
     * 前端轮询或进页面时比对，变了就重新拉 [sections]。
     */
    fun revision(): Long {
        val base = root ?: return 0L
        val stamps = buildList {
            add(base.lastModified())
            add(File(base, INBOX).lastModified())
            externalDir()?.let { add(it.lastModified()) }
            // 分类目录的修改时间不会随子文件变化，所以再扫一层
            base.listFiles()?.forEach { if (it.isDirectory) add(it.lastModified()) }
            externalDir()?.listFiles()?.forEach { if (it.isDirectory) add(it.lastModified()) }
        }
        return stamps.maxOrNull() ?: 0L
    }

    /** 内置与外部目录里的分类，合并后按名字排序。 */
    fun sections(): List<KnowledgeSection> {
        val all = buildList {
            addAll(readEntries(root))
            externalDir()?.takeIf { it != root }?.let { addAll(readEntries(it)) }
        }
        return all
            .groupBy { it.section }
            .toSortedMap()
            .map { (name, entries) -> KnowledgeSection(name, entries.sortedBy { it.slug }) }
    }

    fun find(section: String, slug: String): KnowledgeEntry? {
        val dirs = listOfNotNull(root, externalDir()).distinct()
        dirs.forEach { base ->
            val file = File(File(base, section), "$slug.md")
            if (file.isFile) return runCatching { parse(section, file) }.getOrNull()
        }
        return null
    }

    fun search(query: String): List<KnowledgeEntry> {
        val needle = query.trim()
        if (needle.isEmpty()) return emptyList()
        return sections().flatMap { it.entries }.filter { entry ->
            entry.title.contains(needle, ignoreCase = true) ||
                entry.body.contains(needle, ignoreCase = true) ||
                entry.tags.any { it.contains(needle, ignoreCase = true) }
        }
    }

    /** 写入一篇文档。分类目录不存在时创建。 */
    fun write(section: String, slug: String, rawMarkdown: String): Boolean {
        val base = root ?: return false
        return runCatching {
            val dir = File(base, section).apply { if (!exists()) mkdirs() }
            File(dir, "$slug.md").writeText(rawMarkdown)
            true
        }.getOrDefault(false)
    }

    fun delete(section: String, slug: String): Boolean {
        val base = root ?: return false
        return runCatching {
            File(File(base, section), "$slug.md").delete()
        }.getOrDefault(false)
    }

    /** 上传的原始材料落到 `_inbox/`，等 AI 读取整理。 */
    fun stageInbox(fileName: String, content: String): File? {
        val dir = inboxDir() ?: return null
        return runCatching {
            val safe = fileName.replace('/', '_').replace('\\', '_')
            File(dir, safe).apply { writeText(content) }
        }.getOrNull()
    }

    /** 收件箱里的待整理文件清单。 */
    fun inboxFiles(): List<File> {
        val dir = inboxDir() ?: return emptyList()
        return dir.listFiles()?.filter { it.isFile && !it.name.startsWith(".") }?.sortedBy { it.name }
            ?: emptyList()
    }

    fun clearInbox(): Int {
        val files = inboxFiles()
        var removed = 0
        files.forEach { if (runCatching { it.delete() }.getOrDefault(false)) removed++ }
        return removed
    }

    private fun readEntries(base: File?): List<KnowledgeEntry> {
        if (base == null || !base.isDirectory) return emptyList()
        return runCatching {
            val fromDirs = base.listFiles()
                ?.filter { it.isDirectory && it.name != INBOX }
                ?.flatMap { sectionDir ->
                    sectionDir.listFiles()
                        ?.filter { it.isFile && it.name.endsWith(".md") }
                        ?.mapNotNull { file -> runCatching { parse(sectionDir.name, file) }.getOrNull() }
                        ?: emptyList()
                }
                ?: emptyList()
            // 根目录散落的 .md（README / CHANGELOG / 词汇表）归到「00-说明」，
            // 否则它们永远进不了分类列表。
            val fromRoot = base.listFiles()
                ?.filter { it.isFile && it.name.endsWith(".md") }
                ?.mapNotNull { file -> runCatching { parse(ROOT_SECTION, file) }.getOrNull() }
                ?: emptyList()
            fromDirs + fromRoot
        }.getOrDefault(emptyList())
    }

    private fun parse(section: String, file: File): KnowledgeEntry {
        val raw = file.readText()
        val slug = file.nameWithoutExtension
        val (front, body) = splitFrontmatter(raw)
        return KnowledgeEntry(
            section = front["section"]?.trim().orEmpty().ifBlank { section },
            slug = slug,
            title = front["title"]?.trim().orEmpty().ifBlank { slug },
            tags = front["tags"]
                ?.trim()
                ?.removeSurrounding("[", "]")
                ?.split(',')
                ?.map { it.trim().trim('"', '\'') }
                ?.filter { it.isNotEmpty() }
                ?: emptyList(),
            updated = front["updated"]?.trim(),
            status = front["status"]?.trim(),
            body = body,
        )
    }

    private fun splitFrontmatter(raw: String): Pair<Map<String, String>, String> {
        val text = raw.replace("\r\n", "\n")
        if (!text.startsWith("---\n")) return emptyMap<String, String>() to text
        val end = text.indexOf("\n---", startIndex = 4)
        if (end < 0) return emptyMap<String, String>() to text
        val header = text.substring(4, end)
        val body = text.substring(minOf(end + 4, text.length)).removePrefix("\n")
        val map = header.lineSequence()
            .mapNotNull { line ->
                val idx = line.indexOf(':')
                if (idx <= 0) null else line.take(idx).trim() to line.drop(idx + 1)
            }
            .toMap()
        return map to body
    }

    /** 把 assets/knowledge 整棵树复制到私有目录；已存在的文件不覆盖，保留用户改动。 */
    private fun seedFromAssets(context: Context, dir: File) {
        runCatching { copyAssetTree(context, SEED_ASSET_DIR, dir) }
    }

    private fun copyAssetTree(context: Context, assetPath: String, target: File) {
        val children = runCatching { context.assets.list(assetPath) }.getOrNull().orEmpty()
        if (children.isEmpty()) {
            copyAssetFile(context, assetPath, target)
            return
        }
        children.forEach { child ->
            val childAsset = "$assetPath/$child"
            val childTarget = File(target, child)
            val grand = runCatching { context.assets.list(childAsset) }.getOrNull().orEmpty()
            if (grand.isEmpty()) {
                copyAssetFile(context, childAsset, childTarget)
            } else {
                childTarget.mkdirs()
                copyAssetTree(context, childAsset, childTarget)
            }
        }
    }

    private fun copyAssetFile(context: Context, assetPath: String, target: File) {
        if (target.exists()) return
        runCatching {
            target.parentFile?.mkdirs()
            context.assets.open(assetPath).use { input ->
                target.outputStream().use { output -> input.copyTo(output) }
            }
        }
    }
}
