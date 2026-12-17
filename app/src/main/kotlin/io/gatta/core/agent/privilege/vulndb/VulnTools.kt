package io.gatta.core.agent.privilege.vulndb

import android.content.Context
import io.gatta.core.agent.device.BoundedRootCommandExecutor
import io.gatta.core.agent.privilege.OpportunityScanner
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject

/**
 * 漏洞库的读写出口，给模型用。
 *
 * 以前 manual 层只有一个 GUI 表单能写，模型只能读匹配结果，挖到新东西得让用户
 * 手动敲一遍表单。这里是同一份文件的第二个写入口：VulnDb.writeManual，
 * 落到 files/vulndb/manual.json，GUI 与模型共用一张表，谁写的都看得见。
 *
 * 三个纪律：
 * - 只写 manual 层。builtin 在 APK assets 里、fetched 由网络更新整层替换，
 *   模型写进去的东西必须留在不会被覆盖的那一层；
 * - upsert 是「按字段合并」而不是整条替换。模型常常只补两句笔记，
 *   整条覆盖会把 prerequisites 这类它没再抄一遍的字段清空；
 * - MATCH 会触发一次侦查（含 su 实测，可能弹授权窗），所以带 120 秒缓存，
 *   连着问两次不会弹两次。
 */
internal class VulnTools(
    private val context: Context,
    private val exec: (String, Long, Int) -> BoundedRootCommandExecutor.Result,
) {

    companion object {
        const val LIST = "vulndb_list"
        const val GET = "vulndb_get"
        const val UPSERT = "vulndb_upsert"
        const val DELETE = "vulndb_delete"
        const val MATCH = "vulndb_match"

        val names: Set<String> = setOf(LIST, GET, UPSERT, DELETE, MATCH)

        private val SEVERITIES = setOf("critical", "high", "medium", "low", "info")
        private val ID_PATTERN = Regex("[A-Za-z0-9._-]{2,64}")

        /** 侦查结果缓存时长；连着调 match 不该连弹两次授权窗。 */
        private const val REPORT_TTL_MILLIS = 120_000L
    }

    private var cachedReport: OpportunityScanner.ReconReport? = null
    private var cachedAt = 0L

    fun execute(name: String, args: JSONObject): String = when (name) {
        LIST -> list(args)
        GET -> get(args)
        UPSERT -> upsert(args)
        DELETE -> delete(args)
        MATCH -> match()
        else -> error("UNKNOWN_TOOL", "VulnTools 不认识 $name")
    }

    // ── 读 ────────────────────────────────────────────────────

    private fun list(args: JSONObject): String {
        val source = args.optString("source").trim().lowercase(Locale.US)
        val severity = optionalString(args, "severity")?.lowercase(Locale.US) ?: ""
        val query = args.optString("query").trim().lowercase(Locale.US)
        val confirmedOnly = args.optBoolean("confirmed_only", false)
        val limit = args.optInt("limit", 20).coerceIn(1, 100)
        val offset = args.optInt("offset", 0).coerceAtLeast(0)

        val filtered = VulnDb.all(context).filter { entry ->
            (source.isEmpty() || entry.source == source) &&
                (severity.isEmpty() || entry.severity.equals(severity, ignoreCase = true)) &&
                (!confirmedOnly || entry.confirmedWorking) &&
                (query.isEmpty() || buildString {
                    append(entry.id).append(' ')
                    append(entry.title).append(' ')
                    append(entry.prerequisites).append(' ')
                    append(entry.description).append(' ')
                    append(entry.notes ?: "")
                }.lowercase(Locale.US).contains(query))
        }
        val page = filtered.drop(offset).take(limit)
        val counts = VulnDb.counts(context)
        return JSONObject()
            .put("ok", true)
            .put("total", filtered.size)
            .put("returned", page.size)
            .put("offset", offset)
            .put("has_more", offset + page.size < filtered.size)
            .put(
                "library",
                JSONObject()
                    .put("builtin", counts.first)
                    .put("fetched", counts.second)
                    .put("manual", counts.third),
            )
            .put("entries", JSONArray().also { array -> page.forEach { array.put(encode(it, brief = true)) } })
            .toString()
    }

    private fun get(args: JSONObject): String {
        val id = args.optString("id").trim()
        if (id.isEmpty()) return error("INVALID_ARGUMENT", "id 必填")
        val entry = VulnDb.all(context).firstOrNull { it.id == id }
            ?: return error("NOT_FOUND", "漏洞库里没有 $id")
        return JSONObject()
            .put("ok", true)
            .put("entry", encode(entry, brief = false))
            .toString()
    }

    // ── 写 ────────────────────────────────────────────────────

    private fun upsert(args: JSONObject): String {
        val id = args.optString("id").trim()
        if (!ID_PATTERN.matches(id)) {
            return error("INVALID_ARGUMENT", "id 必填，只接受字母数字与 . _ -，长度 2~64")
        }
        val existing = VulnDb.all(context).firstOrNull { it.id == id }
        val title = args.optString("title").trim().ifBlank { existing?.title ?: "" }
        if (title.isBlank()) return error("INVALID_ARGUMENT", "title 必填（新建条目时）")

        val severity = args.optString("severity").trim().lowercase(Locale.US)
        if (severity.isNotEmpty() && severity !in SEVERITIES) {
            return error("INVALID_ARGUMENT", "severity 只能是 ${SEVERITIES.joinToString("/")}")
        }
        val type = optionalString(args, "type") ?: existing?.type ?: "other"
        val affectedArgs = args.optJSONObject("affected") ?: JSONObject()
        val affected = mergeAffected(existing?.affected, affectedArgs)

        val entry = VulnDb.VulnEntry(
            id = id,
            title = title,
            type = type,
            severity = severity.ifBlank { existing?.severity ?: "medium" },
            affected = affected,
            prerequisites = args.optString("prerequisites").ifBlank { existing?.prerequisites ?: "" },
            description = args.optString("description").ifBlank { existing?.description ?: "" },
            exploitHint = args.optString("exploit_hint").ifBlank { existing?.exploitHint ?: "" },
            references = mergeList(existing?.references, args.optJSONArray("references")),
            source = "manual",
            confirmedWorking = if (args.has("confirmed_working")) {
                args.optBoolean("confirmed_working")
            } else {
                existing?.confirmedWorking ?: false
            },
            addedAt = existing?.addedAt ?: nowString(),
            notes = optionalString(args, "notes") ?: existing?.notes,
            originTag = existing?.originTag,
        )
        val saved = VulnDb.writeManual(context, entry)
        return JSONObject()
            .put("ok", true)
            .put("created", existing == null)
            .put("entry", encode(saved, brief = false))
            .put("hint", "写入 manual 层；同 id 再写一次即按字段合并")
            .toString()
    }

    private fun delete(args: JSONObject): String {
        val id = args.optString("id").trim()
        if (id.isEmpty()) return error("INVALID_ARGUMENT", "id 必填")
        val removed = runCatching { VulnDb.deleteManual(context, id) }.getOrDefault(false)
        return if (removed) {
            JSONObject().put("ok", true).put("deleted", id).toString()
        } else {
            error("NOT_FOUND", "manual 层没有 $id；builtin 与 fetched 层不可由模型删除")
        }
    }

    // ── 匹配 ──────────────────────────────────────────────────

    private fun report(): OpportunityScanner.ReconReport {
        val now = System.currentTimeMillis()
        val cached = cachedReport
        if (cached != null && now - cachedAt < REPORT_TTL_MILLIS) return cached
        val fresh = OpportunityScanner(context, exec).recon()
        cachedReport = fresh
        cachedAt = now
        return fresh
    }

    private fun match(): String {
        val report = report()
        val matches = VulnDb.matchAll(context, report)
        val hits = matches.filter { it.level != VulnDb.MatchLevel.NO_MATCH }
        return JSONObject()
            .put("ok", true)
            .put("probed_at_millis", report.probedAtMillis)
            .put(
                "device",
                JSONObject()
                    .put("manufacturer", report.manufacturer ?: "")
                    .put("soc", listOfNotNull(report.socManufacturer, report.socModel).joinToString(" "))
                    .put("board", report.boardPlatform ?: "")
                    .put("security_patch", report.securityPatch ?: "")
                    .put("sdk_int", report.profile.sdkInt)
                    .put("kernel", report.profile.kernelRelease),
            )
            .put(
                "counts",
                JSONObject()
                    .put("exact", matches.count { it.level == VulnDb.MatchLevel.EXACT })
                    .put("possible", matches.count { it.level == VulnDb.MatchLevel.POSSIBLE })
                    .put("no_match", matches.count { it.level == VulnDb.MatchLevel.NO_MATCH }),
            )
            .put(
                "entries",
                JSONArray().also { array ->
                    hits.take(30).forEach { m ->
                        array.put(
                            encode(m.entry, brief = true)
                                .put("match", m.level.name.lowercase(Locale.US))
                                .put("reasons", JSONArray(m.reasons)),
                        )
                    }
                },
            )
            .toString()
    }

    // ── 编解码 ────────────────────────────────────────────────

    private fun encode(entry: VulnDb.VulnEntry, brief: Boolean): JSONObject {
        val obj = JSONObject()
            .put("id", entry.id)
            .put("title", entry.title)
            .put("type", entry.type)
            .put("severity", entry.severity)
            .put("source", entry.source)
            .put("confirmed_working", entry.confirmedWorking)
            .put("prerequisites", entry.prerequisites)
        if (brief) {
            obj.put("description", entry.description.take(240))
            obj.put("exploit_hint", entry.exploitHint.take(240))
        } else {
            val a = entry.affected
            obj.put("description", entry.description)
                .put("exploit_hint", entry.exploitHint)
                .put("references", JSONArray(entry.references))
                .put(
                    "affected",
                    JSONObject()
                        .put("manufacturers", JSONArray(a.manufacturers))
                        .put("soc_platforms", JSONArray(a.socPlatforms))
                        .put("kernel_prefixes", JSONArray(a.kernelPrefixes))
                        .put("sdk_min", a.sdkMin ?: JSONObject.NULL)
                        .put("sdk_max", a.sdkMax ?: JSONObject.NULL)
                        .put("patch_before", a.patchBefore ?: JSONObject.NULL)
                        .put("requires_shell", a.requiresShell)
                        .put("requires_root", a.requiresRoot)
                        .put("requires_bootloader_unlocked", a.requiresBootloaderUnlocked),
                )
                .put("notes", entry.notes ?: JSONObject.NULL)
                .put("added_at", entry.addedAt ?: JSONObject.NULL)
                .put("origin_tag", entry.originTag ?: JSONObject.NULL)
        }
        return obj
    }

    private fun mergeAffected(
        base: VulnDb.VulnAffected?,
        args: JSONObject,
    ): VulnDb.VulnAffected {
        val fallback = base ?: VulnDb.VulnAffected()
        return VulnDb.VulnAffected(
            manufacturers = mergeList(fallback.manufacturers, args.optJSONArray("manufacturers")),
            socPlatforms = mergeList(fallback.socPlatforms, args.optJSONArray("soc_platforms")),
            sdkMin = if (args.has("sdk_min")) args.optInt("sdk_min").takeIf { it >= 0 } else fallback.sdkMin,
            sdkMax = if (args.has("sdk_max")) args.optInt("sdk_max").takeIf { it >= 0 } else fallback.sdkMax,
            kernelPrefixes = mergeList(fallback.kernelPrefixes, args.optJSONArray("kernel_prefixes")),
            patchBefore = args.optString("patch_before").ifBlank { fallback.patchBefore },
            requiresShell = if (args.has("requires_shell")) args.optBoolean("requires_shell") else fallback.requiresShell,
            requiresRoot = if (args.has("requires_root")) args.optBoolean("requires_root") else fallback.requiresRoot,
            requiresBootloaderUnlocked = if (args.has("requires_bootloader_unlocked")) {
                args.optBoolean("requires_bootloader_unlocked")
            } else {
                fallback.requiresBootloaderUnlocked
            },
        )
    }

    /** 传了新数组就整体替换，没传就沿用旧值——避免每次补一句话都要重抄全部分区列表。 */
    private fun mergeList(base: List<String>?, incoming: JSONArray?): List<String> {
        if (incoming == null) return base ?: emptyList()
        return (0 until incoming.length())
            .mapNotNull { incoming.optString(it).trim().takeIf { s -> s.isNotEmpty() } }
    }

    /**
     * 取可选字符串字段。
     *
     * 与 EscalationLedger.optionalString 同一判据，多一条实用考虑：
     * manual.json 里旧版本写进去的 "null" 字符串会在多次 upsert 之间被一路抄下去，
     * 越补越脏。读到 "null" 就当没有，让它在下一次写入时被真正的值覆盖掉。
     */
    private fun optionalString(obj: JSONObject, key: String): String? {
        if (!obj.has(key) || obj.isNull(key)) return null
        return obj.optString(key).trim().takeIf { it.isNotEmpty() && it != "null" }
    }

    private fun nowString(): String =
        SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())

    private fun error(code: String, message: String): String = JSONObject()
        .put("ok", false)
        .put("code", code)
        .put("message", message)
        .toString()
}
