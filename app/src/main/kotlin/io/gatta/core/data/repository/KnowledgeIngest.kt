package io.gatta.core.data.repository

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import java.io.File
import java.util.zip.ZipFile

/**
 * 把外部文件读进知识库的 `_inbox/`。
 *
 * 规则（按用户要求）：
 * - `.md` `.txt` `.json` 直接读文本
 * - `.zip` **仅接受 Store（未压缩）**；遇到 Deflate 等压缩条目一律拒绝并要求先解压
 * - 其它类型拒绝
 *
 * 只做「读进来」，不调模型。整理交给 AI 读 `_inbox/`。
 */
internal object KnowledgeIngest {

    data class Result(
        val imported: Int,
        val message: String,
        val stagedNames: List<String> = emptyList(),
    )

    fun ingest(context: Context, uri: Uri): Result {
        val name = queryDisplayName(context, uri) ?: "upload"
        val ext = name.substringAfterLast('.', "").lowercase()
        return runCatching {
            when (ext) {
                "md", "txt", "json" -> ingestSingleText(context, uri, name)
                "zip" -> ingestZip(context, uri, name)
                else -> Result(0, "不支持的文件类型：.${ext.ifBlank { "未知" }}")
            }
        }.getOrElse { e -> Result(0, "读取失败：${e.message ?: e::class.java.simpleName}") }
    }

    private fun ingestSingleText(context: Context, uri: Uri, name: String): Result {
        val text = runCatching {
            context.contentResolver.openInputStream(uri)?.use { it.readBytes().toString(Charsets.UTF_8) }
        }.getOrNull() ?: return Result(0, "无法读取文件内容")
        if (text.isBlank()) return Result(0, "文件是空的")
        val staged = KnowledgeRepository.stageInbox(name, text) ?: return Result(0, "写入收件箱失败")
        return Result(1, "已导入 1 个文件到收件箱", listOf(staged.name))
    }

    private fun ingestZip(context: Context, uri: Uri, name: String): Result {
        // ZipFile 需要真实路径，先把上传内容拷到缓存目录
        val tmp = File(context.cacheDir, "knowledge-ingest-${System.currentTimeMillis()}.zip")
        runCatching {
            context.contentResolver.openInputStream(uri)?.use { input ->
                tmp.outputStream().use { output -> input.copyTo(output) }
            }
        }.getOrElse { return Result(0, "复制压缩包失败：${it.message}") }

        try {
            ZipFile(tmp).use { zip ->
                val entries = zip.entries().toList()
                val textEntries = entries.filter { entry ->
                    !entry.isDirectory && entry.name.substringAfterLast('.', "").lowercase() in setOf("md", "txt", "json")
                }
                if (textEntries.isEmpty()) {
                    return Result(0, "压缩包里没有 .md / .txt / .json 文件")
                }

                // 判断是否压缩：Store 的 size 与 compressedSize 相等
                val compressed = textEntries.filter { it.size >= 0 && it.compressedSize >= 0 && it.size != it.compressedSize }
                if (compressed.isNotEmpty()) {
                    return Result(
                        0,
                        "这个压缩包使用 Deflate 压缩（${compressed.size} 个文件），请先解压后再导入，或直接用「仅存储」方式重新打包。",
                    )
                }

                var imported = 0
                val staged = mutableListOf<String>()
                textEntries.take(MAX_ENTRIES).forEach { entry ->
                    val content = runCatching {
                        zip.getInputStream(entry).use { it.readBytes().toString(Charsets.UTF_8) }
                    }.getOrNull().orEmpty()
                    if (content.isNotBlank()) {
                        val flat = entry.name.replace('/', '_')
                        KnowledgeRepository.stageInbox(flat, content)?.let {
                            staged += it.name
                            imported++
                        }
                    }
                }
                val skipped = textEntries.size - imported
                return Result(
                    imported,
                    buildString {
                        append("已导入 $imported 个文件到收件箱")
                        if (skipped > 0) append("（跳过 $skipped 个空文件或超出上限）")
                    },
                    staged,
                )
            }
        } finally {
            runCatching { tmp.delete() }
        }
    }

    private fun queryDisplayName(context: Context, uri: Uri): String? {
        return runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { cursor ->
                    if (cursor.moveToFirst()) cursor.getString(0) else null
                }
        }.getOrNull()
    }

    private const val MAX_ENTRIES = 200
}
