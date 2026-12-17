package io.gatta.core.gift.war

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * 对玩家的打法画像。
 *
 * 这里存的**不是操作流水**，而是从多局记录里提炼出的判断：
 * 「他开局偏侦察」「他防空投入少」「他喜欢绕侧翼」。
 * 流水存在 [WarRecordStore]，那是对局历史；这里是结论。
 *
 * 之所以分开：流水会越攒越多，而结论可以随时重新计算；
 * 结论也能被直接读、直接改、直接删，比一堆原始记录更容易人工检查。
 *
 * 每一项都带 [samples] 与 [confidence]：
 * 只打了两局就下的结论不该和打了二十局的一样有分量。
 */
internal data class WarProfile(
    /** 累计对局数，用于衡量结论的可信度。 */
    val matches: Int = 0,
    val playerWins: Int = 0,
    val gattaWins: Int = 0,
    val draws: Int = 0,
    /** 每个观察项一条。 */
    val traits: List<Trait> = emptyList(),
    /** 最近一次更新的时间戳。 */
    val updatedAt: Long = 0L,
) {
    /**
     * 一条关于玩家打法的观察。
     *
     * [key] 是稳定的标识（如 "opening.scout"），[label] 是给人看的说明。
     * 同类观察合并时只累加 [samples]，不产生新条目，避免画像越写越长。
     */
    data class Trait(
        val key: String,
        val label: String,
        /** 观察到该行为出现的局数。 */
        val samples: Int,
        /** 参与判定的局数；少于总局数，因为有些局没出现可判定的行为。 */
        val observed: Int,
        /** 该行为在全部可判定局数中的出现比例，0–1。 */
        val rate: Float,
        /** 样本量换算出的可信度，0–1。样本越多越接近 1。 */
        val confidence: Float,
    )

    /** 把画像整理成一段可直接拼进提示词的中文描述。 */
    fun describe(): String {
        if (matches == 0) return "还没有交手记录。"
        val parts = mutableListOf<String>()
        parts += "已交手 $matches 局，玩家 $playerWins 胜，我 $gattaWins 胜。"
        val strong = traits.filter { it.confidence >= 0.3f }.sortedByDescending { it.confidence }
        if (strong.isNotEmpty()) {
            parts += "观察到的倾向：" + strong.joinToString("；") { it.label }
        }
        return parts.joinToString("")
    }

    fun trait(key: String): Trait? = traits.firstOrNull { it.key == key }

    companion object {
        /** 可信度达到该值才写进提示词，避免一局就下结论。 */
        const val MIN_CONFIDENCE = 0.3f

        fun mergeTrait(
            existing: List<Trait>,
            key: String,
            label: String,
            hit: Boolean,
            totalMatches: Int,
        ): List<Trait> {
            val previous = existing.firstOrNull { it.key == key }
            val nextSamples = (previous?.samples ?: 0) + if (hit) 1 else 0
            // 分母只统计「提供过判定依据」的局数，未命中同样计入，
            // 这样「打了十局只出过一次侦察」会得到 10% 而不是 100%。
            // 用总局数会产生偏差：没出过就不能算 100%，但也不该被算成 0% 而不计数。
            val nextObserved = (previous?.observed ?: 0) + 1
            val rate = if (nextObserved <= 0) 0f else nextSamples.toFloat() / nextObserved
            // 样本量到 5 局时可信度接近 0.8，到 10 局接近 0.9。
            val confidence = (1f - Math.pow(0.82, totalMatches.toDouble())).toFloat()
                .coerceIn(0f, 0.95f)
            val updated = Trait(key, label, nextSamples, nextObserved, rate, confidence)
            return existing.filterNot { it.key == key } + updated
        }
    }
}

/**
 * 画像的存取。
 *
 * 与对局记录放在同一目录层级但不同文件，便于「删记录」和「删画像」
 * 分开操作：清空记录不该顺带忘掉已经学到的判断，
 * 而重置画像也不该丢历史。
 */
internal object WarProfileStore {

    private const val FILE = "war-profile.json"

    private fun file(context: Context): File =
        File(context.applicationContext.filesDir, FILE)

    fun load(context: Context): WarProfile {
        // 用 try-catch 而非 runCatching：函数体内有提前返回，
        // 放进 lambda 会让 Nothing 与 WarProfile 冲突，推不出泛型 R。
        return try {
            val f = file(context)
            if (!f.exists()) return WarProfile()
            val json = JSONObject(f.readText(Charsets.UTF_8))
            val traitsJson = json.optJSONArray("traits") ?: JSONArray()
            WarProfile(
                matches = json.optInt("matches"),
                playerWins = json.optInt("playerWins"),
                gattaWins = json.optInt("gattaWins"),
                draws = json.optInt("draws"),
                traits = (0 until traitsJson.length()).mapNotNull { i ->
                    traitsJson.optJSONObject(i)?.let { t ->
                        WarProfile.Trait(
                            key = t.optString("key"),
                            label = t.optString("label"),
                            samples = t.optInt("samples"),
                            observed = t.optInt("observed"),
                            rate = t.optDouble("rate", 0.0).toFloat(),
                            confidence = t.optDouble("confidence", 0.0).toFloat(),
                        )
                    }
                },
                updatedAt = json.optLong("updatedAt"),
            )
        } catch (_: Exception) {
            WarProfile()
        }
    }

    fun save(context: Context, profile: WarProfile) {
        runCatching {
            val json = JSONObject().apply {
                put("matches", profile.matches)
                put("playerWins", profile.playerWins)
                put("gattaWins", profile.gattaWins)
                put("draws", profile.draws)
                put("updatedAt", profile.updatedAt)
                put("traits", JSONArray().apply {
                    profile.traits.forEach { t ->
                        put(JSONObject().apply {
                            put("key", t.key)
                            put("label", t.label)
                            put("samples", t.samples)
                            put("observed", t.observed)
                            put("rate", t.rate.toDouble())
                            put("confidence", t.confidence.toDouble())
                        })
                    }
                })
            }
            val target = file(context)
            val temp = File(target.parentFile, "$FILE.tmp")
            temp.writeText(json.toString(), Charsets.UTF_8)
            if (target.exists()) target.delete()
            temp.renameTo(target)
        }
    }

    fun clear(context: Context) {
        runCatching { file(context).delete() }
    }
}
