package io.gatta.core.data.repository.backup

import android.content.Context
import io.gatta.core.data.repository.GattaBackupRepository
import java.io.File
import java.io.FileInputStream

/**
 * Carries the existing Gatta JSON data inside Backup v2.
 *
 * The exported copy is credential-free. Import creates a private pre-import snapshot so a later
 * section failure can restore the previous Gatta data through the same proven legacy adapter.
 */
internal class LegacyGattaBackupSection : BackupSectionProvider {
    override val id = "gatta.legacy-data"
    override val schemaVersion = 4
    override val required = true
    override val supportedModes = setOf(BackupMode.FULL, BackupMode.PERSONAL_DATA)

    override suspend fun estimateBytes(context: Context) = 0L

    override suspend fun export(export: BackupExportContext, targetDirectory: File) {
        File(targetDirectory, "legacy.json").outputStream().use {
            GattaBackupRepository.export(export.context, it, includeSecrets = export.includeSensitive)
        }
    }

    override suspend fun validate(context: Context, sourceDirectory: File, manifest: BackupSectionManifest) {
        require(manifest.files.size == 1 && manifest.files[0].path.endsWith("/legacy.json"))
        FileInputStream(BackupFiles.resolveInside(sourceDirectory, manifest.files.single().path)).use {
            GattaBackupRepository.inspect(context, it)
        }
    }

    override suspend fun prepareImport(
        context: Context,
        sourceDirectory: File,
        manifest: BackupSectionManifest,
    ): PreparedBackupSection {
        val incoming = BackupFiles.resolveInside(sourceDirectory, manifest.files.single().path)
        val snapshot = File(context.cacheDir, "legacy_gatta_snapshot_${System.nanoTime()}.json")
        snapshot.outputStream().use { GattaBackupRepository.export(context, it, includeSecrets = true) }
        return object : PreparedBackupSection {
            private var commitStarted = false
            override suspend fun commit() {
                commitStarted = true
                FileInputStream(incoming).use { GattaBackupRepository.import(context, it) }
            }
            override suspend fun rollback(cause: Throwable) {
                if (!commitStarted || !snapshot.isFile) return
                FileInputStream(snapshot).use {
                    GattaBackupRepository.import(context, it, forgetCredentials = { _ -> })
                }
            }
            override suspend fun cleanup() {
                snapshot.delete()
            }
        }
    }
}
