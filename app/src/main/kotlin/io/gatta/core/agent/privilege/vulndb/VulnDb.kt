package io.gatta.core.agent.privilege.vulndb

import android.content.Context
import io.gatta.core.agent.privilege.OpportunityScanner
import io.gatta.core.agent.privilege.PrivilegeTier
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * 设备漏洞库：三层合并的知识库，供权限中枢做「这台机器可能吃哪些洞」的匹配。
 *
 * 三层与优先级（id 冲突时高者覆盖低者）：
 * 1. `builtin`  —— 编译进 APK 的精选 Android 提权漏洞集（assets/vulndb/），
 *                  由研究整理而来，字段以 NVD 与安全公告为准，可能滞后；
 * 2. `fetched`  —— 网络更新拉下来的条目（CISA KEV、自定义 rawlist 源），
 *                  持久化在 files/vulndb/fetched.json；
 * 3. `manual`   —— 我们自己挖到的、或在实机上验证过的条目，
 *                  持久化在 files/vulndb/manual.json。
 *                  路径固定为 /data/data/io.gatta.core/files/vulndb/manual.json，
 *                  终端身份（uid 10362）可直接用 write_file 写它——这就是
 *                  「挖到什么写什么」的通道，GUI 表单写的也是同一个文件。
 *
 * 存储格式统一为 {"version":1,"entries":[...]}，条目结构见 [VulnEntry]。
 * 解析按「能救多少救多少」执行：单条坏数据跳过并记录，不拖垮整库。
 */
internal object VulnDb {

    private const val DIR = "vulndb"
    private const val ASSET = "vulndb/builtin_android_escalation.json"
    private const val FETCHED = "fetched.json"
    private const val MANUAL = "manual.json"

    // ── 数据模型 ──────────────────────────────────────────────

    /** 受影响条件；所有字段都是「可选约束」，null/空表示不限。 */
    internal data class VulnAffected(
        val manufacturers: List<String> = emptyList(),
        val socPlatforms: List<String> = emptyList(),
        val sdkMin: Int? = null,
        val sdkMax: Int? = null,
        val kernelPrefixes: List<String> = emptyList(),
        /** 补丁级别早于此日期（yyyy-MM-dd）才受影响；null 表示与补丁级别无关。 */
        val patchBefore: String? = null,
        val requiresShell: Boolean = false,
        val requiresRoot: Boolean = false,
        val requiresBootloaderUnlocked: Boolean = false,
    )

    internal data class VulnEntry(
        val id: String,
        val title: String,
        /** kernel_escalation / driver_escalation / bluetooth_entry / sandbox_escape / logic / other */
        val type: String,
        /** critical / high / medium / low / info */
        val severity: String,
        val affected: VulnAffected,
        /** 人话版前提条件，GUI 直接展示。 */
        val prerequisites: String,
        val description: String,
        /** 公开 PoC / 利用材料的获取方式；没有公开 PoC 时写明。 */
        val exploitHint: String,
        val references: List<String>,
        /** builtin / fetched / manual */
        val source: String,
        /** 在本机实机验证过可用（只有 manual 条目会置 true）。 */
        val confirmedWorking: Boolean = false,
        val addedAt: String? = null,
        val notes: String? = null,
        /** fetched 条目保留的来源标签，如 kev 的 catalogVersion。 */
        val originTag: String? = null,
    )

    internal enum class MatchLevel { EXACT, POSSIBLE, NO_MATCH }

    internal data class VulnMatch(
        val entry: VulnEntry,
        val level: MatchLevel,
        /** 命中/缺失的人类可读理由，按字段一条一条列。 */
        val reasons: List<String>,
    )

    // ── 读取与合并 ────────────────────────────────────────────

    private fun dir(context: Context): File = File(context.filesDir, DIR).apply { mkdirs() }

    internal fun manualFile(context: Context): File = File(dir(context), MANUAL)

    internal fun fetchedFile(context: Context): File = File(dir(context), FETCHED)

    private fun loadJson(file: File): List<VulnEntry> {
        if (!file.exists()) return emptyList()
        return runCatching {
            val root = JSONObject(file.readText())
            parseEntries(root.optJSONArray("entries") ?: JSONArray())
        }.getOrElse { emptyList() }
    }

    private fun loadBuiltin(context: Context): List<VulnEntry> = runCatching {
        val text = context.assets.open(ASSET).bufferedReader().use { it.readText() }
        parseEntries(JSONObject(text).optJSONArray("entries") ?: JSONArray())
    }.getOrElse { emptyList() }

    /** 全库合并：manual > fetched > builtin，同 id 高层覆盖低层。 */
    internal fun all(context: Context): List<VulnEntry> {
        val byId = LinkedHashMap<String, VulnEntry>()
        loadBuiltin(context).forEach { byId[it.id] = it }
        loadJson(fetchedFile(context)).forEach { byId[it.id] = it }
        loadJson(manualFile(context)).forEach { byId[it.id] = it }
        return byId.values.toList()
    }

    internal fun counts(context: Context): Triple<Int, Int, Int> = Triple(
        loadBuiltin(context).size,
        loadJson(fetchedFile(context)).size,
        loadJson(manualFile(context)).size,
    )

    /** 写入（或覆盖）一条 manual 条目；id 冲突即替换。返回实际保存的条目。 */
    internal fun writeManual(
        context: Context,
        entry: VulnEntry,
    ): VulnEntry {
        val file = manualFile(context)
        val existing = loadJson(file).filterNot { it.id == entry.id }
        val merged = existing + entry.copy(source = "manual")
        save(file, merged)
        return entry.copy(source = "manual")
    }

    internal fun deleteManual(context: Context, id: String): Boolean {
        val file = manualFile(context)
        val existing = loadJson(file)
        val kept = existing.filterNot { it.id == id }
        if (kept.size == existing.size) return false
        save(file, kept)
        return true
    }

    /** 网络更新的结果落盘；同 id 保留，新增追加，旧源条目整体替换。 */
    internal fun saveFetched(context: Context, entries: List<VulnEntry>, originTag: String) {
        val tagged = entries.map { it.copy(source = "fetched", originTag = originTag) }
        save(fetchedFile(context), tagged)
    }

    private fun save(file: File, entries: List<VulnEntry>) {
        file.parentFile?.mkdirs()
        val root = JSONObject().put("version", 1).put("entries", encodeEntries(entries))
        // 先写临时文件再原子改名，避免写一半崩溃留下半个库。
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeText(root.toString(2))
        if (!tmp.renameTo(file)) {
            file.writeText(root.toString(2))
            tmp.delete()
        }
    }

    // ── JSON 编解码 ───────────────────────────────────────────

    private fun parseEntries(array: JSONArray): List<VulnEntry> {
        val out = mutableListOf<VulnEntry>()
        for (i in 0 until array.length()) {
            runCatching { out += decodeEntry(array.getJSONObject(i)) }
        }
        return out
    }

    private fun encodeEntries(entries: List<VulnEntry>): JSONArray {
        val array = JSONArray()
        entries.forEach { array.put(encodeEntry(it)) }
        return array
    }

    private fun encodeEntry(e: VulnEntry): JSONObject {
        val a = e.affected
        val affected = JSONObject()
            .put("manufacturers", JSONArray(a.manufacturers))
            .put("socPlatforms", JSONArray(a.socPlatforms))
            .put("kernelPrefixes", JSONArray(a.kernelPrefixes))
            .put("requiresShell", a.requiresShell)
            .put("requiresRoot", a.requiresRoot)
            .put("requiresBootloaderUnlocked", a.requiresBootloaderUnlocked)
        a.sdkMin?.let { affected.put("sdkMin", it) }
        a.sdkMax?.let { affected.put("sdkMax", it) }
        a.patchBefore?.let { affected.put("patchBefore", it) }
        val root = JSONObject()
            .put("id", e.id)
            .put("title", e.title)
            .put("type", e.type)
            .put("severity", e.severity)
            .put("affected", affected)
            .put("prerequisites", e.prerequisites)
            .put("description", e.description)
            .put("exploitHint", e.exploitHint)
            .put("references", JSONArray(e.references))
            .put("source", e.source)
            .put("confirmedWorking", e.confirmedWorking)
        e.addedAt?.let { root.put("addedAt", it) }
        e.notes?.let { root.put("notes", it) }
        e.originTag?.let { root.put("originTag", it) }
        return root
    }

    private fun decodeEntry(obj: JSONObject): VulnEntry {
        val a = obj.optJSONObject("affected") ?: JSONObject()
        fun strings(key: String): List<String> {
            val arr = a.optJSONArray(key) ?: return emptyList()
            return (0 until arr.length()).mapNotNull { arr.optString(it).takeIf { s -> s.isNotBlank() } }
        }
        return VulnEntry(
            id = obj.getString("id"),
            title = obj.optString("title"),
            type = obj.optString("type", "other"),
            severity = obj.optString("severity", "medium"),
            affected = VulnAffected(
                manufacturers = strings("manufacturers"),
                socPlatforms = strings("socPlatforms"),
                sdkMin = a.optInt("sdkMin", -1).takeIf { it >= 0 },
                sdkMax = a.optInt("sdkMax", -1).takeIf { it >= 0 },
                kernelPrefixes = strings("kernelPrefixes"),
                patchBefore = a.optString("patchBefore").takeIf { it.isNotBlank() },
                requiresShell = a.optBoolean("requiresShell", false),
                requiresRoot = a.optBoolean("requiresRoot", false),
                requiresBootloaderUnlocked = a.optBoolean("requiresBootloaderUnlocked", false),
            ),
            prerequisites = obj.optString("prerequisites"),
            description = obj.optString("description"),
            exploitHint = obj.optString("exploitHint"),
            references = buildList {
                val arr = obj.optJSONArray("references") ?: return@buildList
                (0 until arr.length()).mapNotNull { arr.optString(it).takeIf { s -> s.isNotBlank() } }
                    .forEach { add(it) }
            },
            source = obj.optString("source", "builtin"),
            confirmedWorking = obj.optBoolean("confirmedWorking", false),
            addedAt = obj.optString("addedAt").takeIf { it.isNotBlank() },
            notes = obj.optString("notes").takeIf { it.isNotBlank() },
            originTag = obj.optString("originTag").takeIf { it.isNotBlank() },
        )
    }

    // ── 匹配引擎 ──────────────────────────────────────────────

    /**
     * 拿侦查报告逐条比对全库。
     *
     * 分级语义：
     * - EXACT：全部已知条件命中（这台机器在受影响范围内）；
     * - POSSIBLE：其余命中但个别条件「未测」（如补丁级别读不到），
     *   或 fetched 条目只按厂商/产品关键词粗匹配上；
     * - NO_MATCH：任一已知条件明确不成立。
     */
    internal fun matchAll(context: Context, report: OpportunityScanner.ReconReport): List<VulnMatch> {
        return all(context).map { match(report, it) }.sortedWith(
            compareBy<VulnMatch> { it.entry.severityRank() }
                .thenBy { it.level.ordinal },
        )
    }

    private fun VulnEntry.severityRank(): Int = when (severity.lowercase()) {
        "critical" -> 0
        "high" -> 1
        "medium" -> 2
        "low" -> 3
        else -> 4
    }

    internal fun match(report: OpportunityScanner.ReconReport, entry: VulnEntry): VulnMatch {
        val p = report.profile
        val a = entry.affected
        val hits = mutableListOf<String>()
        val misses = mutableListOf<String>()
        val unknown = mutableListOf<String>()

        // SDK 版本范围
        if (a.sdkMin != null || a.sdkMax != null) {
            val minOk = a.sdkMin == null || p.sdkInt >= a.sdkMin
            val maxOk = a.sdkMax == null || p.sdkInt <= a.sdkMax
            when {
                minOk && maxOk -> hits += "Android 版本（SDK ${p.sdkInt}）在受影响范围"
                else -> misses += "Android 版本（SDK ${p.sdkInt}）不在 ${a.sdkMin ?: "≤"}~${a.sdkMax ?: "≥"} 范围"
            }
        }

        // 补丁级别
        if (a.patchBefore != null) {
            val patch = report.securityPatch
            when {
                patch == null -> unknown += "补丁级别未测，无法确认是否早于 ${a.patchBefore}"
                patch < a.patchBefore -> hits += "补丁级别 $patch 早于修复版 ${a.patchBefore}"
                else -> misses += "补丁级别 $patch 已包含修复（≥ ${a.patchBefore}）"
            }
        }

        // 厂商关键字（小写包含）
        if (a.manufacturers.isNotEmpty()) {
            val device = (report.manufacturer ?: "").lowercase()
            when {
                device.isEmpty() -> unknown += "厂商字段未测"
                a.manufacturers.any { device.contains(it.lowercase()) } ->
                    hits += "厂商「$device」匹配 ${a.manufacturers.joinToString("/")}"
                else -> misses += "厂商「$device」不在 ${a.manufacturers.joinToString("/")}"
            }
        }

        // SoC / 平台关键字
        if (a.socPlatforms.isNotEmpty()) {
            val soc = listOf(report.socManufacturer, report.socModel, report.boardPlatform)
                .filterNotNull()
                .joinToString(" ")
                .lowercase()
            when {
                soc.isBlank() -> unknown += "SoC 字段未测"
                a.socPlatforms.any { soc.contains(it.lowercase()) } ->
                    hits += "SoC「$soc」匹配 ${a.socPlatforms.joinToString("/")}"
                else -> misses += "SoC「$soc」不在 ${a.socPlatforms.joinToString("/")}"
            }
        }

        // 内核前缀
        if (a.kernelPrefixes.isNotEmpty()) {
            val kernel = p.kernelRelease
            when {
                kernel.isBlank() -> unknown += "内核版本未测"
                a.kernelPrefixes.any { kernel.startsWith(it) } ->
                    hits += "内核 $kernel 匹配 ${a.kernelPrefixes.joinToString("/")}"
                else -> misses += "内核 $kernel 不在 ${a.kernelPrefixes.joinToString("/")}"
            }
        }

        // 身份前提：requiresRoot / requiresShell 是「利用时需要什么身份」，
        // 当前档位不够不算不匹配——只标为前提，用户可能先走别的提权路径。
        if (a.requiresRoot) {
            if (p.hasFullRoot) hits += "当前已是 root 档，满足利用前提"
            else hits += "利用前提：需要 root（当前 ${p.tier.label}）——先走提权路径区"
        }
        if (a.requiresShell && !a.requiresRoot) {
            if (p.tier.atLeast(PrivilegeTier.SHELL)) hits += "当前档位满足 shell 前提"
            else hits += "利用前提：需要 shell 身份（如 Shizuku/ADB，当前 ${p.tier.label}）"
        }
        if (a.requiresBootloaderUnlocked) {
            when {
                p.flashLocked -> hits += "利用前提：BL 解锁（当前锁定）"
                else -> hits += "BL 已解锁，满足利用前提"
            }
        }

        // fetched（KEV）条目通常只有厂商/产品关键词，没有版本细节：
        // 关键词碰上就算 POSSIBLE，不给 EXACT——避免把粗匹配吹成精确结论。
        val level = when {
            misses.isNotEmpty() -> MatchLevel.NO_MATCH
            entry.source == "fetched" && entry.originTag?.startsWith("kev") == true -> MatchLevel.POSSIBLE
            unknown.isNotEmpty() -> MatchLevel.POSSIBLE
            else -> MatchLevel.EXACT
        }
        return VulnMatch(entry, level, hits + misses + unknown)
    }
}
