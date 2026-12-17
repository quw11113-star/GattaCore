package io.gatta.core.data.repository

import android.content.Context
import android.util.Base64
import io.gatta.core.data.db.McpServerEntity
import io.gatta.core.data.db.SkillRegistryEntity
import java.io.File
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

/** MCP 服务器配置快照（避免给 Room 实体加序列化注解，用独立 DTO 做备份载体）。 */
@Serializable
internal data class McpServerSnapshot(
    val id: String,
    val name: String,
    val url: String,
    val enabled: Boolean,
    val protocolMode: String,
    val authorizationType: String,
    val toolsJson: String,
    val enabledToolNamesJson: String,
    val createdAt: Long,
    val sortOrder: Int,
    val lastRefreshedAt: Long? = null,
    val lastProtocolVersion: String? = null,
    val toolsExpireAt: Long? = null,
    val transport: String = "http",
    val stdioCommandJson: String = "[]",
    val stdioEnvJson: String = "{}",
    val stdioWorkDir: String = "",
    val stdioAsRoot: Boolean = false,
) {
    fun toEntity(): McpServerEntity = McpServerEntity(
        id = id,
        name = name,
        url = url,
        enabled = enabled,
        protocolMode = protocolMode,
        authorizationType = authorizationType,
        toolsJson = toolsJson,
        enabledToolNamesJson = enabledToolNamesJson,
        createdAt = createdAt,
        sortOrder = sortOrder,
        lastRefreshedAt = lastRefreshedAt,
        lastProtocolVersion = lastProtocolVersion,
        toolsExpireAt = toolsExpireAt,
        transport = transport,
        stdioCommandJson = stdioCommandJson,
        stdioEnvJson = stdioEnvJson,
        stdioWorkDir = stdioWorkDir,
        stdioAsRoot = stdioAsRoot,
    )

    companion object {
        fun from(entity: McpServerEntity): McpServerSnapshot = McpServerSnapshot(
            id = entity.id,
            name = entity.name,
            url = entity.url,
            enabled = entity.enabled,
            protocolMode = entity.protocolMode,
            authorizationType = entity.authorizationType,
            toolsJson = entity.toolsJson,
            enabledToolNamesJson = entity.enabledToolNamesJson,
            createdAt = entity.createdAt,
            sortOrder = entity.sortOrder,
            lastRefreshedAt = entity.lastRefreshedAt,
            lastProtocolVersion = entity.lastProtocolVersion,
            toolsExpireAt = entity.toolsExpireAt,
            transport = entity.transport,
            stdioCommandJson = entity.stdioCommandJson,
            stdioEnvJson = entity.stdioEnvJson,
            stdioWorkDir = entity.stdioWorkDir,
            stdioAsRoot = entity.stdioAsRoot,
        )
    }
}

/** 已安装技能注册表快照。 */
@Serializable
internal data class SkillRegistrySnapshot(
    val skillId: String,
    val enabled: Boolean,
    val source: String,
    val installState: String,
) {
    fun toEntity(): SkillRegistryEntity = SkillRegistryEntity(
        skillId = skillId,
        enabled = enabled,
        source = source,
        installState = installState,
    )

    companion object {
        fun from(entity: SkillRegistryEntity): SkillRegistrySnapshot = SkillRegistrySnapshot(
            skillId = entity.skillId,
            enabled = entity.enabled,
            source = entity.source,
            installState = entity.installState,
        )
    }
}

/** SharedPreferences 里的一个键：type 用于还原原始类型（boolean/int/long/float/string/stringSet）。 */
@Serializable
internal data class PrefEntrySnapshot(
    val key: String,
    val type: String,
    val value: String = "",
)

/** 一个 SharedPreferences 文件的全量快照。 */
@Serializable
internal data class PrefFileSnapshot(
    val name: String,
    val entries: List<PrefEntrySnapshot> = emptyList(),
)

/** 配置文件或 DataStore 的二进制快照（base64）。 */
@Serializable
internal data class ConfigBlob(
    val path: String,
    val base64: String = "",
)

/**
 * 全量配置快照：把「用户可设置、非源码内置」的东西全部收进来。
 *
 * 设计原则（导出与导入共用同一份白名单，杜绝单边遗漏）：
 * - SharedPreferences：逐键读写，导入后立即生效（同一进程内实例缓存同步更新）。
 * - DataStore preferences_pb：文件级二进制快照，写回后需要重启应用才生效（DataStore 有内存缓存）。
 * - files 下配置 JSON：文件级快照，写回后立即生效。
 *
 * 刻意排除：WebViewChromiumPrefs、ActivityThread.IDS（系统）、AwOriginVisitLoggerPrefs（访问日志）、
 * accessibility_protection / gatta_root_access（设备授权状态，跨设备无意义）、
 * io.gatta.core_preferences（调试开关）、terminal-daemons.json（运行时守护列表）。
 */
internal object AppConfigSnapshotRepository {
    private val json = Json { ignoreUnknownKeys = true }
    private val stringListSerializer = ListSerializer(String.serializer())

    val PREF_FILES: List<String> = listOf(
        "gatta_prefs",
        "gatta_agent_preferences",
        "gatta_enhancement_ui_history",
        "gatta_pet",
        "gatta_gifts",
        "gatta_mcp_secrets",
        "gatta_speech_secrets",
        "gatta_web_tools_secrets",
        "gatta_roleplay",
        "gatta_core_resume",
        "gatta_ui_skeleton",
        "gatta_execution_notifications",
        "agent_collab_store",
        "instrument_surface_prefs",
        "gatta_core_onboarding_prefs",
        "skill_scope",
        "truck_coach",
        "truck_sim_prefs",
    )

    val DATASTORE_FILES: List<String> = listOf(
        "gatta_settings.preferences_pb",
        "eigenflux_credentials.preferences_pb",
        "eigenflux_loop.preferences_pb",
    )

    /** 含密钥的落点：includeSecrets=false 时必须整份跳过，否则「不含密钥导出」会把密钥写出去。 */
    val SECRET_PREF_FILES: Set<String> = setOf(
        "gatta_mcp_secrets",
        "gatta_speech_secrets",
        "gatta_web_tools_secrets",
    )

    val SECRET_DATASTORE_FILES: Set<String> = setOf(
        "eigenflux_credentials.preferences_pb",
    )

    val CONFIG_FILES: List<String> = listOf(
        "dot_matrix_studio_v2.json",
        "hook-scripts.json",
        "probe-rules.json",
        "self-drive.json",
        "emotion-state.json",
    )

    // ---------------------------------------------------------------- prefs

    fun exportPrefs(context: Context, includeSecrets: Boolean = true): List<PrefFileSnapshot> {
        val app = context.applicationContext
        return PREF_FILES.mapNotNull { name ->
            if (!includeSecrets && name in SECRET_PREF_FILES) return@mapNotNull null
            val prefs = app.getSharedPreferences(name, Context.MODE_PRIVATE)
            val entries = prefs.all.entries.mapNotNull { (key, raw) ->
                encodeEntry(key, raw)
            }
            PrefFileSnapshot(name = name, entries = entries)
        }
    }

    private fun encodeEntry(key: String, raw: Any?): PrefEntrySnapshot? = when (raw) {
        null -> null
        is Boolean -> PrefEntrySnapshot(key, "boolean", raw.toString())
        is Int -> PrefEntrySnapshot(key, "int", raw.toString())
        is Long -> PrefEntrySnapshot(key, "long", raw.toString())
        is Float -> PrefEntrySnapshot(key, "float", raw.toString())
        is String -> PrefEntrySnapshot(key, "string", raw)
        is Set<*> -> PrefEntrySnapshot(
            key,
            "stringSet",
            json.encodeToString(stringListSerializer, raw.map { it.toString() }),
        )
        else -> null
    }

    /** 清空目标 prefs 后按快照重建，避免旧键残留造成「导入了但值不对」。 */
    fun restorePrefs(context: Context, snapshots: List<PrefFileSnapshot>) {
        val app = context.applicationContext
        snapshots.forEach { snapshot ->
            if (snapshot.name !in PREF_FILES) return@forEach
            val prefs = app.getSharedPreferences(snapshot.name, Context.MODE_PRIVATE)
            val editor = prefs.edit()
            editor.clear()
            snapshot.entries.forEach { entry ->
                when (entry.type) {
                    "boolean" -> editor.putBoolean(entry.key, entry.value.toBooleanStrictOrNull() ?: false)
                    "int" -> editor.putInt(entry.key, entry.value.toIntOrNull() ?: 0)
                    "long" -> editor.putLong(entry.key, entry.value.toLongOrNull() ?: 0L)
                    "float" -> editor.putFloat(entry.key, entry.value.toFloatOrNull() ?: 0f)
                    "string" -> editor.putString(entry.key, entry.value)
                    "stringSet" -> {
                        val decoded = runCatching {
                            json.decodeFromString(stringListSerializer, entry.value)
                        }.getOrNull().orEmpty()
                        editor.putStringSet(entry.key, decoded.toSet())
                    }
                }
            }
            editor.apply()
        }
    }

    // ------------------------------------------------------------ datastore

    private fun datastoreDir(context: Context) = File(context.applicationContext.filesDir, "datastore")

    fun exportDatastore(context: Context, includeSecrets: Boolean = true): List<ConfigBlob> {
        val dir = datastoreDir(context)
        return DATASTORE_FILES.mapNotNull { name ->
            if (!includeSecrets && name in SECRET_DATASTORE_FILES) return@mapNotNull null
            val file = File(dir, name)
            if (!file.isFile) return@mapNotNull null
            runCatching {
                ConfigBlob(name, Base64.encodeToString(file.readBytes(), Base64.NO_WRAP))
            }.getOrNull()
        }
    }

    fun restoreDatastore(context: Context, blobs: List<ConfigBlob>) {
        val dir = datastoreDir(context)
        if (!dir.exists()) dir.mkdirs()
        blobs.forEach { blob ->
            if (blob.path !in DATASTORE_FILES) return@forEach
            val bytes = runCatching { Base64.decode(blob.base64, Base64.NO_WRAP) }.getOrNull() ?: return@forEach
            val target = File(dir, blob.path)
            runCatching {
                target.parentFile?.mkdirs()
                target.writeBytes(bytes)
            }
        }
    }

    // ---------------------------------------------------------- config files

    fun exportFiles(context: Context): List<ConfigBlob> {
        val dir = context.applicationContext.filesDir
        return CONFIG_FILES.mapNotNull { name ->
            val file = File(dir, name)
            if (!file.isFile) return@mapNotNull null
            runCatching {
                ConfigBlob(name, Base64.encodeToString(file.readBytes(), Base64.NO_WRAP))
            }.getOrNull()
        }
    }

    fun restoreFiles(context: Context, blobs: List<ConfigBlob>) {
        val dir = context.applicationContext.filesDir
        blobs.forEach { blob ->
            if (blob.path !in CONFIG_FILES) return@forEach
            val bytes = runCatching { Base64.decode(blob.base64, Base64.NO_WRAP) }.getOrNull() ?: return@forEach
            val target = File(dir, blob.path)
            runCatching {
                target.parentFile?.mkdirs()
                target.writeBytes(bytes)
            }
        }
    }

    /** DataStore 写回后是否需要重启应用才能让设置生效。 */
    fun datastoreNeedsRestart(blobs: List<ConfigBlob>): Boolean = blobs.any { it.path in DATASTORE_FILES }
}
