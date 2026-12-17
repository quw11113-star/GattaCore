package io.gatta.core.probe

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * 探针规则的持久化。
 *
 * 用普通文件而不是 SharedPreferences：Hook 进程走的是 RemotePreferences，
 * 那是另一套存储；探针只服务本应用界面进程，用文件最直白，也不会和它混淆。
 *
 * 写入先写临时文件再原子替换，避免进程被杀时留下半截 JSON。
 */
internal object ProbeStore {

    private const val FILE_NAME = "probe-rules.json"

    private fun fileOf(context: Context): File = File(context.filesDir, FILE_NAME)

    fun load(context: Context): List<ProbeRule> = runCatching {
        val file = fileOf(context)
        if (!file.exists()) return emptyList()
        val array = JSONArray(file.readText(Charsets.UTF_8))
        (0 until array.length()).mapNotNull { index ->
            val obj = array.optJSONObject(index) ?: return@mapNotNull null
            val targetId = obj.optString("targetId").takeIf { it.isNotBlank() } ?: return@mapNotNull null
            if (ProbeTargets.byId(targetId) == null) return@mapNotNull null
            val action = runCatching { ProbeAction.valueOf(obj.optString("action")) }.getOrNull()
                ?: return@mapNotNull null
            ProbeRule(
                targetId = targetId,
                action = action,
                enabled = obj.optBoolean("enabled", false),
                delayMillis = obj.optLong("delayMillis", 0L).coerceIn(0L, MAX_DELAY_MS),
            )
        }
    }.getOrDefault(emptyList())

    fun save(context: Context, rules: List<ProbeRule>) {
        runCatching {
            val array = JSONArray()
            rules.forEach { rule ->
                array.put(
                    JSONObject().apply {
                        put("targetId", rule.targetId)
                        put("action", rule.action.name)
                        put("enabled", rule.enabled)
                        put("delayMillis", rule.delayMillis)
                    },
                )
            }
            val target = fileOf(context)
            val temp = File(target.parentFile, "$FILE_NAME.tmp")
            temp.writeText(array.toString(), Charsets.UTF_8)
            if (!temp.renameTo(target)) {
                target.writeText(array.toString(), Charsets.UTF_8)
                temp.delete()
            }
        }
    }

    /** 启动时读规则并装进运行时；失败就当没有规则，不影响应用启动。 */
    fun install(context: Context) {
        runCatching { ProbeRuntime.setRules(load(context)) }
    }

    const val MAX_DELAY_MS = 5_000L
}
