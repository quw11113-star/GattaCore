package io.gatta.core.agent.terminal

import org.json.JSONArray
import org.json.JSONObject

/**
 * 轻量代码仓库骨架索引器（Repo Map）。
 *
 * 在大型代码库重构的摸底阶段，先扫出目录结构与顶层类/接口/函数签名，
 * 让模型直奔目标文件和行号，减少大量盲目 `list_directory` / `grep_files` 往返。
 * 全程复用 [FileToolBackend]，自动遵守目录访问边界、取消信号与大小上限。
 */
internal class RepoMapBuilder(
    private val backend: FileToolBackend,
    private val maxFiles: Int = DEFAULT_MAX_FILES,
    private val maxDepth: Int = DEFAULT_MAX_DEPTH,
    private val maxOutputChars: Int = DEFAULT_MAX_OUTPUT_CHARS,
) {
    private val textReader = FileToolTextReader(backend)

    fun build(path: String): String = fileToolOperation("repo_map") {
        val root = backend.resolve(path)
        val rootStat = backend.stat(root)
        if (rootStat.kind != FileToolKind.DIRECTORY) {
            throw FileToolException("NOT_DIRECTORY", "repo_map 目标必须是目录")
        }
        val cappedFiles = maxFiles.coerceIn(1, MAX_FILES_LIMIT)
        val cappedDepth = maxDepth.coerceIn(1, MAX_DEPTH_LIMIT)

        val entries = JSONArray()
        val lines = StringBuilder()
        var filesIndexed = 0
        var truncated = false
        val stack = ArrayDeque<Pair<String, Int>>()
        stack.addLast("" to 0)

        while (stack.isNotEmpty() && filesIndexed < cappedFiles) {
            backend.checkActive()
            val (relativeDir, depth) = stack.removeLast()
            val dirPath = join(root, relativeDir)
            val children = listAllChildren(dirPath)
            val subDirs = ArrayList<Pair<String, Int>>()
            for (child in children) {
                backend.checkActive()
                if (child.name.startsWith('.')) continue
                val childRel = if (relativeDir.isEmpty()) child.name else "$relativeDir/${child.name}"
                when (child.kind) {
                    FileToolKind.DIRECTORY -> {
                        if (child.name !in IGNORED_DIRS && depth + 1 <= cappedDepth) {
                            subDirs += childRel to (depth + 1)
                        }
                    }
                    FileToolKind.FILE -> {
                        if (filesIndexed >= cappedFiles) {
                            truncated = true
                            break
                        }
                        if (!isSupportedSourceFile(child.name)) continue
                        val symbols = extractSymbols(child)
                        val line = buildString {
                            append(childRel)
                            if (symbols.isNotEmpty()) {
                                append(" :: ")
                                append(symbols.joinToString(", "))
                            }
                        }
                        if (lines.length + line.length + 1 > maxOutputChars) {
                            truncated = true
                            break
                        }
                        lines.append(line).append('\n')
                        entries.put(
                            JSONObject()
                                .put("relative_path", childRel)
                                .put("size_bytes", child.sizeBytes)
                                .put("symbols", JSONArray(symbols)),
                        )
                        filesIndexed++
                    }
                    else -> Unit
                }
            }
            if (truncated) break
            for (index in subDirs.indices.reversed()) {
                stack.addLast(subDirs[index])
            }
        }
        if (stack.isNotEmpty()) truncated = true

        JSONObject()
            .put("ok", true)
            .put("tool", "repo_map")
            .put("environment", backend.environment)
            .put("identity", backend.identity)
            .put("path", root)
            .put("files_indexed", filesIndexed)
            .put("truncated", truncated)
            .put("entries", entries)
            .put("map", lines.toString().trimEnd())
    }

    private fun listAllChildren(dirPath: String): List<FileToolStat> {
        val result = ArrayList<FileToolStat>()
        var offset = 0
        var revision: String? = null
        while (result.size < MAX_CHILDREN_PER_DIR) {
            val page = runCatching {
                backend.list(dirPath, offset, 100, revision)
            }.getOrNull() ?: break
            revision = page.revision
            result.addAll(page.entries)
            if (!page.hasMore || page.entries.isEmpty()) break
            offset = page.nextOffset
        }
        return result.sortedBy { it.name }
    }

    private fun extractSymbols(stat: FileToolStat): List<String> {
        if (stat.sizeBytes <= 0L || stat.sizeBytes > MAX_SCAN_FILE_BYTES) return emptyList()
        val chunk = runCatching {
            textReader.read(stat, 0L, minOf(stat.sizeBytes, MAX_HEAD_READ_BYTES.toLong()).toInt())
        }.getOrNull() ?: return emptyList()
        val ext = stat.name.substringAfterLast('.', "").lowercase()
        val pattern = when (ext) {
            "kt", "kts" -> KOTLIN_SYMBOL_REGEX
            "java" -> JAVA_SYMBOL_REGEX
            "ts", "tsx", "js", "jsx", "mjs" -> JS_TS_SYMBOL_REGEX
            "py" -> PYTHON_SYMBOL_REGEX
            "go" -> GO_SYMBOL_REGEX
            "rs" -> RUST_SYMBOL_REGEX
            else -> return emptyList()
        }
        val symbols = LinkedHashSet<String>()
        for (line in chunk.text.lineSequence()) {
            val trimmed = line.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("//") || trimmed.startsWith("*") || trimmed.startsWith("#")) {
                continue
            }
            val match = pattern.find(trimmed) ?: continue
            val kind = match.groupValues.getOrNull(1).orEmpty().trim()
            val name = match.groupValues.getOrNull(2).orEmpty().trim()
            if (name.isNotEmpty()) {
                symbols += if (kind.isNotEmpty()) "$kind $name" else name
                if (symbols.size >= MAX_SYMBOLS_PER_FILE) break
            }
        }
        return symbols.toList()
    }

    private fun isSupportedSourceFile(name: String): Boolean {
        val ext = name.substringAfterLast('.', "").lowercase()
        return ext in SOURCE_EXTENSIONS
    }

    private fun join(root: String, relative: String): String =
        if (relative.isEmpty()) root else "${root.trimEnd('/')}/$relative"

    private companion object {
        const val DEFAULT_MAX_FILES = 80
        const val MAX_FILES_LIMIT = 200
        const val DEFAULT_MAX_DEPTH = 6
        const val MAX_DEPTH_LIMIT = 12
        const val DEFAULT_MAX_OUTPUT_CHARS = 16_000
        const val MAX_CHILDREN_PER_DIR = 500
        const val MAX_SCAN_FILE_BYTES = 512 * 1024L
        const val MAX_HEAD_READ_BYTES = 16_000
        const val MAX_SYMBOLS_PER_FILE = 12

        val IGNORED_DIRS = setOf(
            ".git", ".gradle", ".idea", "build", "out", "target", "dist",
            "node_modules", "__pycache__", ".venv", "venv", ".gatta",
        )

        val SOURCE_EXTENSIONS = setOf(
            "kt", "kts", "java", "ts", "tsx", "js", "jsx", "mjs",
            "py", "go", "rs", "c", "cc", "cpp", "h", "hpp",
        )

        val KOTLIN_SYMBOL_REGEX = Regex(
            """^(?:(?:public|internal|private|protected|abstract|open|sealed|data|value|inline|enum|annotation|expect|actual|suspend|override|tailrec|operator|infix)\s+)*(class|interface|object|fun|typealias)\s+(?:<[^>]+>\s+)?([A-Za-z_][A-Za-z0-9_]*)""",
        )
        val JAVA_SYMBOL_REGEX = Regex(
            """^(?:(?:public|protected|private|abstract|final|static|sealed)\s+)*(class|interface|enum|record)\s+([A-Za-z_][A-Za-z0-9_]*)""",
        )
        val JS_TS_SYMBOL_REGEX = Regex(
            """^(?:export\s+)?(?:default\s+)?(?:declare\s+)?(?:async\s+)?(class|interface|type|enum|function|const)\s+([A-Za-z_$][A-Za-z0-9_$]*)""",
        )
        val PYTHON_SYMBOL_REGEX = Regex(
            """^(?:async\s+)?(class|def)\s+([A-Za-z_][A-Za-z0-9_]*)""",
        )
        val GO_SYMBOL_REGEX = Regex(
            """^(type|func)\s+(?:\([^)]+\)\s+)?([A-Za-z_][A-Za-z0-9_]*)""",
        )
        val RUST_SYMBOL_REGEX = Regex(
            """^(?:pub(?:\([^)]*\))?\s+)?(?:async\s+)?(struct|enum|trait|fn|mod)\s+([A-Za-z_][A-Za-z0-9_]*)""",
        )
    }
}
