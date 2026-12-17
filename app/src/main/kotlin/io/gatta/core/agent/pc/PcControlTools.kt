package io.gatta.core.agent.pc

import android.content.Context
import io.gatta.core.data.model.PcControlSettings
import io.gatta.core.data.repository.PcControlRepository
import org.json.JSONArray
import org.json.JSONObject

/**
 * 电脑端控制工具集 v1.00。
 */
internal object PcControlTools {

    const val PING = "pc_ping"
    const val ACT = "pc_act"
    const val FILE = "pc_file"

    private val NAMES = setOf(PING, ACT, FILE)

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
                    "bg_wait（阻塞等待任务结束，args.job_id/timeout_sec/tail_lines，进程退出立即唤醒，最长 55 秒）、" +
                    "log（读后台任务日志尾部，args.job_id/tail_lines；带 byte_offset 时增量读取，返回 content/next_offset/eof）、" +
                    "kill（结束进程或任务，args.job_id/pid/name）、" +
                    "ls（列目录，args.path/pattern/limit）、" +
                    "read_text（读文本，返回带行号内容与 revision，args.path/start_line/max_lines/max_chars）、" +
                    "write_text（写文本，args.path/text/text_b64/append/crlf）、" +
                    "edit_text（精确片段替换，args.path/old_text/new_text/replace_all/expected_revision）、" +
                    "apply_patch（标准 Unified Diff 批量修改，args.patch/root/expected_revisions）、" +
                    "grep（搜索文件内容，ripgrep 优先，args.path/pattern/glob/regex/max_matches）、" +
                    "run_python（跑脚本，args.file/args[]/cwd）、" +
                    "which（查命令位置，args.names[]）、" +
                    "window（窗口管理，args.window_action=list|focus|minimize|maximize|close，args.title/hwnd）、" +
                    "clipboard（剪贴板，args.clipboard_action=get|set，args.text）、" +
                    "shot（截屏，返回 PNG base64）、" +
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
        )
    }

    private fun tool(name: String, description: String, properties: JSONObject): JSONObject =
        JSONObject()
            .put("type", "function")
            .put(
                "function",
                JSONObject()
                    .put("name", name)
                    .put("description", description)
                    .put(
                        "parameters",
                        JSONObject().put("type", "object").put("properties", properties),
                    ),
            )

    suspend fun execute(context: Context, name: String, args: JSONObject): String {
        val settings = PcControlRepository.settings()
        return when (name) {
            PING -> pingResult(settings)
            ACT -> actResult(settings, args)
            FILE -> fileResult(settings, args)
            else -> errorJson("PC_UNKNOWN_TOOL", "未知的电脑端工具：$name")
        }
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
                )
            }
            "log" -> PcControlClient.logOf(
                settings,
                jobId = inner.optString("job_id").trim(),
                tail = inner.optInt("tail_lines", 120),
                byteOffset = if (inner.has("byte_offset") && !inner.isNull("byte_offset")) inner.optInt("byte_offset") else null,
            )
            "kill" -> PcControlClient.kill(
                settings,
                pid = if (inner.has("pid")) inner.optInt("pid") else null,
                name = inner.optString("name").trim(),
                jobId = inner.optString("job_id").trim(),
            )
            "shot" -> PcControlClient.shot(settings)
            "keys" -> PcControlClient.keys(
                settings,
                text = inner.optString("text"),
                keysJson = inner.optJSONArray("keys")?.toString(),
            )
            "mouse" -> PcControlClient.mouse(
                settings,
                action = inner.optString("mouse_action", "click"),
                x = if (inner.has("x")) inner.optInt("x") else null,
                y = if (inner.has("y")) inner.optInt("y") else null,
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
