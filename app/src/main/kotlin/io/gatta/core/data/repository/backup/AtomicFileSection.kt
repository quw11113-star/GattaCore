package io.gatta.core.data.repository.backup

import android.content.Context
import java.io.File

/** Stages a user-owned tree and keeps a recovery snapshot until installation succeeds. */
internal class AtomicFileSection(
    override val id: String,
    private val sourceRoot: (Context) -> File,
    private val targetRoot: (Context) -> File,
    override val personalSensitive: Boolean = false,
    override val supportedModes: Set<BackupMode> = setOf(BackupMode.FULL),
    override val dependencies: Set<String> = emptySet(),
) : BackupSectionProvider {
    override val schemaVersion = 1
    override suspend fun estimateBytes(context: Context) = sourceRoot(context).walkTopDown().filter { it.isFile }.sumOf { it.length() }
    override suspend fun export(export: BackupExportContext, targetDirectory: File) {
        val source = sourceRoot(export.context)
        if (!source.exists()) return
        if (source.isFile) BackupFiles.copyBounded(source, File(targetDirectory, source.name))
        else source.walkTopDown().filter { it.isFile && !it.path.contains("/cache/") && !it.name.endsWith(".tmp") }.forEach { file ->
            val relative = source.toPath().relativize(file.toPath()).toString().replace(File.separatorChar, '/')
            BackupFiles.copyBounded(file, BackupFiles.resolveInside(targetDirectory, relative))
        }
    }
    override suspend fun validate(context: Context, sourceDirectory: File, manifest: BackupSectionManifest) =
        manifest.files.forEach { BackupFiles.requireSafeRelativePath(it.path) }
    override suspend fun prepareImport(context: Context, sourceDirectory: File, manifest: BackupSectionManifest): PreparedBackupSection {
        if (manifest.files.isEmpty()) {
            return object : PreparedBackupSection {
                override suspend fun commit() = Unit
                override suspend fun rollback(cause: Throwable) = Unit
            }
        }

        val root = targetRoot(context).canonicalFile
        // 新手机 / 改包名全新安装时，父目录可能还不存在：
        // 直接 getFileStore(parent) 会抛 NoSuchFileException，renameTo 也没地方落。
        val parent = requireNotNull(root.parentFile) { "target root has no parent for $id" }
        require(parent.isDirectory || parent.mkdirs()) { "unable to create parent dir for $id" }

        val staging = File(context.cacheDir, "backup_restore_${id.replace('.', '_')}_${System.nanoTime()}").canonicalFile
        val snapshot = File(context.cacheDir, "backup_snapshot_${id.replace('.', '_')}_${System.nanoTime()}").canonicalFile
        // 空分区导出时 staging 不会被创建，commit 里的 renameTo 必返 false。
        require(staging.mkdirs()) { "unable to create staging dir for $id" }

        val targetStore = java.nio.file.Files.getFileStore(parent.toPath())
        val stagingStore = java.nio.file.Files.getFileStore(staging.parentFile.toPath())
        require(targetStore == stagingStore) { "target and staging must share a filesystem" }
        val prefix = "$id/"
        manifest.files.forEach { item ->
            val rel = item.path.removePrefix(prefix)
            require(rel != item.path) { "section path outside $id" }
            BackupFiles.copyBounded(BackupFiles.resolveInside(sourceDirectory, item.path), BackupFiles.resolveInside(staging, rel))
        }
        return object : PreparedBackupSection {
            private var committed = false
            private var snapshotCreated = false
            private var installed = false
            private var rollbackAttempted = false
            override suspend fun commit() {
                if (root.exists()) {
                    require(root.renameTo(snapshot)) { "unable to create recovery snapshot for $id" }
                    snapshotCreated = true
                }
                try {
                    require(staging.renameTo(root)) { "unable to install staged section $id" }
                    installed = true
                    committed = true
                } catch (failure: Throwable) {
                    if (snapshotCreated && !root.exists()) require(snapshot.renameTo(root)) { "unable to restore snapshot for $id" }
                    throw failure
                }
            }
            override suspend fun rollback(cause: Throwable) {
                if (!committed) return
                rollbackAttempted = true
                if (installed && root.exists()) require(root.deleteRecursively())
                if (snapshotCreated) require(snapshot.renameTo(root)) { "unable to rollback section $id" }
                installed = false
                committed = false
            }
            override suspend fun cleanup() {
                staging.deleteRecursively()
                // A failed rollback must preserve the only recovery snapshot for manual repair.
                if (committed && !rollbackAttempted && snapshot.exists()) snapshot.deleteRecursively()
            }
        }
    }
}
