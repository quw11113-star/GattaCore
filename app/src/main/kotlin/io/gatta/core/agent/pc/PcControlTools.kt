package io.gatta.core.agent.pc

import android.content.Context
import io.gatta.core.data.model.PcControlSettings
import io.gatta.core.data.repository.PcControlRepository
import org.json.JSONArray
import org.json.JSONObject

/**
 * 电脑端控制工具集 v1.06。
 */
internal object PcControlTools {

    const val PING = "pc_ping"
    const val ACT = "pc_act"
    const val FILE = "pc_file"
    const val GLOB = "pc_glob"
    const val GREP = "pc_grep"
    const val READ = "pc_read"
    const val EDIT = "pc_edit"
    const val PATCH = "pc_patch"
    const val EXEC = "pc_exec"

    private val NAMES = setOf(PING, ACT, FILE, GLOB, GREP, READ, EDIT, PATCH, EXEC)

    fun handles(name: String): Boolean = name in NAMES

    fun appendTo(tools: JSONArray) {
        tools.put(
            tool(
                name = PING,
                description = "检查电脑端控制服务是否在线，返回主机名、系统和当前目录。" +
                    "连接电脑前先用它确认配置正确，避免拿超时当失败。" +
                    "如果返回 PC_NOT_CONFIGURED，说明还没配地址：让用户到「设置 → 电脑端控制」填写。",
                properties = JSONObject(),
            ),
        ).put(
            tool(
                name = ACT,
                description = "向电脑端发送结构化动作。action 取值：" +
                    "exec（同步执行 PowerShell 命令，args.cmd/cwd/shell=powershell|cmd）、" +
                    "exec_bg（后台启动长耗时命令，args.cmd/cwd/shell，立即返回 job_id）、" +
                    "bg_status（查任务状态，args.job_id 可空=全部任务，args.tail_lines）、" +
                    "bg_wait（阻塞等待任务结束，args.job_id/timeout_sec/tail_lines/byte_offset，传 byte_offset 时按游标返回纯新增输出与 next_offset/eof，最长 55 秒）、" +
                    "pty_start（启动 Windows ConPTY 交互式伪终端会话，args.cmd/cwd/cols/rows/shell=powershell|cmd|direct）、" +
                    "pty_write（向伪终端写入输入或 Ctrl+C，args.session_id/data/enter/ctrl_c）、" +
                    "pty_read（按 cursor 增量读取伪终端输出，args.session_id/cursor/wait_sec/max_chars/strip_ansi）、" +
                    "pty_resize（调整伪终端窗口大小，args.session_id/cols/rows）、" +
                    "pty_list（列出当前伪终端会话）、" +
                    "pty_kill（终止伪终端会话并清理进程树，args.session_id）、" +
                    "log（读后台任务日志尾部，args.job_id/tail_lines；带 byte_offset 时增量读取，返回 content/next_offset/eof）、" +
                    "kill（结束进程或任务，args.job_id/pid/name）、" +
                    "ls（列目录，args.path/pattern/limit）、" +
                    "glob（递归找文件，ripgrep 优先并遵循 .gitignore，按修改时间倒序，args.path/pattern/max_results/include_hidden/respect_gitignore）、" +
                    "read_text（读文本，返回带行号内容与 revision，>2MB 流式按行读取，args.path/start_line/max_lines/max_chars）、" +
                    "read_many（单次批量读多文件片段，args.items[{path,start_line,max_lines,max_chars}]/max_total_chars）、" +
                    "write_text（写文本，args.path/text/text_b64/append/crlf）、" +
                    "edit_text（精确片段替换或单文件多处原子编辑，args.path/old_text/new_text/replace_all/expected_revision 或 args.edits[{old_text,new_text,replace_all}]）、" +
                    "apply_patch（多文件原子补丁，自动识别标准 Unified Diff 与 Codex *** Begin Patch，支持增删改移与行号偏移容错，args.patch/root/expected_revisions）、" +
                    "grep（搜索文件内容，ripgrep 优先，args.path/pattern/glob/regex/max_matches/mode=content|files_with_matches|count/context_lines/ignore_case/file_type/respect_gitignore）、" +
                    "outline（轻量文件符号大纲，Python AST/其他语言正则估算，args.path/max_symbols）、" +
                    "verify（执行构建或单测命令并提取结构化错误诊断，args.cmd/cwd/shell/timeout/max_diagnostics）、" +
                    "git（Git 工程感知与安全快照，args.git_action=status|diff|log|checkpoint|checkpoint_diff|rollback，args.cwd/path/paths/stat/staged/ref/limit/checkpoint/confirm_all）、" +
                    "run_python（跑脚本，args.file/args[]/cwd）、" +
                    "which（查命令位置，args.names[]）、" +
                    "window（窗口管理，args.window_action=list|focus|minimize|maximize|close，args.title/hwnd）、" +
                    "clipboard（剪贴板，args.clipboard_action=get|set，args.text）、" +
                    "shot（截屏，默认 DPI 对齐缩放至 1600px JPEG，args.max_edge/quality/format=jpeg|png）、" +
                    "keys（键盘输入，args.text/keys[]）、" +
                    "mouse（鼠标操作，args.mouse_action=click|double_click|move|scroll，args.x/y/button/delta）。" +
                    "编译、下载、启动服务等长耗时操作请用 exec_bg 启动，再用 bg_wait 等待，必要时用 bg_status 查看进度。",
                properties = JSONObject()
                    .put("action", JSONObject().put("type", "string").put("description", "动作名，见工具说明"))
                    .put(
                        "args",
                        JSONObject()
                            .put("type", "object")
                            .put("description", "动作参数对象，不同 action 要求不同字段；无参数时传空对象"),
                    ),
            ),
        ).put(
            tool(
                name = FILE,
                description = "在电脑上读或写文本文件。op=read 返回文件内容；op=write 会覆盖写入。",
                properties = JSONObject()
                    .put("op", JSONObject().put("type", "string").put("description", "read 或 write"))
                    .put("path", JSONObject().put("type", "string").put("description", "电脑上的绝对路径"))
                    .put(
                        "content",
                        JSONObject().put("type", "string").put("description", "op=write 时要写入的文本"),
                    ),
            ),
        ).put(
            tool(
                name = GLOB,
                description = "在电脑代码库中按 glob 递归查找文件（ripgrep 优先，遵循 .gitignore，按修改时间倒序）。",
                properties = JSONObject()
                    .put("path", JSONObject().put("type", "string").put("description", "搜索根目录，默认 ."))
                    .put("pattern", JSONObject().put("type", "string").put("description", "glob 模式，如 **/*.kt 或 *.py"))
                    .put("max_results", JSONObject().put("type", "integer").put("description", "最大返回文件数，默认 200"))
                    .put("include_hidden", JSONObject().put("type", "boolean").put("description", "是否包含隐藏文件/目录"))
                    .put("respect_gitignore", JSONObject().put("type", "boolean").put("description", "是否遵循 .gitignore，默认 true")),
            ),
        ).put(
            tool(
                name = GREP,
                description = "在电脑代码库中搜索文本或正则（ripgrep 优先）。大仓探索建议先用 mode=files_with_matches。",
                properties = JSONObject()
                    .put("pattern", JSONObject().put("type", "string").put("description", "搜索关键词或正则表达式"))
                    .put("path", JSONObject().put("type", "string").put("description", "搜索路径，默认 ."))
                    .put("glob", JSONObject().put("type", "string").put("description", "文件名过滤 glob"))
                    .put("regex", JSONObject().put("type", "boolean").put("description", "是否按正则匹配"))
                    .put("max_matches", JSONObject().put("type", "integer").put("description", "最大匹配数，默认 80"))
                    .put("mode", JSONObject().put("type", "string").put("enum", JSONArray().put("content").put("files_with_matches").put("count")))
                    .put("context_lines", JSONObject().put("type", "integer").put("description", "上下文行数（0..10）"))
                    .put("ignore_case", JSONObject().put("type", "boolean").put("description", "是否忽略大小写"))
                    .put("file_type", JSONObject().put("type", "string").put("description", "语言类型过滤，如 kt/py/ts"))
                    .put("respect_gitignore", JSONObject().put("type", "boolean").put("description", "是否遵循 .gitignore")),
                required = listOf("pattern"),
            ),
        ).put(
            tool(
                name = READ,
                description = "在电脑上读取文本文件（带行号与 revision；>2MB 自动流式读取）、批量读多个文件（传 items[]）或查看文件符号大纲（outline=true）。",
                properties = JSONObject()
                    .put("path", JSONObject().put("type", "string").put("description", "目标文件路径（单文件读或大纲模式）"))
                    .put("start_line", JSONObject().put("type", "integer").put("description", "起始行号（1-based）"))
                    .put("max_lines", JSONObject().put("type", "integer").put("description", "读取最大行数，默认 200"))
                    .put("max_chars", JSONObject().put("type", "integer").put("description", "最大返回字符数"))
                    .put("outline", JSONObject().put("type", "boolean").put("description", "true 时仅返回类/函数/方法大纲与行号范围"))
                    .put("max_symbols", JSONObject().put("type", "integer").put("description", "outline=true 时的最大符号数"))
                    .put(
                        "items",
                        JSONObject().put("type", "array").put("items", JSONObject().put("type", "object"))
                            .put("description", "批量读取列表：[{path, start_line?, max_lines?, max_chars?}]"),
                    )
                    .put("max_total_chars", JSONObject().put("type", "integer").put("description", "批量读取总字符预算")),
            ),
        ).put(
            tool(
                name = EDIT,
                description = "在电脑上精确编辑单个文本文件（保留 CRLF/LF 与乐观锁 revision）。支持单处 old_text/new_text 或 edits[] 多处原子编辑。",
                properties = JSONObject()
                    .put("path", JSONObject().put("type", "string").put("description", "目标文件路径"))
                    .put("old_text", JSONObject().put("type", "string").put("description", "待替换原文"))
                    .put("new_text", JSONObject().put("type", "string").put("description", "替换后的新文本"))
                    .put("replace_all", JSONObject().put("type", "boolean").put("description", "是否替换全部匹配"))
                    .put("expected_revision", JSONObject().put("type", "string").put("description", "读取时拿到的 revision 乐观锁"))
                    .put(
                        "edits",
                        JSONObject().put("type", "array").put("items", JSONObject().put("type", "object"))
                            .put("description", "原子多处编辑列表：[{old_text, new_text, replace_all?}]"),
                    ),
                required = listOf("path"),
            ),
        ).put(
            tool(
                name = PATCH,
                description = "在电脑上应用多文件原子补丁，自动识别 Codex *** Begin Patch 与标准 Unified Diff，支持增删改移与行号偏移容错。",
                properties = JSONObject()
                    .put("patch", JSONObject().put("type", "string").put("description", "补丁正文"))
                    .put("root", JSONObject().put("type", "string").put("description", "补丁相对路径基准目录"))
                    .put("expected_revisions", JSONObject().put("type", "object").put("description", "文件 -> revision 乐观锁映射")),
                required = listOf("patch"),
            ),
        ).put(
            tool(
                name = EXEC,
                description = "在电脑上执行命令：默认同步走温热 PowerShell 池；background=true 走后台长任务立即返回 job_id；verify=true 自动提取编译/测试错误诊断。",
                properties = JSONObject()
                    .put("cmd", JSONObject().put("type", "string").put("description", "要执行的命令"))
                    .put("cwd", JSONObject().put("type", "string").put("description", "工作目录"))
                    .put("shell", JSONObject().put("type", "string").put("enum", JSONArray().put("powershell").put("cmd")))
                    .put("timeout", JSONObject().put("type", "integer").put("description", "超时秒数"))
                    .put("session_id", JSONObject().put("type", "string").put("description", "粘性 PowerShell 会话 ID"))
                    .put("background", JSONObject().put("type", "boolean").put("description", "true 时转入后台执行（exec_bg）"))
                    .put("verify", JSONObject().put("type", "boolean").put("description", "true 时提取结构化构建/单测错误诊断（verify）"))
                    .put("max_diagnostics", JSONObject().put("type", "integer").put("description", "verify=true 时的最大诊断条数")),
                required = listOf("cmd"),
            ),
        )
    }

    private fun tool(
        name: String,
        description: String,
        properties: JSONObject,
        required: List<String> = emptyList(),
    ): JSONObject =
        JSONObject()
            .put("type", "function")
            .put(
                "function",
                JSONObject()
                    .put("name", name)
                    .put("description", description)
                    .put(
                        "parameters",
                        JSONObject()
                            .put("type", "object")
                            .put("properties", properties)
                            .apply {
                                if (required.isNotEmpty()) put("required", JSONArray(required))
                            },
                    ),
            )

    suspend fun execute(context: Context, name: String, args: JSONObject): String {
        val settings = PcControlRepository.settings()
        return when (name) {
            PING -> pingResult(settings)
            ACT -> actResult(settings, args)
            FILE -> fileResult(settings, args)
            GLOB -> wrapDirect("glob", PcControlClient.act(settings, "glob", args.toString()))
            GREP -> {
                if (args.optString("pattern").isBlank()) return errorJson("PC_INVALID_ARGUMENTS", "pc_grep 需要 pattern")
                wrapDirect("grep", PcControlClient.act(settings, "grep", args.toString()))
            }
            READ -> when {
                args.optBoolean("outline", false) -> {
                    if (args.optString("path").isBlank()) return errorJson("PC_INVALID_ARGUMENTS", "outline=true 需要 path")
                    wrapDirect("outline", PcControlClient.act(settings, "outline", args.toString()))
                }
                args.optJSONArray("items") != null -> wrapDirect("read_many", PcControlClient.act(settings, "read_many", args.toString()))
                args.optString("path").isBlank() -> errorJson("PC_INVALID_ARGUMENTS", "pc_read 需要 path 或 items[]")
                else -> wrapDirect("read_text", PcControlClient.act(settings, "read_text", args.toString()))
            }
            EDIT -> {
                if (args.optString("path").isBlank()) return errorJson("PC_INVALID_ARGUMENTS", "pc_edit 需要 path")
                wrapDirect("edit_text", PcControlClient.act(settings, "edit_text", args.toString()))
            }
            PATCH -> {
                val patch = args.optString("patch").ifBlank { args.optString("patch_text") }
                if (patch.isBlank()) return errorJson("PC_INVALID_ARGUMENTS", "pc_patch 需要 patch")
                wrapDirect("apply_patch", PcControlClient.act(settings, "apply_patch", args.toString()))
            }
            EXEC -> {
                val cmd = args.optString("cmd").trim()
                if (cmd.isEmpty()) return errorJson("PC_INVALID_ARGUMENTS", "pc_exec 需要 cmd")
                when {
                    args.optBoolean("background", false) -> wrapDirect(
                        "exec_bg",
                        PcControlClient.execBg(
                            settings,
                            cmd = cmd,
                            cwd = args.optString("cwd").takeIf { it.isNotBlank() },
                            shell = args.optString("shell").takeIf { it.isNotBlank() },
                        ),
                    )
                    args.optBoolean("verify", false) -> wrapDirect("verify", PcControlClient.act(settings, "verify", args.toString()))
                    else -> wrapDirect("exec", PcControlClient.act(settings, "exec", args.toString()))
                }
            }
            else -> errorJson("PC_UNKNOWN_TOOL", "未知的电脑端工具：$name")
        }
    }

    private fun wrapDirect(action: String, result: PcControlClient.Result): String = when (result) {
        is PcControlClient.Result.Ok -> okJson(action, result.body)
        is PcControlClient.Result.Failure -> errorJson(result.code, result.message)
    }

    private suspend fun pingResult(settings: PcControlSettings): String =
        when (val r = PcControlClient.ping(settings)) {
            is PcControlClient.Result.Ok -> okJson("ping", r.body)
            is PcControlClient.Result.Failure -> errorJson(r.code, r.message)
        }

    private suspend fun actResult(settings: PcControlSettings, args: JSONObject): String {
        val action = args.optString("action").trim()
        if (action.isEmpty()) return errorJson("PC_INVALID_ARGUMENTS", "缺少 action")
        val inner = args.optJSONObject("args") ?: JSONObject()
        val direct = when (action) {
            "exec_bg" -> {
                val cmd = inner.optString("cmd").trim()
                if (cmd.isEmpty()) return errorJson("PC_INVALID_ARGUMENTS", "exec_bg 需要 args.cmd")
                PcControlClient.execBg(
                    settings,
                    cmd = cmd,
                    cwd = inner.optString("cwd").takeIf { it.isNotBlank() },
                    shell = inner.optString("shell").takeIf { it.isNotBlank() },
                )
            }
            "bg_status" -> PcControlClient.bgStatus(
                settings,
                jobId = inner.optString("job_id").trim(),
                tail = inner.optInt("tail_lines", 80),
            )
            "bg_wait" -> {
                val jobId = inner.optString("job_id").trim()
                if (jobId.isEmpty()) return errorJson("PC_INVALID_ARGUMENTS", "bg_wait 需要 args.job_id")
                PcControlClient.bgWait(
                    settings,
                    jobId = jobId,
                    timeoutSec = inner.optInt("timeout_sec", 20),
                    tail = inner.optInt("tail_lines", 100),
                    byteOffset = if (inner.has("byte_offset") && !inner.isNull("byte_offset")) inner.optInt("byte_offset") else null,
                )
            }
            "pty_start" -> PcControlClient.ptyStart(
                settings,
                cmd = inner.optString("cmd"),
                cwd = inner.optString("cwd").takeIf { it.isNotBlank() },
                cols = inner.optInt("cols", 120),
                rows = inner.optInt("rows", 36),
                shell = inner.optString("shell", "powershell").ifBlank { "powershell" },
            )
            "pty_write" -> {
                val sid = inner.optString("session_id").trim()
                if (sid.isEmpty()) return errorJson("PC_INVALID_ARGUMENTS", "pty_write 需要 args.session_id")
                PcControlClient.ptyWrite(
                    settings,
                    sessionId = sid,
                    data = inner.optString("data"),
                    enter = inner.optBoolean("enter", false),
                    ctrlC = inner.optBoolean("ctrl_c", false),
                )
            }
            "pty_read" -> {
                val sid = inner.optString("session_id").trim()
                if (sid.isEmpty()) return errorJson("PC_INVALID_ARGUMENTS", "pty_read 需要 args.session_id")
                PcControlClient.ptyRead(
                    settings,
                    sessionId = sid,
                    cursor = inner.optInt("cursor", 0),
                    waitSec = if (inner.has("wait_sec") && !inner.isNull("wait_sec")) inner.optDouble("wait_sec", 2.0) else 2.0,
                    maxChars = inner.optInt("max_chars", 16000),
                    stripAnsi = inner.optBoolean("strip_ansi", true),
                )
            }
            "pty_resize" -> {
                val sid = inner.optString("session_id").trim()
                if (sid.isEmpty()) return errorJson("PC_INVALID_ARGUMENTS", "pty_resize 需要 args.session_id")
                PcControlClient.ptyResize(
                    settings,
                    sessionId = sid,
                    cols = inner.optInt("cols", 120),
                    rows = inner.optInt("rows", 36),
                )
            }
            "pty_list" -> PcControlClient.ptyList(settings)
            "pty_kill" -> {
                val sid = inner.optString("session_id").trim()
                if (sid.isEmpty()) return errorJson("PC_INVALID_ARGUMENTS", "pty_kill 需要 args.session_id")
                PcControlClient.ptyKill(settings, sessionId = sid)
            }
            "log" -> PcControlClient.logOf(
                settings,
                jobId = inner.optString("job_id").trim(),
                tail = inner.optInt("tail_lines", 120),
                byteOffset = if (inner.has("byte_offset") && !inner.isNull("byte_offset")) inner.optInt("byte_offset") else null,
            )
            "kill" -> PcControlClient.kill(
                settings,
                pid = if (inner.has("pid") && !inner.isNull("pid")) inner.optInt("pid") else null,
                name = inner.optString("name").trim(),
                jobId = inner.optString("job_id").trim(),
            )
            "shot" -> PcControlClient.shot(
                settings,
                maxEdge = if (inner.has("max_edge") && !inner.isNull("max_edge")) inner.optInt("max_edge") else null,
                quality = if (inner.has("quality") && !inner.isNull("quality")) inner.optInt("quality") else null,
                format = inner.optString("format").takeIf { it.isNotBlank() },
            )
            "keys" -> PcControlClient.keys(
                settings,
                text = inner.optString("text"),
                keysJson = inner.optJSONArray("keys")?.toString(),
            )
            "mouse" -> PcControlClient.mouse(
                settings,
                action = inner.optString("mouse_action", "click"),
                x = if (inner.has("x") && !inner.isNull("x")) inner.optInt("x") else null,
                y = if (inner.has("y") && !inner.isNull("y")) inner.optInt("y") else null,
                button = inner.optString("button", "left"),
                delta = inner.optInt("delta", 120),
            )
            else -> PcControlClient.act(settings, action, inner.toString())
        }
        return when (direct) {
            is PcControlClient.Result.Ok -> okJson(action, direct.body)
            is PcControlClient.Result.Failure -> errorJson(direct.code, direct.message)
        }
    }

    private suspend fun fileResult(settings: PcControlSettings, args: JSONObject): String {
        val op = args.optString("op").trim().lowercase()
        val path = args.optString("path").trim()
        if (path.isEmpty()) return errorJson("PC_INVALID_ARGUMENTS", "缺少 path")
        return when (op) {
            "read" -> when (val r = PcControlClient.readFile(settings, path)) {
                is PcControlClient.Result.Ok -> okJson("read", r.body)
                is PcControlClient.Result.Failure -> errorJson(r.code, r.message)
            }
            "write" -> {
                val content = args.optString("content")
                if (content.isEmpty()) return errorJson("PC_INVALID_ARGUMENTS", "op=write 时 content 不能为空")
                when (val r = PcControlClient.writeFile(settings, path, content.toByteArray(Charsets.UTF_8))) {
                    is PcControlClient.Result.Ok -> okJson("write", r.body)
                    is PcControlClient.Result.Failure -> errorJson(r.code, r.message)
                }
            }
            else -> errorJson("PC_INVALID_ARGUMENTS", "op 只能是 read 或 write")
        }
    }

    private fun okJson(action: String, body: String): String {
        val root = JSONObject().put("ok", true).put("tool", action)
        val trimmed = body.trim()
        val parsed: Any? = when {
            trimmed.startsWith("{") && trimmed.endsWith("}") -> runCatching { JSONObject(trimmed) }.getOrNull()
            trimmed.startsWith("[") && trimmed.endsWith("]") -> runCatching { JSONArray(trimmed) }.getOrNull()
            else -> null
        }
        // 服务端已返回带 ok 的 JSONObject：把字段平铺到顶层，减少嵌套与双重转义；
        // 数组或不带 ok 的 JSON 对象 / 纯文本：统一挂到 data 字段下。
        if (parsed is JSONObject && parsed.has("ok")) {
            val keys = parsed.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                root.put(k, parsed.get(k))
            }
        } else {
            root.put("data", parsed ?: body)
        }
        return root.toString()
    }

    private fun errorJson(code: String, message: String): String = JSONObject()
        .put("ok", false)
        .put("error", code)
        .put("message", message)
        .toString()
}
