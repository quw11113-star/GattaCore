package io.gatta.core.data.repository.backup

import android.content.Context
import java.io.File

internal class SkillsBackupSection : BackupSectionProvider {
    override val id = "skills.user"
    override val schemaVersion = 1
    override val supportedModes = setOf(BackupMode.FULL, BackupMode.EXTENSIONS_ONLY)
    private val builtinIds = setOf("self-improving-agent", "skill-creator", "skill-installer")
    private fun root(context: Context) = File(context.filesDir, "skills")
    private fun user(id: String) = id !in builtinIds && id.matches(Regex("[a-zA-Z0-9._-]{1,128}"))
    override suspend fun estimateBytes(context: Context) = root(context).walkTopDown().filter(File::isFile).sumOf(File::length)
    override suspend fun export(export: BackupExportContext, targetDirectory: File) {
        val source = root(export.context)
        if (!source.isDirectory) return
        source.listFiles().orEmpty().filter { it.isDirectory && user(it.name) }.forEach { skill ->
            skill.walkTopDown().filter { file ->
                file.isFile && !file.path.contains("/cache/") && !file.path.contains("/scripts/") &&
                    !file.path.contains("/evals/") && !file.name.endsWith(".log") &&
                    file.extension.lowercase() in setOf("md", "json", "txt", "yaml", "yml")
            }.forEach { file ->
                val rel = source.toPath().relativize(file.toPath()).toString().replace(File.separatorChar, '/')
                // 单个技能文件读不了不该让整份备份失败（例如曾被 root 写过、权限没回到应用 uid）。
                runCatching { BackupFiles.copyBounded(file, BackupFiles.resolveInside(targetDirectory, rel)) }
                    .onFailure { io.gatta.core.core.AndroidAgentLogger.warn("backup export skipped unreadable skill file: $rel type=${it.javaClass.simpleName}") }
            }
        }
    }
    override suspend fun validate(context: Context, sourceDirectory: File, manifest: BackupSectionManifest) {
        val prefix = "$id/"
        manifest.files.forEach {
            val path = BackupFiles.requireSafeRelativePath(it.path)
            val rel = path.removePrefix(prefix)
            require(rel != path) { "skill path outside $id" }
            val skillId = rel.substringBefore('/')
            require(user(skillId)) { "builtin or unsafe skill id: $skillId" }
        }
    }
    override suspend fun prepareImport(context: Context, sourceDirectory: File, manifest: BackupSectionManifest): PreparedBackupSection {
        if (manifest.files.isEmpty()) {
            return object : PreparedBackupSection {
                override suspend fun commit() = Unit
                override suspend fun rollback(cause: Throwable) = Unit
            }
        }

        val skillsRoot = root(context).canonicalFile
        val stagedRoot = File(context.cacheDir, "backup_skills_${System.nanoTime()}").canonicalFile
        require(stagedRoot.mkdirs()) { "unable to create staged skills root" }
        val prefix = "$id/"
        manifest.files.forEach { item ->
            val rel = item.path.removePrefix(prefix)
            require(rel != item.path) { "skill path outside $id" }
            BackupFiles.copyBounded(BackupFiles.resolveInside(sourceDirectory, item.path), BackupFiles.resolveInside(stagedRoot, rel))
        }
        return object : PreparedBackupSection {
            private val snapshots = mutableMapOf<String, File>()
            private val installed = mutableSetOf<String>()
            private var committed = false
            private var rollbackAttempted = false
            override suspend fun commit() {
                // 新机 / 新包名下 files/skills 可能不存在，renameTo 会直接失败。
                require(skillsRoot.isDirectory || skillsRoot.mkdirs()) { "unable to create skills root" }
                try {
                    stagedRoot.listFiles().orEmpty().filter { it.isDirectory && user(it.name) }.forEach { staged ->
                        val target = File(skillsRoot, staged.name).canonicalFile
                        require(target.parentFile == skillsRoot)
                        if (target.exists()) {
                            val snapshot = File(context.cacheDir, "backup_skill_snapshot_${staged.name}_${System.nanoTime()}")
                            require(target.renameTo(snapshot))
                            snapshots[staged.name] = snapshot
                        }
                        require(staged.renameTo(target)) { "unable to install user skill ${staged.name}" }
                        installed += staged.name
                    }
                    committed = true
                } catch (failure: Throwable) {
                    installed.forEach { id -> File(skillsRoot, id).deleteRecursively() }
                    snapshots.forEach { (id, snapshot) -> snapshot.renameTo(File(skillsRoot, id)) }
                    throw failure
                }
            }
            override suspend fun rollback(cause: Throwable) {
                if (!committed) return
                rollbackAttempted = true
                // Remove every directory installed by this restore, including previously absent skills.
                installed.forEach { id ->
                    val target = File(skillsRoot, id)
                    if (target.exists()) require(target.deleteRecursively())
                }
                snapshots.forEach { (id, snapshot) ->
                    require(snapshot.renameTo(File(skillsRoot, id))) { "unable to rollback user skill $id" }
                }
                committed = false
            }
            override suspend fun cleanup() {
                if (committed && !rollbackAttempted) snapshots.values.forEach(File::deleteRecursively)
                stagedRoot.deleteRecursively()
            }
        }
    }
}
