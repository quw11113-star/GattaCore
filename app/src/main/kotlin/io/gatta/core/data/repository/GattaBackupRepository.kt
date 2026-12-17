package io.gatta.core.data.repository

import android.content.Context
import androidx.room.withTransaction
import io.gatta.core.data.db.ConversationContextCheckpointEntity
import io.gatta.core.data.db.ConversationEntity
import io.gatta.core.data.db.ConversationMessageEntity
import io.gatta.core.data.db.ConversationStateEntity
import io.gatta.core.data.db.GattaDatabase
import io.gatta.core.data.db.ProviderEntity
import io.gatta.core.data.db.ProviderModelEntity
import io.gatta.core.data.db.ProviderWithModelsSeed
import io.gatta.core.data.datastore.SettingsDataStore
import io.gatta.core.data.model.ProviderAuthModes
import io.gatta.core.core.AndroidAgentLogger
import io.gatta.core.core.safeLogType
import io.gatta.core.core.safeStackTrace
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.nullable
import kotlinx.serialization.builtins.serializer
import android.util.Base64
import java.io.File
import java.io.InputStream
import java.io.OutputStream

/** Gatta 用户数据备份；旧备份没有角色字段时保留设备上的角色库。 */
@Serializable
internal data class GattaBackupDocument(
    val format: String = FORMAT,
    val schemaVersion: Int = SCHEMA_VERSION,
    val exportedAt: Long,
    val providers: List<GattaBackupProvider> = emptyList(),
    val catalogRevision: Int = 0,
    val selectedProviderId: String? = null,
    val selectedModelId: String? = null,
    val conversations: List<ConversationEntity> = emptyList(),
    val messages: List<ConversationMessageEntity> = emptyList(),
    val contextCheckpoints: List<ConversationContextCheckpointEntity> = emptyList(),
    val conversationState: ConversationStateEntity? = null,
    val memoryMd: String = "",
    val roleplay: CharacterBackupData? = null,
    // schemaVersion 5 起：全量用户配置（SharedPreferences / DataStore / files 配置 JSON / MCP / 技能注册表）
    val prefs: List<PrefFileSnapshot> = emptyList(),
    val datastoreBlobs: List<ConfigBlob> = emptyList(),
    val configFiles: List<ConfigBlob> = emptyList(),
    val mcpServers: List<McpServerSnapshot> = emptyList(),
    val skills: List<SkillRegistrySnapshot> = emptyList(),
    /** 知识库：files/knowledge 下的整棵文件树（相对路径 + base64）。 */
    val knowledgeFiles: List<ConfigBlob> = emptyList(),
) {
    companion object {
        const val FORMAT = "eta-backup"
        // 旧版会把未知原生 Provider 当作 OpenAI-compatible，必须通过备份版本阻止错误恢复。
        const val SCHEMA_VERSION = 5
    }
}

@Serializable
internal data class GattaBackupProvider(
    val provider: ProviderEntity,
    val models: List<ProviderModelEntity> = emptyList(),
)

internal data class GattaBackupSummary(
    val providerCount: Int,
    val modelCount: Int,
    val conversationCount: Int,
    val messageCount: Int,
    val memoryBytes: Int,
    val characterCount: Int = 0,
)

internal class GattaBackupException(message: String, cause: Throwable? = null) :
    IllegalArgumentException(message, cause)

internal object GattaBackupRepository {
    private const val EXPORT_PAGE_SIZE = 64

    suspend fun export(
        context: Context,
        output: OutputStream,
        includeSecrets: Boolean = true,
    ): GattaBackupSummary = withContext(Dispatchers.IO) {
        var phase = "prepare_export"
        try {
            val appContext = context.applicationContext
            CharacterRepository.initialize(appContext)
            val database = GattaDatabase.get(appContext)
            val settings = SettingsDataStore.settings()
            val catalogRevision = SettingsDataStore.officialModelCatalogRevision()
            GattaBackupJsonStreams.export(appContext, output, onPhase = { phase = it }) { writer ->
                database.withTransaction {
                    val dao = database.conversationDao()
                    val providers = database.providerDao().providers().map {
                        GattaBackupProvider(
                            if (includeSecrets) it.provider.withoutOAuthSecrets()
                            else it.provider.withoutAllBackupSecrets(),
                            it.models,
                        )
                    }
                    val memory = AgentMemoryRepository.snapshot().content
                    writer.value("format", String.serializer(), GattaBackupDocument.FORMAT)
                    writer.value("schemaVersion", Int.serializer(), GattaBackupDocument.SCHEMA_VERSION)
                    writer.value("exportedAt", Long.serializer(), System.currentTimeMillis())
                    writer.value("providers", ListSerializer(GattaBackupProvider.serializer()), providers)
                    writer.value("catalogRevision", Int.serializer(), catalogRevision)
                    writer.value("selectedProviderId", String.serializer().nullable, settings.selectedProviderId)
                    writer.value("selectedModelId", String.serializer().nullable, settings.selectedModelId)
                    writer.value("conversationState", ConversationStateEntity.serializer().nullable, dao.state())
                    writer.value("memoryMd", String.serializer(), memory)
                    val boundAvatars = linkedMapOf<String, String?>()
                    var conversationCount = 0
                    var messageCount = 0
                    phase = "export_conversations"
                    writer.beginArray(GattaBackupJsonStreams.CONVERSATIONS)
                    exportRows({ dao.conversationEntityRowsPage(EXPORT_PAGE_SIZE, it) }) { raw ->
                        val row = dao.restoreConversation(raw)
                        writer.record(ConversationEntity.serializer(), row)
                        CharacterBackupTransfer.avatarReference(row)?.let { (id, avatar) ->
                            if (id !in boundAvatars) boundAvatars[id] = avatar
                        }
                        conversationCount++
                    }
                    writer.endArray()
                    phase = "export_messages"
                    writer.beginArray(GattaBackupJsonStreams.MESSAGES)
                    exportRows({ dao.allMessageRowsPage(EXPORT_PAGE_SIZE, it) }) { raw ->
                        writer.record(ConversationMessageEntity.serializer(), dao.restoreMessage(raw))
                        messageCount++
                    }
                    writer.endArray()
                    phase = "export_checkpoints"
                    writer.beginArray(GattaBackupJsonStreams.CHECKPOINTS)
                    exportRows({ dao.contextCheckpointRowsPage(EXPORT_PAGE_SIZE, it) }) { raw ->
                        writer.record(ConversationContextCheckpointEntity.serializer(), dao.restoreCheckpoint(raw))
                    }
                    writer.endArray()
                    phase = "export_roleplay"
                    val roleplay = CharacterBackupTransfer.snapshot(appContext, boundAvatars)
                    writer.value("roleplay", CharacterBackupData.serializer().nullable, roleplay)
                    phase = "export_app_config"
                    val prefsSnapshot = AppConfigSnapshotRepository.exportPrefs(appContext, includeSecrets)
                    val datastoreBlobs = AppConfigSnapshotRepository.exportDatastore(appContext, includeSecrets)
                    val configFiles = AppConfigSnapshotRepository.exportFiles(appContext)
                    val mcpServers = database.mcpServerDao().servers().map(McpServerSnapshot::from)
                        .let { list ->
                            if (includeSecrets) list else list.map { it.copy(stdioEnvJson = "{}") }
                        }
                    val skills = database.skillDao().registryEntries().map(SkillRegistrySnapshot::from)
                    writer.value("prefs", ListSerializer(PrefFileSnapshot.serializer()), prefsSnapshot)
                    writer.value("datastoreBlobs", ListSerializer(ConfigBlob.serializer()), datastoreBlobs)
                    writer.value("configFiles", ListSerializer(ConfigBlob.serializer()), configFiles)
                    writer.value("mcpServers", ListSerializer(McpServerSnapshot.serializer()), mcpServers)
                    writer.value("skills", ListSerializer(SkillRegistrySnapshot.serializer()), skills)
                    writer.value("knowledgeFiles", ListSerializer(ConfigBlob.serializer()), collectKnowledge(appContext))
                    GattaBackupSummary(providers.size, providers.sumOf { it.models.size }, conversationCount,
                        messageCount, memory.toByteArray(Charsets.UTF_8).size, roleplay.characters.size)
                }
            }
        } catch (failure: Throwable) {
            logFailure("export", phase, failure)
            throw failure
        }
    }

    /** 知识库目录整棵树快照。 */
    private fun collectKnowledge(context: Context): List<ConfigBlob> {
        val root = File(context.applicationContext.filesDir, "knowledge")
        if (!root.isDirectory) return emptyList()
        return root.walkTopDown().filter { it.isFile && it.length() <= 32L * 1024L * 1024L }.map { file ->
            val rel = root.toPath().relativize(file.toPath()).toString().replace(File.separatorChar, '/')
            ConfigBlob(rel, Base64.encodeToString(file.readBytes(), Base64.NO_WRAP))
        }.toList()
    }

    /** 恢复知识库：按相对路径写回 files/knowledge，覆盖同名文件。 */
    private fun restoreKnowledge(context: Context, blobs: List<ConfigBlob>) {
        if (blobs.isEmpty()) return
        val root = File(context.applicationContext.filesDir, "knowledge")
        blobs.forEach { blob ->
            val rel = blob.path.replace('\\', '/').trimStart('/')
            if (rel.isEmpty() || rel.split('/').any { it == ".." || it.isEmpty() }) return@forEach
            val bytes = runCatching { Base64.decode(blob.base64, Base64.NO_WRAP) }.getOrNull() ?: return@forEach
            val target = File(root, rel)
            runCatching {
                target.parentFile?.mkdirs()
                target.writeBytes(bytes)
            }
        }
    }

    suspend fun import(
        context: Context,
        input: InputStream,
        onCommitted: () -> Unit = {},
        forgetCredentials: (String) -> Unit = ProviderCredentialRepository::forget,
    ): GattaBackupSummary = withContext(Dispatchers.IO) {
        var phase = "stage_import"
        try {
            val appContext = context.applicationContext
            GattaBackupJsonStreams.stage(appContext, input) { phase = it }.use { staged ->
                phase = "validate_import"
                val summary = GattaBackupValidation.validate(staged)
                val document = staged.header
                val database = GattaDatabase.get(appContext)
                val previousMemory = AgentMemoryRepository.snapshot().content
                val previousRoleMemories = document.roleplay?.assets.orEmpty().associate {
                    it.characterId to CharacterMemoryRepository.snapshot(appContext, it.characterId).content
                }
                phase = "restore_assets"
                val avatarPaths = document.roleplay?.let { CharacterBackupTransfer.restoreAssets(appContext, it) }.orEmpty()
                val cancellation = currentCoroutineContext()
                val oauthProviders = document.providers.map { it.provider }
                    .filter { ProviderAuthModes.isOAuth(it.authMode) }
                val credentialIds = document.providers.mapTo(linkedSetOf()) { it.provider.id }
                // 显式检查原任务取消，使 Room 提交到凭据清理之间不留下被取消打断的空隙。
                withContext(NonCancellable) {
                    var memoryWriteStarted = false
                    try {
                        database.withTransaction {
                            cancellation.ensureActive()
                            phase = "restore_providers"
                            credentialIds += database.providerDao().providers().map { it.provider.id }
                            database.providerDao().replaceAll(document.providers.map {
                                ProviderWithModelsSeed(it.provider.awaitingCredentialCleanup(), it.models)
                            })
                            val dao = database.conversationDao()
                            phase = "clear_conversations"
                            dao.deleteMessages()
                            dao.deleteContextCheckpoints()
                            dao.deleteConversations()
                            dao.deleteState()
                            phase = "restore_conversations"
                            staged.conversations { row ->
                                cancellation.ensureActive()
                                dao.insertConversations(listOf(CharacterBackupTransfer.remapConversation(row, avatarPaths)))
                            }
                            phase = "restore_messages"
                            staged.messages {
                                cancellation.ensureActive()
                                dao.insertMessages(listOf(it))
                            }
                            phase = "restore_checkpoints"
                            staged.checkpoints {
                                cancellation.ensureActive()
                                dao.insertContextCheckpoints(listOf(it))
                            }
                            document.conversationState?.let { dao.insertState(it) }
                            phase = "restore_roleplay"
                            document.roleplay?.let { roleplay ->
                                database.characterDao().replaceAll(
                                    roleplay.characters.map { it.copy(avatarPath = avatarPaths[it.id]) }, roleplay.persona,
                                )
                            }
                            phase = "restore_memory"
                            cancellation.ensureActive()
                            memoryWriteStarted = true
                            AgentMemoryRepository.replaceAll(document.memoryMd)
                            document.roleplay?.let { CharacterBackupTransfer.restoreMemories(appContext, it) }
                            cancellation.ensureActive()
                        }
                    } catch (failure: Throwable) {
                        if (memoryWriteStarted) {
                            try { AgentMemoryRepository.replaceAll(previousMemory) } catch (restoreFailure: Throwable) {
                                failure.addSuppressed(restoreFailure)
                            }
                            previousRoleMemories.forEach { (id, content) ->
                                try { CharacterMemoryRepository.replaceAll(appContext, id, content) } catch (restoreFailure: Throwable) {
                                    failure.addSuppressed(restoreFailure)
                                }
                            }
                        }
                        CharacterBackupTransfer.discardAssets(avatarPaths, failure)
                        throw failure
                    }
                    onCommitted()
                    try {
                        phase = "clear_provider_credentials"
                        credentialIds.forEach(forgetCredentials)
                        phase = "activate_provider_connections"
                        database.withTransaction {
                            oauthProviders.forEach { provider ->
                                check(database.providerDao().activateRestoredOAuthProvider(
                                    provider.id, provider.authMode, provider.isEnabled,
                                ) == 1)
                            }
                        }
                    } catch (failure: Exception) {
                        throw IllegalStateException(
                            "数据已导入，但订阅登录清理未完成。订阅连接保持停用，请重新选择登录方式并登录。",
                            failure,
                        )
                    }
                    try {
                        phase = "restore_settings"
                        SettingsDataStore.setSelection(document.selectedProviderId, document.selectedModelId)
                        SettingsDataStore.setOfficialModelCatalogRevision(document.catalogRevision)
                        ProviderRepository.ensureBuiltInsMerged()
                        ProviderRepository.repairSelection()
                    } catch (failure: Exception) {
                        throw IllegalStateException("数据已导入，但默认模型设置未完全恢复，请重新选择服务商和模型。", failure)
                    }
                    try {
                        phase = "restore_app_config"
                        AppConfigSnapshotRepository.restorePrefs(appContext, document.prefs)
                        AppConfigSnapshotRepository.restoreFiles(appContext, document.configFiles)
                        AppConfigSnapshotRepository.restoreDatastore(appContext, document.datastoreBlobs)
                        restoreKnowledge(appContext, document.knowledgeFiles)
                        val mcpDao = database.mcpServerDao()
                        mcpDao.servers().forEach { mcpDao.delete(it.id) }
                        document.mcpServers.forEach { mcpDao.insert(it.toEntity()) }
                        database.skillDao().replaceRegistry(document.skills.map { it.toEntity() })
                        if (AppConfigSnapshotRepository.datastoreNeedsRestart(document.datastoreBlobs)) {
                            AndroidAgentLogger.warnThrottled("backup_datastore_restart_required") {
                                "Restored DataStore snapshots; restart required for settings to take effect"
                            }
                        }
                    } catch (failure: Exception) {
                        throw IllegalStateException("数据已导入，但应用配置未完全恢复，请检查设置页。", failure)
                    }
                }
                summary
            }
        } catch (failure: Throwable) {
            logFailure("import", phase, failure)
            throw failure
        }
    }

    suspend fun inspect(context: Context, input: InputStream): GattaBackupSummary = withContext(Dispatchers.IO) {
        GattaBackupJsonStreams.stage(context.applicationContext, input).use { GattaBackupValidation.validate(it) }
    }

    private suspend fun <T> exportRows(load: suspend (Int) -> List<T>, write: suspend (T) -> Unit) {
        var offset = 0
        while (true) {
            currentCoroutineContext().ensureActive()
            val page = load(offset)
            for (row in page) {
                currentCoroutineContext().ensureActive()
                write(row)
            }
            if (page.size < EXPORT_PAGE_SIZE) return
            offset += page.size
        }
    }

    private fun ProviderEntity.withoutOAuthSecrets(): ProviderEntity =
        if (authMode == ProviderAuthModes.API_KEY) this else copy(apiKey = "")

    private fun ProviderEntity.withoutAllBackupSecrets(): ProviderEntity = copy(
        apiKey = "",
        customHeadersJson = "{}",
        customBodyJson = "{}",
        isEnabled = false,
    )

    private fun ProviderEntity.awaitingCredentialCleanup(): ProviderEntity =
        if (ProviderAuthModes.isOAuth(authMode)) {
            // 即使提交后进程中断，导入的相同 ID 也不能接上设备中尚未清除的旧授权。
            copy(authMode = ProviderAuthModes.API_KEY, apiKey = "", isEnabled = false)
        } else withoutOAuthSecrets()

    private fun logFailure(operation: String, phase: String, failure: Throwable) {
        if (failure is CancellationException) return
        AndroidAgentLogger.error("Agent backup failed: operation=$operation phase=$phase " +
            "type=${failure.safeLogType()}\n${failure.safeStackTrace()}")
    }
}
