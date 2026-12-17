package io.gatta.core.data.repository.backup

import android.content.Context
import io.gatta.core.core.AndroidAgentLogger
import java.io.File

internal class GattaCoreFilesSection(
    override val id: String,
    private val relativeRoot: String,
    override val personalSensitive: Boolean = false,
    override val dependencies: Set<String> = emptySet(),
    private val allowedRelative: (String) -> Boolean = { true },
) : BackupSectionProvider {
    override val schemaVersion = 1
    override val supportedModes = setOf(BackupMode.FULL, BackupMode.EXTENSIONS_ONLY, BackupMode.PERSONAL_DATA, BackupMode.SETTINGS_ONLY)
    private fun path(context: Context): File = File(context.filesDir, relativeRoot)
    override suspend fun estimateBytes(context: Context) = path(context).let { if (it.isFile) it.length() else it.walkTopDown().filter(File::isFile).sumOf(File::length) }
    override suspend fun export(export: BackupExportContext, targetDirectory: File) {
        val source = path(export.context)
        if (source.isFile) {
            // 单个文件读不了（例如曾被 root 写过、权限没回到应用 uid）不该让整份备份失败。
            runCatching { BackupFiles.copyBounded(source, File(targetDirectory, source.name)) }
                .onFailure { AndroidAgentLogger.warn("backup export skipped unreadable file: ${source.name} type=${it.javaClass.simpleName}") }
        } else if (source.isDirectory) source.walkTopDown().filter { it.isFile && !it.path.contains("/cache/") && !it.name.endsWith(".tmp") }.forEach {
            val rel = source.toPath().relativize(it.toPath()).toString().replace(File.separatorChar, '/')
            if (!allowedRelative(rel)) return@forEach
            runCatching { BackupFiles.copyBounded(it, BackupFiles.resolveInside(targetDirectory, rel)) }
                .onFailure { AndroidAgentLogger.warn("backup export skipped unreadable file: $rel type=${it.javaClass.simpleName}") }
        }
    }
    override suspend fun validate(context: Context, sourceDirectory: File, manifest: BackupSectionManifest) =
        manifest.files.forEach {
            val safe = BackupFiles.requireSafeRelativePath(it.path)
            require(allowedRelative(safe.substringAfter("/")))
        }
    override suspend fun prepareImport(context: Context, sourceDirectory: File, manifest: BackupSectionManifest): PreparedBackupSection =
        AtomicFileSection(id, { path(context) }, { path(context) }, personalSensitive, supportedModes, dependencies)
            .prepareImport(context, sourceDirectory, manifest)
}
