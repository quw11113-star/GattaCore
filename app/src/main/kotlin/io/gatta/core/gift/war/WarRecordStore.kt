package io.gatta.core.gift.war

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * 对局记录的存取。
 *
 * 存在 App 私有目录下，一局一个文件，而不是写进 SharedPreferences：
 * 一局的行动序列可能上千条，塞进偏好存储会拖慢整个设置读写的速度，
 * 也让「删掉某一局」变成整块重写。
 *
 * 文件名为 `war-<id>.json`，删除即删文件，语义直观、也不影响其它数据。
 */
internal object WarRecordStore {

    private const val DIR = "war-records"
    /** 最多保留的局数，超出后从最旧开始删，避免长期使用把存储占满。 */
    private const val MAX_RECORDS = 50

    private fun dir(context: Context): File =
        File(context.applicationContext.filesDir, DIR).apply { if (!exists()) mkdirs() }

    private fun fileOf(context: Context, id: String): File = File(dir(context), "war-$id.json")

    /** 列出全部记录，按开始时间从新到旧。 */
    fun list(context: Context): List<WarRecord> = runCatching {
        dir(context).listFiles { f -> f.isFile && f.name.startsWith("war-") && f.name.endsWith(".json") }
            ?.mapNotNull { parse(it) }
            ?.sortedByDescending { it.startedAt }
            .orEmpty()
    }.getOrDefault(emptyList())

    fun load(context: Context, id: String): WarRecord? =
        runCatching { fileOf(context, id).takeIf { it.exists() }?.let(::parse) }.getOrNull()

    /**
     * 保存一局记录。
     *
     * 先写临时文件再改名，避免写到一半进程被杀留下半截 JSON——
     * 那种损坏文件会让整个列表页解析失败。
     */
    fun save(context: Context, record: WarRecord) {
        runCatching {
            val target = fileOf(context, record.id)
            val temp = File(target.parentFile, "${target.name}.tmp")
            temp.writeText(record.toJson().toString(), Charsets.UTF_8)
            // 用 REPLACE_EXISTING 原子替换，而不是「先删再改名」：
            // 后者在两步之间被杀进程，就会既没有旧档也没有新档。
            // 旧实现在 renameTo 失败时也不检查返回值，等于静默丢档。
            // ATOMIC_MOVE 并非所有文件系统都支持，失败则退回到非原子替换，
            // 至少保证数据能写进去。
            runCatching {
                java.nio.file.Files.move(
                    temp.toPath(),
                    target.toPath(),
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                    java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                )
            }.onFailure {
                java.nio.file.Files.move(
                    temp.toPath(),
                    target.toPath(),
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                )
            }
            trim(context)
        }.onFailure {
            io.gatta.core.core.AndroidAgentLogger.warn("war record save failed: ${it.message}")
        }
    }

    fun delete(context: Context, id: String) {
        runCatching { fileOf(context, id).delete() }
    }

    fun deleteAll(context: Context) {
        runCatching { dir(context).listFiles()?.forEach { it.delete() } }
    }

    /** 存储占用，用于在设置页显示「这些记录占了多少空间」。 */
    fun totalBytes(context: Context): Long = runCatching {
        dir(context).listFiles()?.sumOf { it.length() } ?: 0L
    }.getOrDefault(0L)

    private fun trim(context: Context) {
        val files = dir(context).listFiles { f -> f.isFile && f.name.endsWith(".json") } ?: return
        if (files.size <= MAX_RECORDS) return
        files.sortedBy { it.lastModified() }
            .take(files.size - MAX_RECORDS)
            .forEach { it.delete() }
    }

    // ── 序列化 ──────────────────────────────────────────────

    private fun parse(file: File): WarRecord? = runCatching {
        val json = JSONObject(file.readText(Charsets.UTF_8))
        val actionsJson = json.optJSONArray("actions") ?: JSONArray()
        val actions = (0 until actionsJson.length()).mapNotNull { index ->
            parseAction(actionsJson.optJSONObject(index) ?: return@mapNotNull null)
        }
        WarRecord(
            id = json.getString("id"),
            startedAt = json.getLong("startedAt"),
            finishedAt = json.optLong("finishedAt").takeIf { it > 0 },
            playerSide = WarSide.valueOf(json.optString("playerSide", WarSide.PLAYER.name)),
            result = json.optString("result").takeIf { it.isNotBlank() && it != "null" }
                ?.let { runCatching { WarResult.valueOf(it) }.getOrNull() },
            opening = json.optString("opening"),
            revision = json.optJSONObject("revision")?.let { revisionJson ->
                WarRevision(
                    atRound = revisionJson.optInt("atRound"),
                    reason = revisionJson.optString("reason"),
                )
            },
            actions = actions,
            finalSnapshot = json.optJSONObject("finalSnapshot")?.let { s ->
                WarSnapshot(
                    playerUnits = s.optInt("playerUnits"),
                    playerBuildings = s.optInt("playerBuildings"),
                    gattaUnits = s.optInt("gattaUnits"),
                    gattaBuildings = s.optInt("gattaBuildings"),
                    rounds = s.optInt("rounds"),
                    strengthRatio = s.optDouble("strengthRatio", 1.0).toFloat(),
                )
            },
        )
    }.getOrNull()

    private fun parseAction(json: JSONObject): WarAction? = runCatching {
        val round = json.optInt("round")
        val side = WarSide.valueOf(json.getString("side"))
        when (json.getString("type")) {
            "recruit" -> WarAction.Recruit(
                round, side, json.getString("unitId"), json.getInt("x"), json.getInt("y"),
            )
            "move" -> WarAction.Move(
                round, side, json.getString("unitRef"),
                json.getInt("fromX"), json.getInt("fromY"),
                json.getInt("toX"), json.getInt("toY"),
            )
            "attack" -> WarAction.Attack(
                round, side, json.getString("unitRef"), json.getString("targetRef"),
                json.getInt("damage"), json.getInt("targetRemainingHp"),
            )
            "capture" -> WarAction.Capture(
                round, side, json.getString("unitRef"), json.getInt("x"), json.getInt("y"),
            )
            "endTurn" -> WarAction.EndTurn(round, side)
            else -> null
        }
    }.getOrNull()

    private fun WarRecord.toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("startedAt", startedAt)
        finishedAt?.let { put("finishedAt", it) }
        put("playerSide", playerSide.name)
        result?.let { put("result", it.name) }
        put("opening", opening)
        revision?.let { r ->
            put("revision", JSONObject().apply {
                put("atRound", r.atRound)
                put("reason", r.reason)
            })
        }
        put("actions", JSONArray().apply { actions.forEach { put(it.toJson()) } })
        finalSnapshot?.let { s ->
            put("finalSnapshot", JSONObject().apply {
                put("playerUnits", s.playerUnits)
                put("playerBuildings", s.playerBuildings)
                put("gattaUnits", s.gattaUnits)
                put("gattaBuildings", s.gattaBuildings)
                put("rounds", s.rounds)
                put("strengthRatio", s.strengthRatio.toDouble())
            })
        }
    }

    private fun WarAction.toJson(): JSONObject = JSONObject().apply {
        put("round", round)
        when (this@toJson) {
            is WarAction.Recruit -> {
                put("type", "recruit"); put("side", side.name)
                put("unitId", unitId); put("x", x); put("y", y)
            }
            is WarAction.Move -> {
                put("type", "move"); put("side", side.name)
                put("unitRef", unitRef)
                put("fromX", fromX); put("fromY", fromY)
                put("toX", toX); put("toY", toY)
            }
            is WarAction.Attack -> {
                put("type", "attack"); put("side", side.name)
                put("unitRef", unitRef); put("targetRef", targetRef)
                put("damage", damage); put("targetRemainingHp", targetRemainingHp)
            }
            is WarAction.Capture -> {
                put("type", "capture"); put("side", side.name)
                put("unitRef", unitRef); put("x", x); put("y", y)
            }
            is WarAction.EndTurn -> {
                put("type", "endTurn"); put("side", side.name)
            }
        }
    }
}
