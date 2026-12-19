package io.gatta.core.agent.mcp

import io.gatta.core.data.model.McpServerSetting

/**
 * stdio 服务器的启动规格：命令行、环境变量、工作目录、是否走 root。
 *
 * 这里只做三件纯函数的事——解析文本、生成真实执行的 shell 脚本、拼诊断用的一行命令，
 * 不碰进程，所以能单测（见 `McpLaunchSpecTest`）。
 *
 * 为什么最终交给 `sh -c` / `su -c` 而不是 `ProcessBuilder(argv)`：
 * 切目录、设环境变量、`exec` 到目标可执行文件这三件事必须发生在同一个子进程里，
 * 而 root 通道（`su -c`）只接受一个命令串，先把 argv 拼成脚本是唯一能让两条通道
 * 共用一套启动逻辑的写法。
 */
internal data class McpStdioLaunchSpec(
    val argv: List<String>,
    val environment: Map<String, String> = emptyMap(),
    val workDir: String = "",
    val asRoot: Boolean = false,
) {
    fun isEmpty(): Boolean = argv.isEmpty()

    /** UI 与错误信息展示用；不做 shell 转义，只求人能读。 */
    fun display(): String = argv.joinToString(" ")

    /**
     * 真正交给 shell 的脚本。空 argv 返回空串。
     *
     * 空 argv 必须在这里就返回空串，而不是拼出一句孤零零的 `exec`：
     * 注释与 [isEmpty] 都承诺了「调用方先判空」，实现却会产出可执行、
     * 语义却全错的脚本。单测 `emptySpecProducesEmptyScript` 就是拿这条把它抓出来的。
     */
    fun script(): String {
        if (argv.isEmpty()) return ""
        return buildString {
            if (workDir.isNotBlank()) {
                append("cd ").append(quoteForShell(workDir)).append(" && ")
            }
            environment.forEach { (key, value) ->
                if (isValidEnvironmentKey(key)) {
                    append("export ").append(key).append('=').append(quoteForShell(value)).append(" && ")
                }
            }
            append("exec")
            argv.forEach { part ->
                append(' ').append(quoteForShell(part))
            }
        }
    }

    companion object {
        val EMPTY = McpStdioLaunchSpec(emptyList())

        fun from(setting: McpServerSetting): McpStdioLaunchSpec = McpStdioLaunchSpec(
            argv = setting.stdioCommand,
            environment = setting.stdioEnv,
            workDir = setting.stdioWorkDir,
            asRoot = setting.stdioAsRoot,
        )
    }
}

/**
 * 把一行命令切成 argv。
 *
 * 只支持三种引法：单引号原文、双引号内反斜杠转义、裸反斜杠转义下一个字符。
 * 不做变量展开、不做管道与重定向——这条命令是要 exec 的，
 * 留一个 shell 语法入口等于让用户配置变成任意脚本，代价是需要时可以直接写
 * `sh -c "<脚本>"` 这种显式形式。
 */
internal fun parseMcpCommandLine(raw: String): List<String> {
    val parts = mutableListOf<String>()
    val current = StringBuilder()
    var inSingle = false
    var inDouble = false
    var tokenStarted = false
    var index = 0
    while (index < raw.length) {
        val ch = raw[index]
        when {
            inSingle -> if (ch == '\'') inSingle = false else current.append(ch)
            inDouble -> when {
                ch == '"' -> inDouble = false
                ch == '\\' && index + 1 < raw.length -> {
                    index += 1
                    current.append(raw[index])
                }
                else -> current.append(ch)
            }
            ch == '\'' -> {
                inSingle = true
                tokenStarted = true
            }
            ch == '"' -> {
                inDouble = true
                tokenStarted = true
            }
            ch == '\\' && index + 1 < raw.length -> {
                index += 1
                current.append(raw[index])
                tokenStarted = true
            }
            ch == ' ' || ch == '\t' || ch == '\n' || ch == '\r' -> {
                if (tokenStarted) {
                    parts += current.toString()
                    current.setLength(0)
                    tokenStarted = false
                }
            }
            else -> {
                current.append(ch)
                tokenStarted = true
            }
        }
        index += 1
    }
    if (tokenStarted) parts += current.toString()
    return parts
}

/**
 * 解析 `KEY=VALUE` 多行文本。空行与 `#` 开头的行忽略，
 * 键名不合法的行直接丢弃——把非法键名漏进 `export` 会让整条脚本语法错误。
 */
internal fun parseMcpEnvironment(raw: String): Map<String, String> {
    if (raw.isBlank()) return emptyMap()
    val result = linkedMapOf<String, String>()
    raw.lineSequence().forEach { line ->
        val trimmed = line.trim()
        if (trimmed.isEmpty() || trimmed.startsWith("#")) return@forEach
        val separator = trimmed.indexOf('=')
        if (separator <= 0) return@forEach
        val key = trimmed.substring(0, separator).trim()
        if (!isValidEnvironmentKey(key)) return@forEach
        result[key] = trimmed.substring(separator + 1)
    }
    return result
}

internal fun isValidEnvironmentKey(key: String): Boolean =
    key.isNotEmpty() &&
        key.first().let { it == '_' || it in 'A'..'Z' || it in 'a'..'z' } &&
        key.all { it == '_' || it in 'A'..'Z' || it in 'a'..'z' || it in '0'..'9' }

/**
 * 安全字符直接原样输出，其它一律单引号包裹并转义内部单引号。
 * 单引号串里除了 `'` 没有转义字符，所以 `'` 换成 `'\''` 就够。
 */
internal fun quoteForShell(value: String): String {
    if (value.isEmpty()) return "''"
    val safe = value.all { ch ->
        ch.isLetterOrDigit() || ch in "@%_+=:,./-"
    }
    if (safe) return value
    return "'" + value.replace("'", "'\\''") + "'"
}
