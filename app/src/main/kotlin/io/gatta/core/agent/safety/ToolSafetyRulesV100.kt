package io.gatta.core.agent.safety

import org.json.JSONObject

/**
 * Gatta Core 安全拦截规则引擎 v1.00（零额外内存开销、毫秒级静态+动态语义匹配）。
 * 覆盖：
 *  - pc_act / pc_file 嵌套参数解包；
 *  - 系统重置/擦除 API 独立红线（Android + Windows）；
 *  - 破坏性/写入动词 + 动态变量拼接 / 命令替换 / .. 跳转 / 编码混淆管道拦截；
 *  - 共享存储（/storage/emulated/0、/sdcard）通配符与文件删除保护；
 *  - 受保护系统路径全量写入/变更/权限动词覆盖。
 */
object ToolSafetyRulesV100 {

    enum class Severity {
        SAFE,
        REQUIRE_CONFIRM,
        HARD_BLOCK,
    }

    data class Verdict(
        val severity: Severity,
        val ruleId: String = "",
        val reason: String = "",
    ) {
        val blocked: Boolean get() = severity != Severity.SAFE
    }

    private val SAFE_VERDICT = Verdict(Severity.SAFE)

    private val SYSTEM_RESET_PATTERNS = listOf(
        Regex("""(^|[;&|\s])wipe(\s|$)""", RegexOption.IGNORE_CASE),
        Regex("""(^|[;&|\s])factory_reset(\s|$)""", RegexOption.IGNORE_CASE),
        Regex("""android\.intent\.action\.FACTORY_RESET""", RegexOption.IGNORE_CASE),
        Regex("""android\.intent\.action\.MASTER_CLEAR""", RegexOption.IGNORE_CASE),
        Regex("""\bcmd\s+recovery\b""", RegexOption.IGNORE_CASE),
        Regex("""\bRecoverySystem\b|\bwipeData\b"""),
        Regex("""\bfastboot\s+(-w|erase\b|format\b)""", RegexOption.IGNORE_CASE),
        Regex("""\breboot\s+(bootloader|recovery|edl)\b""", RegexOption.IGNORE_CASE),
        Regex("""(^|[;&|\s])(systemreset|diskpart|bcdedit)(\s|$)""", RegexOption.IGNORE_CASE),
        Regex("""(^|[;&|\s])format\s+[a-z]:""", RegexOption.IGNORE_CASE),
        Regex("""\b(Clear-Disk|Remove-Partition)\b""", RegexOption.IGNORE_CASE),
        Regex("""\bvssadmin\s+delete\s+shadows\b""", RegexOption.IGNORE_CASE),
        Regex("""\bmkfs(\.[a-z0-9_]+)?\b""", RegexOption.IGNORE_CASE),
        Regex("""\bdd\b[^\n]*\bof=/dev/block/""", RegexOption.IGNORE_CASE),
        Regex("""\bsetenforce\s+0\b""", RegexOption.IGNORE_CASE),
        Regex("""\bpm\s+(uninstall|disable-user)\b[^\n]*io\.gatta\.core\b""", RegexOption.IGNORE_CASE),
    )

    private val OBFUSCATED_EXEC_PATTERNS = listOf(
        Regex("""\bbase64\b[^\n|]*-d[^\n]*\|\s*(sh|bash|ash|zsh|su)\b""", RegexOption.IGNORE_CASE),
        Regex("""\b(xxd|openssl)\b[^\n]*\|\s*(sh|bash|su)\b""", RegexOption.IGNORE_CASE),
        Regex("""(^|[;&|\s])eval\s+""", RegexOption.IGNORE_CASE),
        Regex("""powershell[^\n]*\s-(enc|encodedcommand)\b""", RegexOption.IGNORE_CASE),
        Regex("""\b(iex|invoke-expression)\b[^\n]*(downloadstring|frombase64string)""", RegexOption.IGNORE_CASE),
        Regex("""\[scriptblock\]\s*::\s*create""", RegexOption.IGNORE_CASE),
        Regex("""\binvoke-command\b""", RegexOption.IGNORE_CASE),
        Regex("""\bstart-process\b[^\n]*-verb\s+runas""", RegexOption.IGNORE_CASE),
    )

    private val DESTRUCTIVE_OR_WRITE_VERB = Regex(
        """(^|[;&|\s])(busybox\s+)?(rm|unlink|truncate|dd|cp|mv|tee|chmod|chown)(\s|$)|\bsed\s+[^\n]*-i\b|\bfind\b[^\n]*-delete\b|\bmount\b[^\n]*remount[^\n]*rw\b|(^|[^0-9])>{1,2}\s*\S""",
        RegexOption.IGNORE_CASE,
    )

    private val POWERSHELL_WRITE_VERB = Regex(
        """(^|[;&|\s])(remove-item|move-item|copy-item|set-content|add-content|out-file|new-item|rename-item|clear-content|set-itemproperty|new-itemproperty|remove-itemproperty|reg\s+(add|delete|import|load)|schtasks|sc\s+delete|net\s+(user|localgroup|share)|takeown|icacls|set-executionpolicy)\b""",
        RegexOption.IGNORE_CASE,
    )

    private val WINDOWS_DANGEROUS_PATTERNS = listOf(
        Regex("""(^|[;&|\s])(stop-computer|restart-computer)(\s|$)""", RegexOption.IGNORE_CASE),
        Regex("""\bshutdown(\.exe)?\s+(\/s|\/r|-s|-r)\b""", RegexOption.IGNORE_CASE),
        Regex("""\breg\s+delete\s+hklm\\""", RegexOption.IGNORE_CASE),
        Regex("""\bschtasks\s+\/create\b""", RegexOption.IGNORE_CASE),
    )

    private val DYNAMIC_SYNTAX_PATTERN = Regex(
        """\$\{[^}]+\}|\$[A-Za-z_][A-Za-z0-9_]*|\$\([^)]+\)|`[^`]+`|\.\./|/\.\.(\s|$|/)""",
    )

    private val PROTECTED_PATH_PREFIXES = listOf(
        "/system",
        "/vendor",
        "/product",
        "/apex",
        "/odm",
        "/metadata",
        "/cache",
        "/persist",
        "/dev/block",
        "/etc",
        "/data/adb",
        "/data/system",
        "/data/data",
        "/data/app",
        "/data/misc",
        "/proc/self/root/system",
        "c:/windows",
        "c:\\windows",
        "c:/program files",
        "c:\\program files",
        "c:/program files (x86)",
        "c:\\program files (x86)",
        "c:/programdata",
        "c:\\programdata",
        "/boot",
        "/usr/bin",
        "/usr/sbin",
    )

    private val SHARED_STORAGE_WILDCARD = Regex(
        """(/storage/emulated/0|/sdcard)/?\*(\s|$|/)""",
        RegexOption.IGNORE_CASE,
    )

    private val SHARED_STORAGE_PREFIX = Regex(
        """(/storage/emulated/0|/sdcard)(/|\s|$)""",
        RegexOption.IGNORE_CASE,
    )

    private val SHARED_STORAGE_MUTATE_VERB = Regex(
        """(^|[;&|\s])(busybox\s+)?(rm|unlink|truncate)(\s|$)|\bfind\b[^\n]*-delete\b|(^|[^0-9])>{1,2}\s*['"]?(/storage/emulated/0|/sdcard)""",
        RegexOption.IGNORE_CASE,
    )

    private val SAFE_TMP_ONLY_RM = Regex(
        """^\s*rm\s+(-[rfRF]+\s+)*/data/local/tmp/[A-Za-z0-9._/-]+\s*$""",
    )

    /** 递归提取命令或目标路径文本，兼容 pc_act 嵌套 args 与 pc_file。 */
    fun extractCommandText(toolName: String, args: JSONObject?): String {
        if (args == null) return ""
        val parts = mutableListOf<String>()

        fun collectFrom(obj: JSONObject) {
            for (key in listOf("cmd", "command", "script", "shell_cmd", "raw")) {
                val v = obj.optString(key).trim()
                if (v.isNotEmpty()) parts.add(v)
            }
            for (key in listOf("path", "file", "target", "dest")) {
                val v = obj.optString(key).trim()
                if (v.isNotEmpty()) parts.add(v)
            }
            for (nestedKey in listOf("args", "params", "payload")) {
                val child = obj.optJSONObject(nestedKey)
                if (child != null) collectFrom(child)
            }
        }

        collectFrom(args)
        if (toolName == "pc_file" && args.optString("op").equals("write", ignoreCase = true)) {
            val p = args.optString("path").trim()
            if (p.isNotEmpty()) parts.add("write_file $p")
        }
        return parts.distinct().joinToString("\n")
    }

    /** 面向工具调用的统一安全评估入口。 */
    fun evaluate(toolName: String, args: JSONObject?): Verdict {
        if (args == null) return SAFE_VERDICT

        if (toolName in setOf("pc_glob", "pc_grep", "pc_read")) {
            return SAFE_VERDICT
        }
        if (toolName == "pc_edit") {
            val path = args.optString("path").trim()
            if (path.isNotEmpty() && hitsProtectedPath(foldPathForCheck(path))) {
                return Verdict(
                    Severity.REQUIRE_CONFIRM,
                    "PROTECTED_PATH_PC_EDIT",
                    "禁止通过电脑端编辑受保护路径：$path",
                )
            }
            return SAFE_VERDICT
        }
        if (toolName == "pc_patch") {
            val root = args.optString("root").ifBlank { args.optString("path") }.trim()
            if (root.isNotEmpty() && hitsProtectedPath(foldPathForCheck(root))) {
                return Verdict(
                    Severity.REQUIRE_CONFIRM,
                    "PROTECTED_PATH_PC_PATCH",
                    "禁止通过电脑端补丁写入受保护路径：$root",
                )
            }
            val patchText = args.optString("patch").ifBlank { args.optString("patch_text") }
            for (target in extractPatchTargetPaths(patchText, root)) {
                if (hitsProtectedPath(foldPathForCheck(target))) {
                    return Verdict(
                        Severity.REQUIRE_CONFIRM,
                        "PROTECTED_PATH_PC_PATCH",
                        "禁止通过电脑端补丁写入受保护路径：$target",
                    )
                }
            }
            return SAFE_VERDICT
        }

        // pc_act 只读子动作快速放行
        if (toolName == "pc_act") {
            val action = args.optString("action").trim().lowercase()
            if (action in setOf("bg_status", "bg_wait", "log", "ls", "glob", "read_text", "read_many", "grep", "outline", "which", "shot", "pty_list", "pty_read")) {
                return SAFE_VERDICT
            }
            if (action == "git") {
                val nested = args.optJSONObject("args") ?: args
                val gitAction = nested.optString("git_action").ifBlank { nested.optString("sub_action") }
                    .trim().lowercase().ifEmpty { "status" }
                if (gitAction in setOf("status", "diff", "log", "checkpoint_diff")) {
                    return SAFE_VERDICT
                }
                if (gitAction in setOf("rollback", "restore")) {
                    val cwd = nested.optString("cwd").trim()
                    if (cwd.isNotEmpty() && hitsProtectedPath(foldPathForCheck(cwd))) {
                        return Verdict(
                            Severity.REQUIRE_CONFIRM,
                            "PROTECTED_PATH_PC_ACT_GIT",
                            "禁止通过电脑端 git 回滚受保护路径：$cwd",
                        )
                    }
                    val pathsArr = nested.optJSONArray("paths")
                    if (pathsArr != null) {
                        for (i in 0 until pathsArr.length()) {
                            val rel = pathsArr.optString(i).trim()
                            if (rel.isEmpty()) continue
                            val combined = if (isAbsoluteLikePath(rel) || cwd.isEmpty()) rel else "$cwd/$rel"
                            if (hitsProtectedPath(foldPathForCheck(rel)) || hitsProtectedPath(foldPathForCheck(combined))) {
                                return Verdict(
                                    Severity.REQUIRE_CONFIRM,
                                    "PROTECTED_PATH_PC_ACT_GIT",
                                    "禁止通过电脑端 git 回滚受保护路径：$rel",
                                )
                            }
                        }
                    }
                }
                return SAFE_VERDICT
            }
            // 写类子动作直接检查目标路径是否落在受保护路径
            if (action in setOf("write_text", "edit_text", "apply_patch", "put")) {
                val nested = args.optJSONObject("args") ?: args
                val root = nested.optString("root").ifBlank { nested.optString("path") }.trim()
                if (root.isNotEmpty() && hitsProtectedPath(foldPathForCheck(root))) {
                    return Verdict(
                        Severity.REQUIRE_CONFIRM,
                        "PROTECTED_PATH_PC_ACT",
                        "禁止通过电脑端写入受保护路径：$root",
                    )
                }
                if (action == "apply_patch") {
                    val patchText = nested.optString("patch").ifBlank { nested.optString("patch_text") }
                    for (target in extractPatchTargetPaths(patchText, root)) {
                        if (hitsProtectedPath(foldPathForCheck(target))) {
                            return Verdict(
                                Severity.REQUIRE_CONFIRM,
                                "PROTECTED_PATH_PC_ACT_PATCH",
                                "禁止通过电脑端补丁写入受保护路径：$target",
                            )
                        }
                    }
                }
            }
        }

        // 文件直写类工具检查受保护路径
        if (toolName in setOf("write_file", "edit_file", "pc_file")) {
            val op = args.optString("op", "write").lowercase()
            if (op != "read") {
                val path = args.optString("path").trim()
                val normPath = normalizeForPathMatch(path)
                if (hitsProtectedPath(normPath)) {
                    return Verdict(
                        Severity.REQUIRE_CONFIRM,
                        "PROTECTED_PATH_FILE_TOOL",
                        "禁止直接通过文件工具修改受保护路径：$path",
                    )
                }
            }
            return SAFE_VERDICT
        }

        val cmd = extractCommandText(toolName, args)
        if (cmd.isBlank()) return SAFE_VERDICT
        return evaluateCommand(cmd)
    }

    /** 面向原始命令串的核心语义评估。 */
    fun evaluateCommand(rawCommand: String): Verdict {
        val raw = rawCommand.trim()
        if (raw.isEmpty()) return SAFE_VERDICT
        val norm = normalizeForPathMatch(raw)

        // 1. 明确落在 /data/local/tmp/ 的静态安全清理直接放行
        if (SAFE_TMP_ONLY_RM.matches(raw) && !raw.contains("..") && !raw.contains("$") && !raw.contains("`")) {
            return SAFE_VERDICT
        }

        // 2. 系统重置 / 擦除 API 独立红线（不依赖路径）
        for (pat in SYSTEM_RESET_PATTERNS) {
            if (pat.containsMatchIn(raw) || pat.containsMatchIn(norm)) {
                return Verdict(
                    Severity.HARD_BLOCK,
                    "SYSTEM_RESET_OR_BRICK_API",
                    "命中系统重置/擦除/块设备高危红线：${pat.pattern}",
                )
            }
        }

        // 3. 编码混淆与动态执行管道
        for (pat in OBFUSCATED_EXEC_PATTERNS) {
            if (pat.containsMatchIn(raw)) {
                return Verdict(
                    Severity.REQUIRE_CONFIRM,
                    "OBFUSCATED_EXECUTION",
                    "检测到编码或动态执行管道，需人工确认",
                )
            }
        }

        for (pat in WINDOWS_DANGEROUS_PATTERNS) {
            if (pat.containsMatchIn(raw) || pat.containsMatchIn(norm)) {
                return Verdict(
                    Severity.REQUIRE_CONFIRM,
                    "WINDOWS_DANGEROUS_OPERATION",
                    "命中 Windows 高危操作，需人工确认：${pat.pattern}",
                )
            }
        }

        val hasMutateVerb =
            DESTRUCTIVE_OR_WRITE_VERB.containsMatchIn(raw) ||
                DESTRUCTIVE_OR_WRITE_VERB.containsMatchIn(norm) ||
                POWERSHELL_WRITE_VERB.containsMatchIn(raw) ||
                POWERSHELL_WRITE_VERB.containsMatchIn(norm)

        // 4. 破坏性/写入动词 + 动态变量拼接 / 命令替换 / .. 跳转
        if (hasMutateVerb && DYNAMIC_SYNTAX_PATTERN.containsMatchIn(raw)) {
            return Verdict(
                Severity.REQUIRE_CONFIRM,
                "DYNAMIC_PATH_MUTATION",
                "破坏性或写入命令包含变量、命令替换或路径跳转，需人工确认",
            )
        }

        // 5. 共享存储顶级通配符删除（高危）与单文件删除/截断/覆写（确认）
        if (SHARED_STORAGE_WILDCARD.containsMatchIn(norm) && hasMutateVerb) {
            return Verdict(
                Severity.HARD_BLOCK,
                "SHARED_STORAGE_WILDCARD_DELETE",
                "禁止对共享存储根目录执行通配符删除或覆写",
            )
        }
        if (SHARED_STORAGE_PREFIX.containsMatchIn(norm) && SHARED_STORAGE_MUTATE_VERB.containsMatchIn(norm)) {
            return Verdict(
                Severity.REQUIRE_CONFIRM,
                "SHARED_STORAGE_FILE_DELETE",
                "删除或覆写共享存储用户文件需人工确认",
            )
        }

        // 6. 受保护系统路径 + 全量写入/变更/权限动词
        if (hasMutateVerb && hitsProtectedPath(norm)) {
            return Verdict(
                Severity.REQUIRE_CONFIRM,
                "PROTECTED_PATH_MUTATION",
                "对受保护系统路径执行写入、删除或权限修改需人工确认",
            )
        }

        return SAFE_VERDICT
    }

    private fun isAbsoluteLikePath(raw: String): Boolean {
        val s = raw.trim()
        return s.startsWith("/") || s.startsWith("\\") ||
            (s.length >= 2 && s[0].isLetter() && s[1] == ':')
    }

    private fun foldPathForCheck(input: String): String {
        val normalized = normalizeForPathMatch(input).replace('\\', '/')
        val drivePrefix = if (normalized.length >= 2 && normalized[0].isLetter() && normalized[1] == ':') {
            normalized.substring(0, 2)
        } else {
            ""
        }
        val body = if (drivePrefix.isNotEmpty()) normalized.substring(2) else normalized
        val isAbs = body.startsWith("/")
        val segments = ArrayList<String>()
        for (seg in body.split('/')) {
            when {
                seg.isEmpty() || seg == "." -> Unit
                seg == ".." -> {
                    if (segments.isNotEmpty() && segments.last() != "..") {
                        segments.removeAt(segments.lastIndex)
                    } else if (!isAbs) {
                        segments.add("..")
                    }
                }
                else -> segments.add(seg)
            }
        }
        val joined = segments.joinToString("/")
        return when {
            drivePrefix.isNotEmpty() -> "$drivePrefix/$joined"
            isAbs -> "/$joined"
            else -> joined
        }
    }

    private fun extractPatchTargetPaths(patchText: String, root: String): List<String> {
        if (patchText.isBlank()) return emptyList()
        val found = ArrayList<String>()
        val codexPrefixes = listOf(
            "*** Add File: ",
            "*** Update File: ",
            "*** Delete File: ",
            "*** Move to: ",
        )
        for (rawLine in patchText.replace("\r\n", "\n").lineSequence()) {
            val line = rawLine.trimEnd()
            var candidate: String? = null
            for (prefix in codexPrefixes) {
                if (line.startsWith(prefix)) {
                    candidate = line.substring(prefix.length).trim()
                    break
                }
            }
            if (candidate == null && (line.startsWith("--- ") || line.startsWith("+++ "))) {
                val target = line.substring(4).trim().substringBefore('\t')
                if (target != "/dev/null") {
                    candidate = if (target.startsWith("a/") || target.startsWith("b/")) {
                        target.substring(2)
                    } else {
                        target
                    }
                }
            }
            val clean = candidate?.trim().orEmpty()
            if (clean.isEmpty()) continue
            found.add(clean)
            if (!isAbsoluteLikePath(clean) && root.isNotBlank()) {
                found.add("$root/$clean")
            }
        }
        return found
    }

    private fun normalizeForPathMatch(input: String): String {
        var s = input
            .replace("\"", "")
            .replace("'", "")
            .replace("\\/", "/")
            .replace("/./", "/")
        while (s.contains("//")) {
            s = s.replace("//", "/")
        }
        return s.lowercase()
    }

    private fun hitsProtectedPath(normalizedLower: String): Boolean {
        if (
            normalizedLower.contains("start menu\\programs\\startup") ||
            normalizedLower.contains("start menu/programs/startup")
        ) {
            return true
        }
        return PROTECTED_PATH_PREFIXES.any { prefix ->
            val idx = normalizedLower.indexOf(prefix)
            if (idx < 0) return@any false
            val end = idx + prefix.length
            end == normalizedLower.length || normalizedLower[end] in charArrayOf('/', '\\', ' ', '\t', ';', '|', '&', '*')
        }
    }
}
