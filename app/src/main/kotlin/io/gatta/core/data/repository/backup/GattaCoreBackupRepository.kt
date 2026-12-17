package io.gatta.core.data.repository.backup

import android.content.Context
import io.gatta.core.core.AndroidAgentLogger
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.BufferedInputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlinx.serialization.json.Json

internal class GattaCoreBackupException(message: String, cause: Throwable? = null) : IllegalArgumentException(message, cause)

internal object GattaCoreBackupRepository {
    private val SHA256_PATTERN = Regex("[0-9a-f]{64}")
    private val json = Json { encodeDefaults = true; ignoreUnknownKeys = false; explicitNulls = false }

    suspend fun export(
        context: Context,
        output: OutputStream,
        mode: BackupMode = BackupMode.FULL,
        includeSecrets: Boolean = false,
    ): io.gatta.core.data.repository.GattaBackupSummary {
        val root = File(context.cacheDir, "gatta_core_backup_export_${System.nanoTime()}")
        val zipFile = File(context.cacheDir, "gatta_core_backup_${System.nanoTime()}.zip")
        // 分阶段记录日志。
        // 之前导出中途被系统杀掉时只留下一个 0 字节文件，日志里没有任何线索，
        // 无法判断是卡在打包、写盘还是回读校验。加上阶段标记后，
        // 下次出问题可以直接从最后一条日志定位断点。
        var stage = "init"
        val startedAt = System.currentTimeMillis()
        try {
            require(root.mkdirs()) { "Unable to create backup staging directory" }
            AndroidAgentLogger.debug { "backup export: staging created mode=$mode" }
            stage = "collect-sections"
            val registry = defaultRegistry()
            val exported = mutableListOf<BackupSectionManifest>()
            val omissions = mutableListOf<String>()
            for (provider in registry.ordered()) {
                if (mode !in provider.supportedModes) continue
                val sectionDir = File(root, provider.id)
                require(sectionDir.mkdirs())
                // 默认仍按「不含密钥」导出；只有用户在界面上显式勾选后才明文放行。
                if (!provider.exportableWithoutEncryption && !includeSecrets) {
                    omissions += "${provider.id}:contains secrets; omitted because 'include secrets' was not selected"
                    continue
                }
                provider.omissionReason?.let { omissions += "${provider.id}:$it" }
                provider.export(BackupExportContext(context, mode, includeSensitive = includeSecrets), sectionDir)
                val files = sectionDir.walkTopDown().filter { it.isFile }.map { file ->
                    val path = root.toPath().relativize(file.toPath()).toString().replace(File.separatorChar, '/')
                    BackupFileManifest(BackupFiles.requireSafeRelativePath(path), file.length(), BackupFiles.sha256(file))
                }.sortedBy { it.path }.toList()
                if (files.isEmpty() && provider.required) throw GattaCoreBackupException("Required backup section is empty: ${provider.id}")
                exported += BackupSectionManifest(provider.id, provider.schemaVersion, provider.dependencies.sorted(), provider.required, provider.sensitive, false, files)
            }
            val manifest = BackupManifest(
                coreApi = 1,
                appVersion = runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "unknown" }.getOrDefault("unknown"),
                createdAt = System.currentTimeMillis(),
                mode = mode,
                sections = exported,
                omissions = omissions,
            )
            FileOutputStream(zipFile).use { raw ->
                // ZipOutputStream 关闭时会连带关闭底层 FileOutputStream，
                // 之后对 raw.fd 做 sync 就是 EBADF（SyncFailedException），
                // 导出必然卡在 fsync-zip、目标文件留 0 字节。
                // 用不关闭底层的包装，既让 ZipOutputStream 正常写 EOCD / 释放 Deflater，
                // 又保住 FD 供随后的 fsync 使用。
                val nonClosingRaw = object : java.io.FilterOutputStream(raw) {
                    override fun write(b: ByteArray, off: Int, len: Int) {
                        out.write(b, off, len)
                    }

                    override fun close() {
                        out.flush()
                    }
                }
                ZipOutputStream(nonClosingRaw).use { zip ->
                stage = "write-manifest"
                zip.putNextEntry(ZipEntry("manifest.json"))
                zip.write(json.encodeToString(BackupManifest.serializer(), manifest).toByteArray(Charsets.UTF_8))
                zip.closeEntry()
                var entries = 1
                var total = 0L
                stage = "write-entries"
                exported.flatMap { it.files }.sortedBy { it.path }.forEach { fileManifest ->
                    require(++entries <= BackupLimits.MAX_ENTRIES)
                    val file = BackupFiles.resolveInside(root, fileManifest.path)
                    require(file.length() == fileManifest.size && file.length() <= BackupLimits.MAX_ENTRY_BYTES)
                    total += file.length()
                    require(total <= BackupLimits.MAX_TOTAL_BYTES)
                    zip.putNextEntry(ZipEntry(fileManifest.path))
                    FileInputStream(file).use { it.copyTo(zip) }
                    zip.closeEntry()
                }
                }
                stage = "fsync-zip"
                raw.fd.sync()
            }
            // 写盘前就地自检：不再依赖 SAF 对刚建好的 URI 立即回读（部分 ROM / 云盘会失败）。
            stage = "verify-zip"
            FileInputStream(zipFile).use { inspect(context, it) }
            stage = "copy-to-target"
            FileInputStream(zipFile).use { it.copyTo(output) }
            output.flush()
            AndroidAgentLogger.info(
                "backup export done: sections=${exported.size} bytes=${zipFile.length()} " +
                    "elapsed=${System.currentTimeMillis() - startedAt}ms",
            )
            return io.gatta.core.data.repository.GattaBackupSummary(0, 0, 0, 0, 0)
        } catch (failure: Throwable) {
            // 失败时把阶段和原因一并记下：0 字节文件的排查全靠这一条。
            AndroidAgentLogger.error(
                "backup export failed at stage=$stage after ${System.currentTimeMillis() - startedAt}ms",
                failure,
            )
            throw failure
        } finally {
            BackupFiles.deleteQuietly(root)
            BackupFiles.deleteQuietly(zipFile)
        }
    }

    suspend fun import(context: Context, input: InputStream): io.gatta.core.data.repository.GattaBackupSummary {
        val buffered = if (input is BufferedInputStream) input else BufferedInputStream(input)
        buffered.mark(16)
        val probe = ByteArray(16)
        val probeLength = buffered.read(probe)
        val first = probe.take(probeLength.coerceAtLeast(0)).firstOrNull { !it.toInt().toChar().isWhitespace() }
        buffered.reset()
        if (probeLength <= 0) throw GattaCoreBackupException("备份文件为空，请重新导出")
        if (first?.toInt() == '{'.code) return io.gatta.core.data.repository.GattaBackupRepository.import(context, buffered)
        val root = File(context.cacheDir, "gatta_core_backup_import_${System.nanoTime()}")
        try {
            require(root.mkdirs())
            extract(buffered, root)
            val staged = stageAndValidate(root, context)
            val manifest = staged.manifest
            val registry = staged.registry
            val plan = importPlan(manifest, registry)
            require(plan.canCommit) { "Import plan contains unsafe conflicts or incompatible sections" }
            val ordered = staged.ordered
            val prepared = mutableListOf<PreparedBackupSection>()
            try {
                ordered.filter { provider ->
                    val item = plan.items.first { it.sectionId == provider.id }
                    item.disposition == ImportDisposition.RESTORE ||
                        (item.disposition == ImportDisposition.RELOGIN_REQUIRED &&
                            manifest.sections.firstOrNull { it.id == provider.id }?.files?.isNotEmpty() == true)
                }.forEach { provider ->
                    val section = manifest.sections.first { it.id == provider.id }
                    prepared += provider.prepareImport(context, root, section)
                }
                prepared.forEach { it.commit() }
            } catch (failure: Throwable) {
                prepared.asReversed().forEach { runCatching { it.rollback(failure) } }
                throw failure
            } finally {
                prepared.forEach { runCatching { it.cleanup() } }
            }
            return io.gatta.core.data.repository.GattaBackupSummary(0, 0, 0, 0, 0)
        } finally {
            BackupFiles.deleteQuietly(root)
        }
    }

    suspend fun inspect(context: Context, input: InputStream): ImportPlan {
        val buffered = if (input is BufferedInputStream) input else BufferedInputStream(input)
        buffered.mark(16)
        val probe = ByteArray(16)
        val n = buffered.read(probe)
        val first = probe.take(n.coerceAtLeast(0)).firstOrNull { !it.toInt().toChar().isWhitespace() }
        buffered.reset()
        if (n <= 0) throw GattaCoreBackupException("备份文件为空，请重新导出")
        if (first?.toInt() == '{'.code) {
            val summary = io.gatta.core.data.repository.GattaBackupRepository.inspect(context, buffered)
            return ImportPlan(
                legacy = true,
                items = listOf(
                    ImportPlanItem(
                        "gatta.legacy-data",
                        ImportDisposition.RESTORE,
                        "旧 Gatta Core JSON：${summary.conversationCount} 个会话、${summary.messageCount} 条消息、${summary.characterCount} 个角色",
                    )
                ),
            )
        }
        val root = File(context.cacheDir, "gatta_core_backup_plan_${System.nanoTime()}")
        return try {
            require(root.mkdirs())
            extract(buffered, root)
            val staged = stageAndValidate(root, context)
            importPlan(staged.manifest, staged.registry)
        } finally { BackupFiles.deleteQuietly(root) }
    }

    private data class StagedV2(
        val root: File,
        val manifest: BackupManifest,
        val registry: BackupSectionRegistry,
        val ordered: List<BackupSectionProvider>,
    )

    private suspend fun stageAndValidate(root: File, context: Context): StagedV2 {
        val manifestFile = File(root, "manifest.json")
        if (!manifestFile.isFile) {
            throw GattaCoreBackupException("备份文件为空、损坏，或缺少 manifest.json")
        }
        if (manifestFile.length() !in 1..BackupLimits.MAX_MANIFEST_BYTES) {
            throw GattaCoreBackupException("备份清单为空或超过大小限制")
        }
        val manifest = runCatching {
            json.decodeFromString<BackupManifest>(manifestFile.readText(Charsets.UTF_8))
        }.getOrElse { failure ->
            throw GattaCoreBackupException("备份清单格式无效", failure)
        }
        require(manifest.format == BackupManifest.FORMAT && manifest.schemaVersion == BackupManifest.SCHEMA_VERSION)
        require(manifest.sections.size <= BackupLimits.MAX_SECTIONS)
        require(manifest.sections.map { it.id }.distinct().size == manifest.sections.size)
        val declaredPaths = manifest.sections.flatMap { section ->
            require(section.files.size <= BackupLimits.MAX_ENTRIES)
            section.files.map { BackupFiles.requireSafeRelativePath(it.path) }
        }
        require(declaredPaths.distinct().size == declaredPaths.size)
        val actual = root.walkTopDown().filter { it.isFile && it.name != "manifest.json" }
            .map { root.toPath().relativize(it.toPath()).toString().replace(File.separatorChar, '/') }.toSet()
        require(actual == declaredPaths.toSet()) { "ZIP payload does not match manifest" }
        val registry = defaultRegistry()
        val selected = manifest.sections.mapTo(linkedSetOf()) { it.id }
        val ordered = registry.ordered(selected)
        manifest.sections.forEach { section ->
            section.files.forEach { file ->
                require(SHA256_PATTERN.matches(file.sha256)) { "Invalid SHA-256 for ${file.path}" }
                val path = BackupFiles.resolveInside(root, file.path)
                require(path.isFile && path.length() == file.size && path.length() <= BackupLimits.MAX_ENTRY_BYTES)
                require(BackupFiles.sha256(path) == file.sha256) { "SHA-256 mismatch for ${file.path}" }
            }
            val provider = registry.get(section.id) ?: if (section.required) error("Unknown required section: ${section.id}") else null
            if (provider != null) {
                require(section.schemaVersion <= provider.schemaVersion)
                require(section.dependencies.toSet() == provider.dependencies) { "Section dependency mismatch: ${section.id}" }
                provider.validate(context, root, section)
            }
        }
        return StagedV2(root, manifest, registry, ordered)
    }

    private fun importPlan(manifest: BackupManifest, registry: BackupSectionRegistry): ImportPlan =
        ImportPlan(false, manifest.sections.map { section ->
            val provider = registry.get(section.id)
            ImportPlanItem(section.id, when {
                provider == null && section.required -> ImportDisposition.INCOMPATIBLE
                provider == null -> ImportDisposition.SKIP
                provider.requiresRelogin() -> ImportDisposition.RELOGIN_REQUIRED
                else -> ImportDisposition.RESTORE
            }, when {
                section.id == "gatta.legacy-data" -> "credential-free legacy data with pre-import recovery snapshot"
                provider?.requiresRelogin() == true -> "metadata/credentials omitted; login required"
                else -> "schema ${section.schemaVersion}"
            })
        })

    private fun extract(input: InputStream, root: File) {
        val total = longArrayOf(0L); val seen = mutableSetOf<String>(); var count = 0
        ZipInputStream(input).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                require(++count <= BackupLimits.MAX_ENTRIES && !entry.isDirectory)
                if (entry.compressedSize > 0 && entry.size > entry.compressedSize * 1000L) error("ZIP bomb compression ratio")
                val path = BackupFiles.requireSafeRelativePath(entry.name)
                require(seen.add(path)) { "Duplicate ZIP path: $path" }
                val target = BackupFiles.resolveInside(root, path)
                target.parentFile?.mkdirs()
                FileOutputStream(target).use { out ->
                    val bounded = CountingLimitedInput(zip, BackupLimits.MAX_ENTRY_BYTES, total)
                    bounded.copyTo(out)
                }
                zip.closeEntry()
            }
        }
    }

    private fun defaultRegistry(): BackupSectionRegistry = BackupSectionRegistry().also {
        it.register(LegacyGattaBackupSection())
        it.register(GattaCoreFilesSection("gatta-core.extensions", "gatta-core/extensions"))
        it.register(GattaCoreFilesSection("gatta-core.user-model", "gatta-core/user-model", personalSensitive = true, allowedRelative = { it == "profile.json" || it == "evidence.jsonl" || it == "checkpoint" }))
        it.register(PermissionPreferencesSection())
        it.register(MetadataOnlySection("gatta-core.mcp", "MCP repository path is not present in this build; omitted"))
        it.register(MetadataOnlySection("gatta-core.provider-config", "Provider credentials/config are owned by Room and credential storage; omitted to avoid secret leakage"))
        it.register(GattaCoreFilesSection("appearance.background", "background", personalSensitive = true))
        it.register(SkillsBackupSection())
        // 用户自己积累的可配置内容：知识库、工作区文件、战役记录、漏洞库缓存。
        it.register(GattaCoreFilesSection("gatta.knowledge", "knowledge", personalSensitive = true))
        it.register(GattaCoreFilesSection("gatta.workspace", "terminal-user", personalSensitive = true))
        it.register(GattaCoreFilesSection("gatta.war-records", "war-records"))
        it.register(GattaCoreFilesSection("gatta.vulndb", "vulndb"))
        // EigenFlux 身份凭据：containsSecrets=true → 明文导出时会被自动跳过并记 omission；
        // 只有将来接入密码加密导出（PasswordBackupCryptoProvider）才会真正写进去。
        it.register(EigenFluxCredentialSection())
        // 注意：外观与阅读设置存放在 DataStore(Protobuf)，路径为
        // files/datastore/gatta_settings.preferences_pb，无法用
        // StructuredPreferencesSection(SharedPreferences) 承载。
        // 该部分备份需要单独的 DataStore 读取器，暂不在此注册，
        // 避免导出一个空文件在恢复时反向清空用户设置。
        it.register(StructuredPreferencesSection(
            id = "gatta.gifts",
            prefsName = "gatta_gifts",
            allowedKeys = setOf("proactive_enabled", "quiet_hours_enabled", "target_conversation_id", "roll_history"),
            personalSensitive = true,
        ))
    }
}
