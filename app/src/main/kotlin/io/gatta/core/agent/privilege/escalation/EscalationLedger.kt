package io.gatta.core.agent.privilege.escalation

import android.content.Context
import io.gatta.core.agent.device.BoundedRootCommandExecutor
import io.gatta.core.agent.privilege.PrivilegeTier
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject

/**
 * 提权来源的种类。
 *
 * 为什么要分类而不是只记一个「有 root」：这几条路的寿命差很远。
 * Magisk 授权重启还在；Shizuku root 模式关掉 Shizuku 就没了；
 * 漏洞提权多数连重启都过不去，只能靠重新打一遍维持。
 * 管理动作（校验、续期、清理）必须按来源走不同的命令，不能混成一条。
 */
internal enum class EscalationSource(val id: String, val label: String, val defaultTier: String) {
    MAGISK("magisk", "Magisk 授权", "root_persist"),
    KERNELSU("kernelsu", "KernelSU", "root_persist"),
    APATCH("apatch", "APatch", "root_persist"),
    SHIZUKU_ROOT("shizuku_root", "Shizuku root 模式", "root_temp"),
    VULN_EXPLOIT("vuln_exploit", "漏洞提权", "root_temp"),
    SHELL_BORROW("shell_borrow", "借用 shell 身份", "shell"),
    UNKNOWN("unknown", "未标注", "root_temp"),
    ;

    companion object {
        fun fromId(raw: String): EscalationSource =
            entries.firstOrNull { it.id.equals(raw.trim(), ignoreCase = true) } ?: UNKNOWN
    }
}

/**
 * 一条受管提权通道。
 *
 * 字段全部是「管理」需要的，不是「描述」需要的：
 * lease 到期前必须再校验，否则执行层不该继续相信它；
 * rearmCommand 是掉权之后重新拉起来的唯一办法；
 * cleanupCommands 是撤权时要擦掉的痕迹——没有这一项，提权就等于不可撤销。
 */
internal data class EscalationChannel(
    val id: String,
    val source: String,
    val tier: String,
    val vulnId: String?,
    /** 实测拿到的 uid；-1 表示还没校验过。 */
    val uid: Int,
    val acquiredAt: Long,
    val verifiedAt: Long,
    /** 0 表示不过期（永久档）。 */
    val leaseTtlMillis: Long,
    val healthCommand: String,
    val rearmCommand: String?,
    val cleanupCommands: List<String>,
    /** unverified / active / expired / released / failed */
    val status: String,
    val notes: String?,
)

/**
 * 提权通道台账。
 *
 * 回答的是「提权成功之后怎么办」，这是提权本身解决不了的问题：
 *
 * 1. 拿到的权限是哪种、还剩多久、现在还算不算数——租约与健康校验；
 * 2. 掉权了怎么重新拉起——rearm 命令，漏洞提权尤其需要；
 * 3. 不想留了怎么撤干净——cleanup 命令，撤不掉就等于留下了无法回收的改动；
 * 4. 谁来抬档——只有校验通过（uid 与预期一致）的通道才参与档位合成。
 *
 * 最后一條是刻意的：台账里登记过不等于现在有权限。没校验的条目不抬档，
 * 校验失败的条目立刻降成 expired，避免「写进表里就当自己有 root」。
 */
internal object EscalationLedger {

    const val STATUS = "escalation_status"
    const val BEGIN = "escalation_begin"
    const val VERIFY = "escalation_verify"
    const val RENEW = "escalation_renew"
    const val RELEASE = "escalation_release"
    const val POLICY = "escalation_policy"

    val names: Set<String> = setOf(STATUS, BEGIN, VERIFY, RENEW, RELEASE, POLICY)

    private const val DIR = "privilege"
    private const val FILE = "escalations.json"
    private const val MAX_CHANNELS = 12
    private const val MAX_CLEANUP_COMMANDS = 6
    private const val LOAD_CACHE_MILLIS = 2_000L
    private val ID_PATTERN = Regex("[A-Za-z0-9._-]{2,64}")
    private val TIER_IDS = setOf("shell", "root_temp", "root_persist")

    data class Policy(
        val autoRenew: Boolean = true,
        val defaultLeaseMinutes: Int = 60,
        val requireVerifyBeforeUse: Boolean = true,
    )

    private data class Store(
        val channels: List<EscalationChannel>,
        val policy: Policy,
    )

    fun execute(
        context: Context,
        name: String,
        args: JSONObject,
        exec: (String, Long, Int) -> BoundedRootCommandExecutor.Result,
    ): String = when (name) {
        STATUS -> statusJson(context)
        BEGIN -> begin(context, args)
        VERIFY -> verify(context, args, exec)
        RENEW -> renew(context, args, exec)
        RELEASE -> release(context, args, exec)
        POLICY -> policy(context, args)
        else -> error("UNKNOWN_TOOL", "EscalationLedger 不认识 $name")
    }

    // ── 对外读口 ──────────────────────────────────────────────

    /** 当前还有效的最高档位；null 表示台账里没有可用通道。 */
    fun activeTier(context: Context, now: Long = System.currentTimeMillis()): PrivilegeTier? {
        val usable = load(context).channels.filter { it.isUsable(now) }
        if (usable.isEmpty()) return null
        return usable.map { PrivilegeTier.fromId(it.tier) }.maxByOrNull { it.level }
    }

    /** 供 privilege_status 与执行层使用：台账是否在抬档。 */
    fun activeSummary(context: Context): JSONObject {
        val store = load(context)
        val now = System.currentTimeMillis()
        val usable = store.channels.filter { it.isUsable(now) }
        return JSONObject()
            .put("managed_channels", usable.size)
            .put("effective_tier", usable.map { PrivilegeTier.fromId(it.tier) }.maxByOrNull { it.level }?.id ?: "none")
            .put("policy", encodePolicy(store.policy))
    }

    /** 界面用的全量通道列表；是否可用由 [isUsable] 再判一次。 */
    fun channels(context: Context): List<EscalationChannel> = load(context).channels

    /** 租约是否还没走完、状态是否 active。界面与执行层共用这一条判据。 */
    fun EscalationChannel.isUsable(now: Long = System.currentTimeMillis()): Boolean {
        if (status != "active") return false
        if (leaseTtlMillis <= 0L) return true
        return now - verifiedAt < leaseTtlMillis
    }

    private fun statusJson(context: Context): String {
        val store = load(context)
        val now = System.currentTimeMillis()
        val array = JSONArray()
        store.channels.forEach { channel ->
            val remaining = if (channel.leaseTtlMillis <= 0L) {
                -1L
            } else {
                (channel.verifiedAt + channel.leaseTtlMillis - now).coerceAtLeast(0L)
            }
            array.put(
                JSONObject()
                    .put("id", channel.id)
                    .put("source", channel.source)
                    .put("source_label", EscalationSource.fromId(channel.source).label)
                    .put("tier", channel.tier)
                    .put("tier_label", PrivilegeTier.fromId(channel.tier).label)
                    .put("vuln_id", channel.vulnId ?: JSONObject.NULL)
                    .put("uid", channel.uid)
                    .put("acquired_at", stamp(channel.acquiredAt))
                    .put("verified_at", if (channel.verifiedAt > 0L) stamp(channel.verifiedAt) else JSONObject.NULL)
                    .put("status", effectiveStatus(channel, now))
                    .put("lease_remaining_ms", remaining)
                    .put("lease_ttl_ms", channel.leaseTtlMillis)
                    .put("health_command", channel.healthCommand)
                    .put("rearm_command", channel.rearmCommand ?: JSONObject.NULL)
                    .put("cleanup_commands", JSONArray(channel.cleanupCommands))
                    .put("notes", channel.notes ?: JSONObject.NULL)
                    .put("usable", channel.isUsable(now)),
            )
        }
        return JSONObject()
            .put("ok", true)
            .put("now", stamp(now))
            .put("count", store.channels.size)
            .put("usable_count", store.channels.count { it.isUsable(now) })
            .put("effective_tier", activeTier(context)?.id ?: "none")
            .put("policy", encodePolicy(store.policy))
            .put("channels", array)
            .put(
                "next",
                "提权成功后先 escalation_begin 登记来源与 rearm/cleanup 命令，再 escalation_verify 实测 uid；" +
                    "只有 verify 通过的通道会参与档位合成。",
            )
            .toString()
    }

    // ── 登记 ──────────────────────────────────────────────────

    fun begin(context: Context, args: JSONObject): String {
        val source = EscalationSource.fromId(args.optString("source", "vuln_exploit"))
        val tierId = args.optString("tier").trim().lowercase(Locale.US).ifBlank { source.defaultTier }
        if (tierId !in TIER_IDS) {
            return error("INVALID_ARGUMENT", "tier 只能是 ${TIER_IDS.joinToString("/")}")
        }
        val vulnId = optionalString(args, "vuln_id")
        if (vulnId != null && !ID_PATTERN.matches(vulnId)) {
            return error("INVALID_ARGUMENT", "vuln_id 含不允许的字符")
        }
        val health = args.optString("health_command", "id -u").trim()
        if (health.isBlank() || health.length > 200) {
            return error("INVALID_ARGUMENT", "health_command 必须非空且不超过 200 字符")
        }
        val rearm = optionalString(args, "rearm_command")
        if (rearm != null && rearm.length > 500) {
            return error("INVALID_ARGUMENT", "rearm_command 不超过 500 字符")
        }
        val cleanupArray = args.optJSONArray("cleanup_commands") ?: JSONArray()
        val cleanup = (0 until minOf(cleanupArray.length(), MAX_CLEANUP_COMMANDS))
            .mapNotNull { cleanupArray.optString(it).trim().takeIf { s -> s.isNotEmpty() } }
            .filter { it.length <= 500 }

        val store = load(context)
        if (store.channels.size >= MAX_CHANNELS) {
            return error("LEDGER_FULL", "台账已满 $MAX_CHANNELS 条；先 escalation_release 掉不再用的通道")
        }
        val leaseMinutes = args.optInt("lease_minutes", store.policy.defaultLeaseMinutes).coerceIn(0, 24 * 60)
        val channel = EscalationChannel(
            id = newId(store.channels.map { it.id }.toSet()),
            source = source.id,
            tier = tierId,
            vulnId = vulnId,
            uid = -1,
            acquiredAt = System.currentTimeMillis(),
            verifiedAt = 0L,
            leaseTtlMillis = if (tierId == "root_persist" && leaseMinutes == 0) 0L else leaseMinutes * 60_000L,
            healthCommand = health,
            rearmCommand = rearm,
            cleanupCommands = cleanup,
            status = "unverified",
            notes = optionalString(args, "notes"),
        )
        save(context, store.copy(channels = (store.channels + channel).takeLast(MAX_CHANNELS)))
        return JSONObject()
            .put("ok", true)
            .put("channel_id", channel.id)
            .put("status", channel.status)
            .put("tier", channel.tier)
            .put("source", channel.source)
            .put("lease_ttl_ms", channel.leaseTtlMillis)
            .put(
                "next",
                "立刻跑 escalation_verify 实测 uid；未校验的通道不参与档位合成，" +
                    "此刻执行层仍然按原来的档位判断。",
            )
            .toString()
    }

    // ── 校验 / 续期 / 撤销 ────────────────────────────────────

    private fun verify(
        context: Context,
        args: JSONObject,
        exec: (String, Long, Int) -> BoundedRootCommandExecutor.Result,
    ): String {
        val id = args.optString("channel_id").trim()
        if (id.isEmpty()) return error("INVALID_ARGUMENT", "channel_id 必填")
        val store = load(context)
        val channel = store.channels.firstOrNull { it.id == id }
            ?: return error("NOT_FOUND", "台账里没有 $id")
        val command = optionalString(args, "command") ?: channel.healthCommand
        if (command.length > 200) return error("INVALID_ARGUMENT", "command 不超过 200 字符")
        val expected = args.optInt("expected_uid", expectedUid(channel.tier))

        val result = exec(command, 15_000L, 4 * 1024)
        val stdout = result.stdout.trim()
        val uid = stdout.lineSequence()
            .map { it.trim() }
            .firstOrNull { it.matches(Regex("-?[0-9]{1,6}")) }
            ?.toIntOrNull()
            ?: -1
        val ok = result.ok && uid == expected
        val next = channel.copy(
            uid = uid,
            verifiedAt = System.currentTimeMillis(),
            status = when {
                ok -> "active"
                result.ok -> "failed"
                else -> "expired"
            },
        )
        save(context, store.copy(channels = store.channels.map { if (it.id == id) next else it }))
        return JSONObject()
            .put("ok", ok)
            .put("channel_id", id)
            .put("command", command)
            .put("expected_uid", expected)
            .put("actual_uid", uid)
            .put("exit_code", result.exitCode)
            .put("status", next.status)
            .put("stdout", stdout.take(200))
            .apply {
                if (!result.ok) put("stderr", result.stderr.take(200))
                if (!ok) put("hint", "uid 与预期不一致：这条通道没有真正拿到 ${expectedLabel(expected)} 身份")
            }
            .toString()
    }

    private fun renew(
        context: Context,
        args: JSONObject,
        exec: (String, Long, Int) -> BoundedRootCommandExecutor.Result,
    ): String {
        val id = args.optString("channel_id").trim()
        if (id.isEmpty()) return error("INVALID_ARGUMENT", "channel_id 必填")
        val store = load(context)
        val channel = store.channels.firstOrNull { it.id == id }
            ?: return error("NOT_FOUND", "台账里没有 $id")
        val rearm = optionalString(args, "command") ?: channel.rearmCommand ?: ""
        if (rearm.isBlank()) {
            return error(
                "NO_REARM_COMMAND",
                "这条通道没有登记 rearm 命令。漏洞提权想跨重启维持，必须在 escalation_begin 时给出重新拉起的那条命令。",
            )
        }
        if (rearm.length > 500) return error("INVALID_ARGUMENT", "command 不超过 500 字符")

        val run = exec(rearm, 60_000L, 8 * 1024)
        if (!run.ok) {
            save(context, store.copy(channels = store.channels.map {
                if (it.id == id) it.copy(status = "expired") else it
            }))
            return JSONObject()
                .put("ok", false)
                .put("code", run.errorCode.ifBlank { "REARM_FAILED" })
                .put("channel_id", id)
                .put("command", rearm)
                .put("exit_code", run.exitCode)
                .put("stderr", run.stderr.take(300))
                .put("status", "expired")
                .toString()
        }
        // 续期之后必须立刻复验：rearm 脚本跑完不代表身份已经回来了。
        val verified = JSONObject(verify(context, JSONObject().put("channel_id", id), exec))
        return JSONObject()
            .put("ok", verified.optBoolean("ok"))
            .put("channel_id", id)
            .put("rearm_command", rearm)
            .put("rearm_exit_code", run.exitCode)
            .put("rearm_stdout", run.stdout.take(300))
            .put("verify", verified)
            .toString()
    }

    private fun release(
        context: Context,
        args: JSONObject,
        exec: (String, Long, Int) -> BoundedRootCommandExecutor.Result,
    ): String {
        val id = args.optString("channel_id").trim()
        if (id.isEmpty()) return error("INVALID_ARGUMENT", "channel_id 必填")
        val store = load(context)
        val channel = store.channels.firstOrNull { it.id == id }
            ?: return error("NOT_FOUND", "台账里没有 $id")
        val extra = args.optJSONArray("commands") ?: JSONArray()
        val commands = (channel.cleanupCommands + (0 until extra.length())
            .mapNotNull { extra.optString(it).trim().takeIf { s -> s.isNotEmpty() } })
            .take(MAX_CLEANUP_COMMANDS)

        val results = JSONArray()
        var failed = 0
        commands.forEach { command ->
            if (command.length > 500) {
                results.put(JSONObject().put("command", command.take(80)).put("ok", false).put("message", "命令过长，跳过"))
                failed++
                return@forEach
            }
            val run = exec(command, 60_000L, 8 * 1024)
            if (!run.ok) failed++
            results.put(
                JSONObject()
                    .put("command", command)
                    .put("ok", run.ok)
                    .put("exit_code", run.exitCode)
                    .put("stdout", run.stdout.take(200))
                    .put("stderr", run.stderr.take(200)),
            )
        }
        val next = channel.copy(
            status = "released",
            verifiedAt = System.currentTimeMillis(),
            uid = if (failed == 0) -1 else channel.uid,
        )
        save(context, store.copy(channels = store.channels.map { if (it.id == id) next else it }))
        return JSONObject()
            .put("ok", failed == 0)
            .put("channel_id", id)
            .put("status", next.status)
            .put("cleanup_count", commands.size)
            .put("failed_count", failed)
            .put("results", results)
            .apply {
                if (commands.isEmpty()) {
                    put("warning", "这条通道没有登记任何清理命令；台账里标记为已撤销，但系统里的改动没有回滚")
                }
                if (failed > 0) put("warning", "$failed 条清理命令失败，改动可能仍然留在系统里")
            }
            .toString()
    }

    // ── 策略 ──────────────────────────────────────────────────

    private fun policy(context: Context, args: JSONObject): String {
        val store = load(context)
        val hasChange = args.has("auto_renew") || args.has("default_lease_minutes") ||
            args.has("require_verify_before_use")
        if (!hasChange) {
            return JSONObject().put("ok", true).put("policy", encodePolicy(store.policy)).toString()
        }
        val next = Policy(
            autoRenew = if (args.has("auto_renew")) args.optBoolean("auto_renew") else store.policy.autoRenew,
            defaultLeaseMinutes = if (args.has("default_lease_minutes")) {
                args.optInt("default_lease_minutes").coerceIn(0, 24 * 60)
            } else {
                store.policy.defaultLeaseMinutes
            },
            requireVerifyBeforeUse = if (args.has("require_verify_before_use")) {
                args.optBoolean("require_verify_before_use")
            } else {
                store.policy.requireVerifyBeforeUse
            },
        )
        save(context, store.copy(policy = next))
        return JSONObject()
            .put("ok", true)
            .put("policy", encodePolicy(next))
            .put("note", "策略只影响新登记的通道；已存在的通道按登记时的租约走")
            .toString()
    }

    // ── 存取 ──────────────────────────────────────────────────

    private fun file(context: Context): File =
        File(context.filesDir, DIR).apply { mkdirs() }.let { File(it, FILE) }

    /*
     * 执行层每次工具调用都会问一次「台账现在是否在抬档」。
     * 文件很小，但那是每个动作一次 IO；两秒缓存足以挡住同一轮里的连点，
     * 又不会让刚登记/刚撤销的通道在两秒之后还读到旧状态。
     */
    private var cacheAt = 0L
    private var cacheStore: Store? = null

    private fun load(context: Context): Store {
        val now = System.currentTimeMillis()
        val cached = cacheStore
        if (cached != null && now - cacheAt < LOAD_CACHE_MILLIS) return cached
        val fresh = readStore(context)
        cacheStore = fresh
        cacheAt = now
        return fresh
    }

    private fun readStore(context: Context): Store {
        val target = file(context)
        if (!target.exists()) return Store(emptyList(), Policy())
        return runCatching {
            val root = JSONObject(target.readText())
            val array = root.optJSONArray("channels") ?: JSONArray()
            val channels = (0 until array.length()).mapNotNull { index ->
                runCatching { decodeChannel(array.getJSONObject(index)) }.getOrNull()
            }
            val policyObj = root.optJSONObject("policy")
            Store(
                channels = channels,
                policy = Policy(
                    autoRenew = policyObj?.optBoolean("auto_renew", true) ?: true,
                    defaultLeaseMinutes = policyObj?.optInt("default_lease_minutes", 60) ?: 60,
                    requireVerifyBeforeUse = policyObj?.optBoolean("require_verify_before_use", true) ?: true,
                ),
            )
        }.getOrElse { Store(emptyList(), Policy()) }
    }

    private fun save(context: Context, store: Store) {
        cacheStore = store
        cacheAt = System.currentTimeMillis()
        val array = JSONArray()
        store.channels.forEach { array.put(encodeChannel(it)) }
        val root = JSONObject()
            .put("version", 1)
            .put("policy", encodePolicy(store.policy))
            .put("channels", array)
        val target = file(context)
        val tmp = File(target.parentFile, target.name + ".tmp")
        tmp.writeText(root.toString(2))
        if (!tmp.renameTo(target)) {
            target.writeText(root.toString(2))
            tmp.delete()
        }
    }

    /**
     * 落盘。可选字段**缺省就不写**，不写 JSON null。
     *
     * 只靠 decode 侧兜「字符串 "null"」是补丁，不是根治：文件里留着
     * `"rearm_command": null` 会让任何按 optString 读它的代码（包括以后新加的）
     * 再踩一次同样的坑。两个方向一起堵。
     * [实测 2026-11-22] 修前 escalations.json 里写着 "vuln_id": "null"、"rearm_command": "null"。
     */
    private fun encodeChannel(c: EscalationChannel): JSONObject = JSONObject()
        .put("id", c.id)
        .put("source", c.source)
        .put("tier", c.tier)
        .put("uid", c.uid)
        .put("acquired_at", c.acquiredAt)
        .put("verified_at", c.verifiedAt)
        .put("lease_ttl_ms", c.leaseTtlMillis)
        .put("health_command", c.healthCommand)
        .put("cleanup_commands", JSONArray(c.cleanupCommands))
        .put("status", c.status)
        .apply {
            c.vulnId?.let { put("vuln_id", it) }
            c.rearmCommand?.let { put("rearm_command", it) }
            c.notes?.let { put("notes", it) }
        }

    /**
     * 取一个「可能为 null」的字符串字段。
     *
     * 为什么不能直接 optString：落盘时缺省字段写的是 JSON null，
     * 而 `JSONObject.optString(key)` 对 null 值返回**字面量 "null"** 而不是空串。
     * 于是一个没登记 rearm 的通道读回来会变成 rearmCommand="null"，
     * renew 时把 "null" 当命令去执行，得到 `/system/bin/sh: null: inaccessible or not found`，
     * 然后状态被误判成 expired。
     *
     * [实测 2026-11-22 12:16] 本机复现：escalation_renew 回 REARM_FAILED / exit 127 / stderr "null: not found"。
     * 同一 bug 让 vuln_id 与 notes 也变成字符串 "null"。
     */
    private fun optionalString(obj: JSONObject, key: String): String? {
        if (!obj.has(key) || obj.isNull(key)) return null
        return obj.optString(key).trim().takeIf { it.isNotEmpty() && it != "null" }
    }

    private fun decodeChannel(obj: JSONObject): EscalationChannel {
        val cleanupArray = obj.optJSONArray("cleanup_commands") ?: JSONArray()
        return EscalationChannel(
            id = obj.getString("id"),
            source = obj.optString("source", "unknown"),
            tier = obj.optString("tier", "root_temp"),
            vulnId = optionalString(obj, "vuln_id"),
            uid = obj.optInt("uid", -1),
            acquiredAt = obj.optLong("acquired_at", 0L),
            verifiedAt = obj.optLong("verified_at", 0L),
            leaseTtlMillis = obj.optLong("lease_ttl_ms", 0L),
            healthCommand = obj.optString("health_command", "id -u"),
            rearmCommand = optionalString(obj, "rearm_command"),
            cleanupCommands = (0 until cleanupArray.length())
                .mapNotNull { cleanupArray.optString(it).takeIf { s -> s.isNotBlank() } },
            status = obj.optString("status", "unverified"),
            notes = optionalString(obj, "notes"),
        )
    }

    private fun encodePolicy(policy: Policy): JSONObject = JSONObject()
        .put("auto_renew", policy.autoRenew)
        .put("default_lease_minutes", policy.defaultLeaseMinutes)
        .put("require_verify_before_use", policy.requireVerifyBeforeUse)

    // ── 小工具 ────────────────────────────────────────────────

    private fun effectiveStatus(channel: EscalationChannel, now: Long): String = when {
        channel.status != "active" -> channel.status
        channel.leaseTtlMillis <= 0L -> "active"
        now - channel.verifiedAt >= channel.leaseTtlMillis -> "expired"
        else -> "active"
    }

    private fun expectedUid(tierId: String): Int = if (tierId == "shell") 2000 else 0

    private fun expectedLabel(uid: Int): String = when (uid) {
        0 -> "root"
        2000 -> "shell"
        else -> "uid $uid"
    }

    private fun newId(existing: Set<String>): String {
        val stamp = SimpleDateFormat("yyMMddHHmmss", Locale.US).format(Date())
        var candidate = "esc-$stamp"
        var salt = 0
        while (candidate in existing) {
            salt++
            candidate = "esc-$stamp-$salt"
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
