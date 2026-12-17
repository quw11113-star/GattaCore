package io.gatta.core.agent.privilege.vulndb

import android.content.Context
import io.gatta.core.agent.device.BoundedRootCommandExecutor
import io.gatta.core.agent.privilege.escalation.EscalationLedger
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject

/**
 * 单条漏洞的「尝试会话」。
 *
 * 为什么要会话而不是一次工具调用打天下：真实的提权尝试是有阶段的——
 * 先核对受影响条件，再只读探测前置（内核版本、kptr_restrict、SELinux、su 在不在），
 * 再按材料做最小验证，最后决定登记还是收手。中间任何一步都会改变后面的判断。
 * 会话把这条线串起来：模型每次只推进一步，状态留在盘上，换一轮对话也不丢。
 *
 * 三条边界：
 * - `probe` 只跑固定命令表，模型给不了自由文本，避免它把「探测」写成「利用」；
 * - `exec` 拒绝写入块设备——那要走 persist_write_partition，那里有备份与回读校验；
 * - `finish(success)` 才允许把条目标成 confirmed_working，一次 exit 0 不算成功。
 */
internal class VulnAttemptRunner(
    private val context: Context,
    private val exec: (String, Long, Int) -> BoundedRootCommandExecutor.Result,
) {

    companion object {
        const val START = "vuln_attempt_start"
        const val PROBE = "vuln_attempt_probe"
        const val EXEC = "vuln_attempt_exec"
        const val FINISH = "vuln_attempt_finish"
        const val STATUS = "vuln_attempt_status"
        const val LIST = "vuln_attempt_list"
        const val ABORT = "vuln_attempt_abort"

        val names: Set<String> = setOf(START, PROBE, EXEC, FINISH, STATUS, LIST, ABORT)

        private const val DIR = "vulndb"
        private const val FILE = "attempts.json"
        private const val MAX_SESSIONS = 20
        private const val MAX_PROBES = 24
        private const val MAX_COMMANDS = 40
        private const val MAX_COMMAND_LENGTH = 2_000

        /** 只读探测表。key 给模型选，命令由这里定，不接受模型拼装。 */
        private val PROBES: List<Triple<String, String, String>> = listOf(
            Triple("identity", "id", "当前身份与 SELinux 上下文"),
            Triple("selinux", "getenforce", "SELinux 模式"),
            Triple("kernel", "cat /proc/version 2>/dev/null", "内核版本与编译信息"),
            Triple("patch", "getprop ro.build.version.security_patch", "安全补丁级别"),
            Triple("boot_chain", "getprop ro.boot.verifiedbootstate; getprop ro.boot.flash.locked", "启动链校验状态"),
            Triple("kptr", "cat /proc/sys/kernel/kptr_restrict 2>/dev/null", "内核指针是否对用户态可见"),
            Triple("dmesg", "cat /proc/sys/kernel/dmesg_restrict 2>/dev/null", "dmesg 是否受限"),
            Triple("aslr", "cat /proc/sys/kernel/randomize_va_space 2>/dev/null", "地址随机化强度"),
            Triple("perf", "cat /proc/sys/kernel/perf_event_paranoid 2>/dev/null", "perf 事件限制"),
            Triple("kallsyms", "grep -c ' T ' /proc/kallsyms 2>/dev/null || echo 0", "内核符号表可读行数"),
            Triple("modules", "wc -l < /proc/modules 2>/dev/null || echo 0", "已加载内核模块数"),
            Triple("su", "command -v su || echo none", "su 二进制是否存在"),
            Triple("byname", "ls /dev/block/by-name 2>/dev/null | wc -l", "by-name 分区是否可枚举"),
            Triple("tmp", "ls -ld /data/local/tmp 2>/dev/null", "可写暂存目录"),
            Triple("userns", "cat /proc/sys/kernel/unprivileged_userns_clone 2>/dev/null || echo unknown", "非特权 user namespace"),
            Triple("mount", "mount | grep -c ' /system ' || echo 0", "system 分区挂载方式"),
        )
    }

    fun execute(name: String, args: JSONObject): String = when (name) {
        START -> start(args)
        PROBE -> probe(args)
        EXEC -> exec(args)
        FINISH -> finish(args)
        STATUS -> status(args)
        LIST -> list(args)
        ABORT -> abort(args)
        else -> error("UNKNOWN_TOOL", "VulnAttemptRunner 不认识 $name")
    }

    /** 界面用的会话摘要；详细内容仍由 vuln_attempt_status 给模型看。 */
    data class AttemptSummary(
        val id: String,
        val vulnId: String,
        val title: String,
        val status: String,
        val updatedAt: Long,
        val probeCount: Int,
        val commandCount: Int,
        val escalationId: String?,
    )

    fun summaries(limit: Int = 5): List<AttemptSummary> =
        load().sortedByDescending { it.updatedAt }.take(limit).map {
            AttemptSummary(
                id = it.id,
                vulnId = it.vulnId,
                title = it.title,
                status = it.status,
                updatedAt = it.updatedAt,
                probeCount = it.probes.size,
                commandCount = it.commands.size,
                escalationId = it.escalationId,
            )
        }

    // ── 开会话 ────────────────────────────────────────────────

    private fun start(args: JSONObject): String {
        val vulnId = args.optString("vuln_id").trim()
        if (vulnId.isEmpty()) return error("INVALID_ARGUMENT", "vuln_id 必填")
        val entry = VulnDb.all(context).firstOrNull { it.id == vulnId }
            ?: return error("NOT_FOUND", "漏洞库里没有 $vulnId；先用 vulndb_list 查一次")

        val store = load()
        if (store.size >= MAX_SESSIONS) {
            val pruned = store.sortedBy { it.updatedAt }.drop(store.size - MAX_SESSIONS + 1)
            save(pruned)
        }
        val sessionId = newId((store.map { it.id }).toSet())
        val now = System.currentTimeMillis()
        val session = Session(
            id = sessionId,
            vulnId = entry.id,
            title = entry.title,
            status = "planned",
            createdAt = now,
            updatedAt = now,
            plan = planFor(entry),
            probes = emptyList(),
            commands = emptyList(),
            outcome = optionalString(args, "notes"),
            escalationId = null,
        )
        save((load() + session).takeLast(MAX_SESSIONS))
        return JSONObject()
            .put("ok", true)
            .put("session_id", sessionId)
            .put("vuln_id", entry.id)
            .put("title", entry.title)
            .put("severity", entry.severity)
            .put("confirmed_working", entry.confirmedWorking)
            .put("prerequisites", entry.prerequisites)
            .put("exploit_hint", entry.exploitHint)
            .put("plan", JSONArray(session.plan))
            .put(
                "next",
                "先 vuln_attempt_probe 只读探测前置；确认成立再 vuln_attempt_exec 逐步验证，" +
                    "拿到 uid=0 后 vuln_attempt_finish(success=true) 并在 escalation_begin 登记通道。",
            )
            .toString()
    }

    private fun planFor(entry: VulnDb.VulnEntry): List<String> = buildList {
        add("核对受影响条件：" + entry.prerequisites.ifBlank { "（该条目未写前提，先确认机型号与补丁级别）" })
        add("准备利用材料：" + entry.exploitHint.ifBlank { "（无公开材料，需要自己找触发面）" })
        add("只读探测：内核版本、kptr/dmesg 限制、SELinux、su 是否存在、by-name 是否可枚举")
        add("最小验证：按材料跑一次，每条命令记录退出码与输出，不做破坏性写入")
        add("拿到 uid=0 后 escalation_begin 登记来源与 rearm/cleanup，再 escalation_verify 实测")
        add("走不通就 vuln_attempt_finish(success=false) 写清断在哪一步，别把「跑过了」当「成功了」")
    }

    // ── 探测 ──────────────────────────────────────────────────

    private fun probe(args: JSONObject): String {
        val sessionId = args.optString("session_id").trim()
        val store = load()
        val session = store.firstOrNull { it.id == sessionId }
            ?: return error("NOT_FOUND", "没有这个尝试会话：$sessionId")
        if (session.status == "aborted") return error("SESSION_CLOSED", "会话已中止")

        val wanted = args.optJSONArray("checks")
        val selected = if (wanted == null || wanted.length() == 0) {
            PROBES
        } else {
            val names = (0 until wanted.length()).mapNotNull {
                wanted.optString(it).trim().takeIf { s -> s.isNotBlank() }
            }
            val known = PROBES.filter { it.first in names }
            if (known.isEmpty()) {
                return error("INVALID_ARGUMENT", "checks 里没有可用的探测项；可选：" +
                    PROBES.joinToString("/") { it.first })
            }
            known
        }

        val results = JSONArray()
        val records = session.probes.toMutableList()
        selected.forEach { (key, command, hint) ->
            val run = exec(command, 15_000L, 4 * 1024)
            val output = run.stdout.trim().take(300)
            records += ProbeRecord(key, run.ok, run.exitCode, output, hint)
            results.put(
                JSONObject()
                    .put("check", key)
                    .put("ok", run.ok)
                    .put("exit_code", run.exitCode)
                    .put("output", output)
                    .put("meaning", hint),
            )
        }
        val next = session.copy(
            status = if (session.status == "planned") "probing" else session.status,
            updatedAt = System.currentTimeMillis(),
            probes = records.takeLast(MAX_PROBES),
        )
        save(store.map { if (it.id == sessionId) next else it })
        return JSONObject()
            .put("ok", true)
            .put("session_id", sessionId)
            .put("status", next.status)
            .put("probes", results)
            .put("probed_total", next.probes.size)
            .toString()
    }

    // ── 执行 ──────────────────────────────────────────────────

    private fun exec(args: JSONObject): String {
        val sessionId = args.optString("session_id").trim()
        val command = args.optString("command").trim()
        if (command.isEmpty()) return error("INVALID_ARGUMENT", "command 必填")
        if (command.length > MAX_COMMAND_LENGTH) {
            return error("INVALID_ARGUMENT", "command 不超过 $MAX_COMMAND_LENGTH 字符；长脚本先写成文件再 source")
        }
        if (command.contains('\u0000')) return error("INVALID_ARGUMENT", "command 含控制字符")
        if (command.contains("of=/dev/block") || command.contains("> /dev/block") ||
            command.contains(">/dev/block")
        ) {
            return error(
                "BLOCK_WRITE_REFUSED",
                "尝试会话不允许写块设备。分区写入走 persist_write_partition（带备份、容量校验与回读比对）。",
            )
        }

        val store = load()
        val session = store.firstOrNull { it.id == sessionId }
            ?: return error("NOT_FOUND", "没有这个尝试会话：$sessionId")
        if (session.status == "aborted") return error("SESSION_CLOSED", "会话已中止")
        if (session.commands.size >= MAX_COMMANDS) {
            return error("SESSION_FULL", "该会话已记录 $MAX_COMMANDS 条命令；先 finish 或新开一个会话")
        }

        val timeout = args.optInt("timeout_ms", 30_000).coerceIn(1_000, 180_000)
        val run = exec(command, timeout.toLong(), 16 * 1024)
        val record = CommandRecord(
            command = command,
            ok = run.ok,
            exitCode = run.exitCode,
            stdout = run.stdout.trim().take(600),
            at = System.currentTimeMillis(),
        )
        val next = session.copy(
            status = if (session.status == "planned" || session.status == "probing") "testing" else session.status,
            updatedAt = System.currentTimeMillis(),
            commands = (session.commands + record).takeLast(MAX_COMMANDS),
        )
        save(store.map { if (it.id == sessionId) next else it })
        return JSONObject()
            .put("ok", run.ok)
            .put("session_id", sessionId)
            .put("status", next.status)
            .put("exit_code", run.exitCode)
            .put("stdout", run.stdout.take(2_000))
            .put("stderr", run.stderr.take(1_000))
            .put("timed_out", run.errorCode.contains("TIMEOUT", ignoreCase = true))
            .put("commands_recorded", next.commands.size)
            .apply { if (!run.ok) put("error_code", run.errorCode) }
            .toString()
    }

    // ── 收尾 ──────────────────────────────────────────────────

    private fun finish(args: JSONObject): String {
        val sessionId = args.optString("session_id").trim()
        val store = load()
        val session = store.firstOrNull { it.id == sessionId }
            ?: return error("NOT_FOUND", "没有这个尝试会话：$sessionId")
        val success = args.optBoolean("success", false)
        val outcome = optionalString(args, "outcome")
        if (!success && outcome == null) {
            return error("INVALID_ARGUMENT", "失败收尾必须写 outcome：断在哪一步，看到什么现象")
        }

        var escalationId: String? = null
        var escalationNote: String? = null
        if (success) {
            val entry = VulnDb.all(context).firstOrNull { it.id == session.vulnId }
            if (entry != null) {
                val notes = buildString {
                    val base = entry.notes?.trim()
                    if (!base.isNullOrBlank()) append(base).append('\n')
                    append("本机验证：")
                    append(outcome ?: "尝试会话 $sessionId 成功")
                }
                runCatching {
                    VulnDb.writeManual(
                        context,
                        entry.copy(confirmedWorking = true, notes = notes, source = "manual"),
                    )
                }
            }
            if (args.optBoolean("register_escalation", true)) {
                val beginArgs = JSONObject()
                    .put("source", args.optString("source", "vuln_exploit"))
                    .put("tier", args.optString("tier", "root_temp"))
                    .put("vuln_id", session.vulnId)
                    .put("health_command", args.optString("health_command", "id -u"))
                    .put("notes", outcome ?: "来自尝试会话 $sessionId")
                args.optString("rearm_command").takeIf { it.isNotBlank() }?.let { beginArgs.put("rearm_command", it) }
                args.optJSONArray("cleanup_commands")?.let { beginArgs.put("cleanup_commands", it) }
                val begun = JSONObject(EscalationLedger.begin(context, beginArgs))
                if (begun.optBoolean("ok")) {
                    escalationId = begun.optString("channel_id")
                } else {
                    escalationNote = begun.optString("message").ifBlank { begun.optString("code") }
                }
            }
        }

        val next = session.copy(
            status = when {
                success -> "succeeded"
                else -> "failed"
            },
            updatedAt = System.currentTimeMillis(),
            outcome = outcome ?: session.outcome,
            escalationId = escalationId ?: session.escalationId,
        )
        save(load().map { if (it.id == sessionId) next else it })
        return JSONObject()
            .put("ok", true)
            .put("session_id", sessionId)
            .put("status", next.status)
            .put("entry_marked_confirmed", success)
            .put("escalation_channel_id", escalationId ?: JSONObject.NULL)
            .apply {
                if (escalationNote != null) put("escalation_warning", escalationNote)
                if (success && escalationId != null) {
                    put("next", "跑 escalation_verify 实测 uid；没校验的通道不参与档位合成")
                }
                if (!success) put("hint", "条目保留在库里；把这次失败的现象写进 vulndb_upsert 的 notes，下次少走一遍")
            }
            .toString()
    }

    // ── 查询 ──────────────────────────────────────────────────

    private fun status(args: JSONObject): String {
        val sessionId = args.optString("session_id").trim()
        val session = load().firstOrNull { it.id == sessionId }
            ?: return error("NOT_FOUND", "没有这个尝试会话：$sessionId")
        return JSONObject()
            .put("ok", true)
            .put("session", encode(session, detailed = true))
            .toString()
    }

    private fun list(args: JSONObject): String {
        val limit = args.optInt("limit", 10).coerceIn(1, MAX_SESSIONS)
        val sessions = load().sortedByDescending { it.updatedAt }.take(limit)
        return JSONObject()
            .put("ok", true)
            .put("count", sessions.size)
            .put("sessions", JSONArray().also { array -> sessions.forEach { array.put(encode(it, detailed = false)) } })
            .toString()
    }

    private fun abort(args: JSONObject): String {
        val sessionId = args.optString("session_id").trim()
        val store = load()
        val session = store.firstOrNull { it.id == sessionId }
            ?: return error("NOT_FOUND", "没有这个尝试会话：$sessionId")
        val next = session.copy(
            status = "aborted",
            updatedAt = System.currentTimeMillis(),
            outcome = optionalString(args, "reason") ?: session.outcome,
        )
        save(store.map { if (it.id == sessionId) next else it })
        return JSONObject().put("ok", true).put("session_id", sessionId).put("status", next.status).toString()
    }

    // ── 存取 ──────────────────────────────────────────────────

    private data class ProbeRecord(
        val check: String,
        val ok: Boolean,
        val exitCode: Int,
        val output: String,
        val meaning: String,
    )

    private data class CommandRecord(
        val command: String,
        val ok: Boolean,
        val exitCode: Int,
        val stdout: String,
        val at: Long,
    )

    private data class Session(
        val id: String,
        val vulnId: String,
        val title: String,
        val status: String,
        val createdAt: Long,
        val updatedAt: Long,
        val plan: List<String>,
        val probes: List<ProbeRecord>,
        val commands: List<CommandRecord>,
        val outcome: String?,
        val escalationId: String?,
    )

    private fun file(): File =
        File(context.filesDir, DIR).apply { mkdirs() }.let { File(it, FILE) }

    private fun load(): List<Session> {
        val target = file()
        if (!target.exists()) return emptyList()
        return runCatching {
            val root = JSONObject(target.readText())
            val array = root.optJSONArray("sessions") ?: JSONArray()
            (0 until array.length()).mapNotNull { index ->
                runCatching { decode(array.getJSONObject(index)) }.getOrNull()
            }
        }.getOrElse { emptyList() }
    }

    private fun save(sessions: List<Session>) {
        val array = JSONArray()
        sessions.forEach { array.put(encode(it, detailed = true)) }
        val root = JSONObject().put("version", 1).put("sessions", array)
        val target = file()
        val tmp = File(target.parentFile, target.name + ".tmp")
        tmp.writeText(root.toString(2))
        if (!tmp.renameTo(target)) {
            target.writeText(root.toString(2))
            tmp.delete()
        }
    }

    private fun encode(session: Session, detailed: Boolean): JSONObject {
        // 可选字段缺省不写，理由同 EscalationLedger.encodeChannel：
        // 文件里出现 JSON null 就会被 optString 读成字符串 "null"。
        val obj = JSONObject()
            .put("session_id", session.id)
            .put("vuln_id", session.vulnId)
            .put("title", session.title)
            .put("status", session.status)
            .put("created_at", stamp(session.createdAt))
            .put("updated_at", stamp(session.updatedAt))
            .put("created_at_epoch", session.createdAt)
            .put("updated_at_epoch", session.updatedAt)
            .put("probe_count", session.probes.size)
            .put("command_count", session.commands.size)
            .apply {
                session.outcome?.let { put("outcome", it) }
                session.escalationId?.let { put("escalation_channel_id", it) }
            }
        if (detailed) {
            obj.put("plan", JSONArray(session.plan))
                .put(
                    "probes",
                    JSONArray().also { array ->
                        session.probes.forEach { probe ->
                            array.put(
                                JSONObject()
                                    .put("check", probe.check)
                                    .put("ok", probe.ok)
                                    .put("exit_code", probe.exitCode)
                                    .put("output", probe.output)
                                    .put("meaning", probe.meaning),
                            )
                        }
                    },
                )
                .put(
                    "commands",
                    JSONArray().also { array ->
                        session.commands.forEach { record ->
                            array.put(
                                JSONObject()
                                    .put("command", record.command)
                                    .put("ok", record.ok)
                                    .put("exit_code", record.exitCode)
                                    .put("stdout", record.stdout)
                                    .put("at", stamp(record.at)),
                            )
                        }
                    },
                )
        }
        return obj
    }

    /**
     * 同 EscalationLedger.optionalString：JSON null 会让 optString 返回字面量 "null"。
     * 不处理的话，一个没有 escalation_channel_id 的会话读回来会带着 "null" 这个假 id，
     * 界面上会显示成「通道 null」。
     * [实测 2026-11-22 12:17] att-261122121707 的 escalation_channel_id 就是字符串 "null"。
     */
    private fun optionalString(obj: JSONObject, key: String): String? {
        if (!obj.has(key) || obj.isNull(key)) return null
        return obj.optString(key).trim().takeIf { it.isNotEmpty() && it != "null" }
    }

    private fun decode(obj: JSONObject): Session {
        fun probes(): List<ProbeRecord> {
            val array = obj.optJSONArray("probes") ?: return emptyList()
            return (0 until array.length()).mapNotNull { index ->
                val item = array.optJSONObject(index) ?: return@mapNotNull null
                ProbeRecord(
                    check = item.optString("check"),
                    ok = item.optBoolean("ok", false),
                    exitCode = item.optInt("exit_code", -1),
                    output = item.optString("output"),
                    meaning = item.optString("meaning"),
                )
            }
        }

        fun commands(): List<CommandRecord> {
            val array = obj.optJSONArray("commands") ?: return emptyList()
            return (0 until array.length()).mapNotNull { index ->
                val item = array.optJSONObject(index) ?: return@mapNotNull null
                CommandRecord(
                    command = item.optString("command"),
                    ok = item.optBoolean("ok", false),
                    exitCode = item.optInt("exit_code", -1),
                    stdout = item.optString("stdout"),
                    at = item.optLong("at", 0L),
                )
            }
        }

        val planArray = obj.optJSONArray("plan") ?: JSONArray()
        return Session(
            id = obj.getString("session_id"),
            vulnId = obj.optString("vuln_id"),
            title = obj.optString("title"),
            status = obj.optString("status", "planned"),
            createdAt = obj.optLong("created_at_epoch", 0L),
            updatedAt = obj.optLong("updated_at_epoch", 0L),
            plan = (0 until planArray.length()).mapNotNull { planArray.optString(it).takeIf { s -> s.isNotBlank() } },
            probes = probes(),
            commands = commands(),
            outcome = optionalString(obj, "outcome"),
            escalationId = optionalString(obj, "escalation_channel_id"),
        )
    }

    private fun newId(existing: Set<String>): String {
        val stamp = SimpleDateFormat("yyMMddHHmmss", Locale.US).format(Date())
        var candidate = "att-$stamp"
        var salt = 0
        while (candidate in existing) {
            salt++
            candidate = "att-$stamp-$salt"
        }
        return candidate
    }

    private fun stamp(millis: Long): String =
        SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date(millis))

    private fun error(code: String, message: String): String = JSONObject()
        .put("ok", false)
        .put("code", code)
        .put("message", message)
        .toString()
}
