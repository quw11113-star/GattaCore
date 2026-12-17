package io.gatta.core.data.repository.backup

import android.content.Context
import android.content.SharedPreferences
import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** Explicit-key SharedPreferences adapter. Unknown keys are never exported or restored. */
internal open class StructuredPreferencesSection(
    override val id: String,
    private val prefsName: String,
    private val allowedKeys: Set<String>,
    private val allowedPrefixes: Set<String> = emptySet(),
    override val personalSensitive: Boolean = false,
    override val dependencies: Set<String> = emptySet(),
) : BackupSectionProvider {
    override val schemaVersion = 1
    override val supportedModes = setOf(BackupMode.FULL, BackupMode.SETTINGS_ONLY, BackupMode.PERSONAL_DATA)
    private val json = Json { encodeDefaults = true; ignoreUnknownKeys = false }
    private fun prefs(context: Context): SharedPreferences = context.applicationContext.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
    private fun allowed(key: String) = key in allowedKeys || allowedPrefixes.any(key::startsWith)
    override suspend fun estimateBytes(context: Context) = prefs(context).all.filterKeys(::allowed).toString().length.toLong()
    override suspend fun export(export: BackupExportContext, targetDirectory: File) {
        val values = prefs(export.context).all.filterKeys(::allowed).mapValues { (_, value) ->
            when (value) {
                is Boolean -> JsonPrimitive(value)
                is Int -> JsonPrimitive(value)
                is Long -> JsonPrimitive(value)
                is Float -> JsonPrimitive(value)
                is String -> JsonPrimitive(value)
                is Set<*> -> JsonArray(value.filterIsInstance<String>().sorted().map { JsonPrimitive(it) })
                else -> null
            }
        }.filterValues { it != null }.mapValues { it.value!! }
        File(targetDirectory, "values.json").writeText(JsonObject(values).toString(), Charsets.UTF_8)
    }
    override suspend fun validate(context: Context, sourceDirectory: File, manifest: BackupSectionManifest) {
        require(manifest.files.size == 1 && manifest.files.single().path.endsWith("/values.json"))
        val obj = Json.parseToJsonElement(BackupFiles.resolveInside(sourceDirectory, manifest.files.single().path).readText()).jsonObject
        require(obj.keys.all(::allowed))
    }
    override suspend fun prepareImport(context: Context, sourceDirectory: File, manifest: BackupSectionManifest): PreparedBackupSection {
        val file = BackupFiles.resolveInside(sourceDirectory, manifest.files.single().path)
        val target = prefs(context)
        val old = target.all.filterKeys(::allowed)
        val values = Json.parseToJsonElement(file.readText()).jsonObject
        return object : PreparedBackupSection {
            var committed = false
            override suspend fun commit() {
                val edit = target.edit()
                target.all.keys.filter(::allowed).forEach(edit::remove)
                values.forEach { (key, value) ->
                    when (value) {
                        is JsonArray -> edit.putStringSet(key, value.map { it.jsonPrimitive.content }.toSet())
                        is JsonPrimitive -> when {
                            value.isString -> edit.putString(key, value.content)
                            value.content == "true" || value.content == "false" -> edit.putBoolean(key, value.content.toBoolean())
                            value.content.toLongOrNull() != null -> edit.putLong(key, value.content.toLong())
                            else -> error("unsupported preference value")
                        }
                        else -> error("unsupported preference value")
                    }
                }
                require(edit.commit())
                committed = true
            }
            override suspend fun rollback(cause: Throwable) {
                if (!committed) return
                val edit = target.edit(); target.all.keys.filter(::allowed).forEach(edit::remove)
                old.forEach { (key, value) -> when (value) {
                    is Boolean -> edit.putBoolean(key, value); is Int -> edit.putInt(key, value)
                    is Long -> edit.putLong(key, value); is Float -> edit.putFloat(key, value)
                    is String -> edit.putString(key, value); is Set<*> -> edit.putStringSet(key, value.filterIsInstance<String>().toSet())
                } }; edit.commit()
            }
        }
    }
}

internal class PermissionPreferencesSection : StructuredPreferencesSection(
    id = "gatta-core.permissions",
    prefsName = "gatta_core_permissions",
    allowedKeys = setOf("audit:last_time", "audit:last_action", "audit:last_extension", "audit:last_capability", "audit:last_permissions", "audit:last_granted"),
    allowedPrefixes = setOf("grant:"),
    personalSensitive = true,
)

internal class MetadataOnlySection(
    override val id: String,
    private val reason: String,
) : BackupSectionProvider {
    override val schemaVersion = 1
    override val supportedModes = BackupMode.entries.toSet()
    override val exportableWithoutEncryption = true
    override val omissionReason: String get() = reason
    override suspend fun estimateBytes(context: Context) = 0L
    override suspend fun export(export: BackupExportContext, targetDirectory: File) = Unit
    override suspend fun validate(context: Context, sourceDirectory: File, manifest: BackupSectionManifest) = require(manifest.files.isEmpty())
    override suspend fun prepareImport(context: Context, sourceDirectory: File, manifest: BackupSectionManifest): PreparedBackupSection = error(reason)
    override fun requiresRelogin() = true
}
