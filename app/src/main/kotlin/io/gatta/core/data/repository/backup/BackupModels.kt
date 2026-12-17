package io.gatta.core.data.repository.backup

import android.content.Context
import java.io.File
import kotlinx.serialization.Serializable

@Serializable
internal enum class BackupMode { FULL, SETTINGS_ONLY, PERSONAL_DATA, EXTENSIONS_ONLY }

@Serializable
internal data class BackupManifest(
    val format: String = FORMAT,
    val schemaVersion: Int = SCHEMA_VERSION,
    val coreApi: Int,
    val appVersion: String,
    val createdAt: Long,
    val deviceIndependent: Boolean = true,
    val mode: BackupMode,
    val sections: List<BackupSectionManifest>,
    val omissions: List<String> = emptyList(),
) {
    companion object {
        const val FORMAT = "gatta-core-backup"
        const val SCHEMA_VERSION = 2
    }
}

@Serializable
internal data class BackupSectionManifest(
    val id: String,
    val schemaVersion: Int,
    val dependencies: List<String> = emptyList(),
    val required: Boolean,
    val sensitive: Boolean,
    val encrypted: Boolean = false,
    val files: List<BackupFileManifest>,
)

@Serializable
internal data class BackupFileManifest(
    val path: String,
    val size: Long,
    val sha256: String,
)

@Serializable
internal data class BackupOmission(val sectionId: String, val reason: String)

internal enum class ImportDisposition { RESTORE, SKIP, CONFLICT, RELOGIN_REQUIRED, INCOMPATIBLE }

internal data class ImportPlanItem(
    val sectionId: String,
    val disposition: ImportDisposition,
    val detail: String,
)

internal data class ImportPlan(
    val legacy: Boolean,
    val items: List<ImportPlanItem>,
) {
    /** A plan containing conflicts/incompatibilities must be explicitly resolved before commit. */
    val canCommit: Boolean get() = items.none { it.disposition == ImportDisposition.INCOMPATIBLE || it.disposition == ImportDisposition.CONFLICT }
}

internal interface BackupCryptoProvider {
    val id: String
    fun encrypt(input: File, output: File)
    fun decrypt(input: File, output: File)
}

internal data class BackupExportContext(
    val context: Context,
    val mode: BackupMode,
    val includeSensitive: Boolean,
)

internal interface PreparedBackupSection {
    suspend fun commit()
    suspend fun rollback(cause: Throwable)
    suspend fun cleanup() = Unit
}

internal interface BackupSectionProvider {
    val id: String
    val schemaVersion: Int
    val dependencies: Set<String> get() = emptySet()
    /** True only for sections containing credentials/tokens or other secrets. */
    val containsSecrets: Boolean get() = false
    /** User data may be sensitive but is safe in plaintext when structurally filtered. */
    val personalSensitive: Boolean get() = false
    val exportableWithoutEncryption: Boolean get() = !containsSecrets
    val omissionReason: String? get() = null
    val sensitive: Boolean get() = containsSecrets || personalSensitive
    val required: Boolean get() = false
    val supportedModes: Set<BackupMode> get() = setOf(BackupMode.FULL)

    suspend fun estimateBytes(context: Context): Long
    suspend fun export(export: BackupExportContext, targetDirectory: File)
    suspend fun validate(context: Context, sourceDirectory: File, manifest: BackupSectionManifest)
    suspend fun prepareImport(context: Context, sourceDirectory: File, manifest: BackupSectionManifest): PreparedBackupSection
    fun requiresRelogin(): Boolean = false
}

internal object BackupLimits {
    const val MAX_ENTRIES = 4096
    const val MAX_SECTIONS = 128
    const val MAX_ENTRY_BYTES = 512L * 1024L * 1024L
    const val MAX_TOTAL_BYTES = 512L * 1024L * 1024L
    const val MAX_MANIFEST_BYTES = 2L * 1024L * 1024L
    const val MAX_PATH_LENGTH = 240
}
