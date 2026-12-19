package io.gatta.core.agent.subagent

import android.content.Context
import io.gatta.core.agent.memory.AgentMemoryContext
import io.gatta.core.agent.memory.AgentMemoryContextBuilder
import io.gatta.core.agent.memory.ConversationMemoryPins
import io.gatta.core.agent.mcp.McpRunSnapshot
import io.gatta.core.agent.model.AgentConversationCodec
import io.gatta.core.agent.model.AgentModelClient
import io.gatta.core.agent.runtime.AgentExecutionService
import io.gatta.core.agent.runtime.AgentEvent
import io.gatta.core.agent.runtime.AgentRunController
import io.gatta.core.agent.skill.SkillCompatibilityChecker
import io.gatta.core.agent.skill.SkillContext
import io.gatta.core.agent.skill.SkillRuntime
import io.gatta.core.agent.skill.SkillScopeStore
import io.gatta.core.agent.skill.PublicGitHubSkillSource
import io.gatta.core.agent.model.AgentHttpClient
import io.gatta.core.agent.tool.AgentToolCapabilities
import io.gatta.core.core.AndroidAgentLogger
import io.gatta.core.data.db.GattaDatabase
import io.gatta.core.data.repository.AgentMemoryRepository
import io.gatta.core.data.repository.RuntimeConfigRepository
import io.gatta.core.data.repository.SubagentTaskSettingsRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** App-process owner for durable detached tasks. It outlives individual parent chat runs. */
internal object SubagentTaskRuntime {
    @Volatile private var scheduler: SubagentTaskScheduler? = null
    @Volatile private var taskRepository: SubagentTaskRepository? = null

    fun repository(context: Context): SubagentTaskRepository = taskRepository ?: synchronized(this) {
        taskRepository ?: SubagentTaskRepository(GattaDatabase.get(context.applicationContext).subagentTaskDao())
            .also { taskRepository = it }
    }

    private fun scheduler(context: Context): SubagentTaskScheduler = scheduler ?: synchronized(this) {
        scheduler ?: createScheduler(context.applicationContext).also {
            scheduler = it
            it.start()
        }
    }

    fun start(context: Context) { scheduler(context.applicationContext) }

    suspend fun cancel(context: Context, taskId: String): Boolean =
        scheduler(context.applicationContext).cancel(taskId)

    suspend fun submit(
        context: Context,
        conversationKey: String,
        parentRunId: String,
        toolCallId: String,
        request: SubagentExecutionRequest,
    ): SubagentTaskRecord = withContext(Dispatchers.IO) {
        scheduler(context).submit(
            parentConversationKey = conversationKey,
            parentRunId = parentRunId,
            parentToolCallId = toolCallId,
            subagentType = request.requestedType.ifBlank { SubagentProfile.DEFAULT_TYPE },
            title = request.description,
            prompt = request.prompt,
            customRole = request.customRole,
            customTools = request.customTools,
            timeoutSeconds = request.timeoutSeconds,
            resumeFromTaskId = request.resumeTaskId,
        )
    }

    private fun createScheduler(context: Context): SubagentTaskScheduler {
        val repository = repository(context)
        val worker = DetachedSubagentTaskWorker(context)
        return SubagentTaskScheduler(
            repository = repository,
            settings = { SubagentTaskSettingsRepository.maxConcurrency() },
            worker = worker,
            acquireLease = { onStop ->
                // 主 run 结束后这里仍然生效：队列空之前前台服务不会停，进程不会被顺手回收。
                AgentExecutionService.acquire(context, TASK_LEASE_ID, onStop = onStop)
            },
            releaseLease = { AgentExecutionService.release(TASK_LEASE_ID) },
        )
    }
}


private const val TASK_LEASE_ID = "subagent-background-tasks"

private class DetachedSubagentTaskWorker(
    context: Context,
) : SubagentTaskWorker {
    private val appContext = context.applicationContext
    private val activeScopes = java.util.concurrent.ConcurrentHashMap<String, DetachedSubagentRunScope>()
    private val activeRecorders = java.util.concurrent.ConcurrentHashMap<String, SubagentArtifactRecorder>()
    private val activeQuestionRecorders = java.util.concurrent.ConcurrentHashMap<String, SubagentQuestionRecorder>()
    private val latestOutputs = java.util.concurrent.ConcurrentHashMap<String, String>()

    override suspend fun execute(task: SubagentTaskRecord, onProgress: (String) -> Unit): SubagentTaskOutcome {
        val profile = SubagentProfile.resolve(
            name = task.subagentType,
            customRole = task.customRole,
            customTools = task.customTools,
        )
        val prefs = io.gatta.core.config.Prefs.localAgentPreferences()
        val permissions = io.gatta.core.agent.runtime.AgentRuntimePolicy.permissions(prefs)
        val selectedConfig = RuntimeConfigRepository.currentRuntimeConfig()
            ?: error("没有可用的模型配置，后台子任务无法启动")
        // buildRuntimeConfig supplies false defaults for runtime tool flags; seed from the
        // authoritative parent/global permission snapshot before profile model resolution.
        val config = io.gatta.core.agent.runtime.AgentRuntimePolicy.inheritParentToolCapabilities(
            selectedConfig,
            permissions,
        )
        val conversationId = task.parentConversationKey
            .takeUnless { it.startsWith("run:") || it.startsWith(io.gatta.core.agent.runtime.AgentConversationIdentity.EXTERNAL_ARCHIVE_PREFIX) }
        val assembledContext = io.gatta.core.agent.runtime.AgentToolEnvironmentFactory.assembleContext(
            context = appContext,
            conversationId = conversationId,
            contextWindow = config.contextWindow,
            logPrefix = "detached_subagent",
        )
        val memoryWritable = conversationId?.let { id ->
            runBlocking { GattaDatabase.get(appContext).conversationDao().conversation(id) }
                ?.roleplayJson?.isBlank()
        } ?: true
        val environmentFactory = DetachedSubagentExecutionEnvironmentFactory(
            context = appContext,
            configProvider = { name ->
                val selected = runBlocking { RuntimeConfigRepository.subagentRuntimeConfig(config, name) }
                io.gatta.core.agent.runtime.AgentRuntimePolicy.constrain(selected, permissions)
            },
            capabilitiesProvider = { AgentToolCapabilities.capture(appContext) },
            assembledContext = assembledContext,
            permissionsProvider = {
                io.gatta.core.agent.runtime.AgentRuntimePolicy.permissions(
                    io.gatta.core.config.Prefs.localAgentPreferences(),
                )
            },
            browserRunId = "detached-${task.id}",
            memoryWritable = memoryWritable,
        )
        val scope = DetachedSubagentRunScope(
            conversationKey = task.parentConversationKey,
            parentRunId = task.parentRunId,
        ) { event ->
            val snapshot = SubagentActivitySnapshot.decode(event.snapshotJson)
            if (snapshot != null && snapshot.output.isNotBlank()) {
                latestOutputs[task.id] = snapshot.output
            }
            io.gatta.core.agent.runtime.BackgroundLiveMonitorHub.upsertSubagent(
                taskId = task.id,
                conversationKey = task.parentConversationKey,
                subagentType = snapshot?.subagentType?.ifBlank { profile.name } ?: profile.name,
                title = snapshot?.description?.ifBlank { null } ?: task.title.ifBlank { profile.name },
                status = snapshot?.status ?: SubagentActivitySnapshot.STATUS_RUNNING,
                currentAction = snapshot?.currentAction ?: "后台任务正在执行",
                startedAt = task.startedAt ?: System.currentTimeMillis(),
                snapshot = snapshot,
            )
            onProgress(snapshot?.currentAction ?: "后台任务正在执行")
        }
        val recorder = SubagentArtifactRecorder()
        val questionRecorder = SubagentQuestionRecorder()
        activeScopes[task.id] = scope
        activeRecorders[task.id] = recorder
        activeQuestionRecorders[task.id] = questionRecorder
        // 落盘历史存在时，先把会话装回内存，再以 resume 方式接着跑——这是「换对话/重启后续跑」的落点。
        val resumedId = if (task.resumeHistoryJson.isNotBlank() && task.resumeHistoryJson != "[]") {
            val restored = AgentConversationCodec.decodeTranscript(task.resumeHistoryJson)
            val sessionId = "res_${task.id}"
            SubagentSessionStore.restore(task.parentConversationKey, sessionId, profile, restored)
            sessionId
        } else {
            null
        }
        // 失败信息里要能一眼看出是哪个预设、哪个模型挂了：
        // 之前 explore 绑到一个持续 503 的模型，7 次失败只显示「接口返回 HTTP 503」，
        // 排查时完全看不出根因在配置上。这里只做本地配置查询，不发网络请求。
        // 失败信息里要能一眼看出是哪个预设、哪个模型挂了：之前 explore 绑到一个持续 503 的模型，
        // 7 次失败只显示「接口返回 HTTP 503」，排查时完全看不出根因在配置上。
        // 不能用 environmentFactory.configProvider —— 它是 DetachedSubagentExecutionEnvironmentFactory
        // 的 private 构造参数（编译期 Cannot access ... it is private）。
        // 这里复用 execute 作用域里已有的 config，走与建环境时同一条 subagentRuntimeConfig 解析。
        val modelLabel: String = try {
            val resolvedConfig = RuntimeConfigRepository.subagentRuntimeConfig(config, profile.name)
            if (resolvedConfig.modelDisplayName.isNotBlank()) resolvedConfig.modelDisplayName else resolvedConfig.model
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (failure: Throwable) {
            ""
        }
        return try {
            val arguments = JSONObject()
                .put("prompt", task.prompt)
                .put("description", task.title.ifBlank { "后台子任务" })
                .put("role", task.customRole)
                .put("tools", org.json.JSONArray(task.customTools))
                // 续跑时只能给 resume：parse 明确禁止 resume 与 subagent_type 共存，
                // Profile 由恢复出来的会话自己带着，不需要再传类型。
                .apply {
                    if (resumedId != null) put("resume", resumedId) else put("subagent_type", profile.name)
                }
                .toString()
            val result = withContext(Dispatchers.IO) {
                SubagentExecutor(scope, environmentFactory).execute(
                    parentRound = 1,
                    toolCall = AgentModelClient.ToolCall(
                        id = task.id,
                        name = "subagent",
                        argumentsJson = arguments,
                    ),
                    artifactRecorder = recorder,
                    questionRecorder = questionRecorder,
                )
            }
            val body = JSONObject(result.content)
            val subagentId = body.optString("subagent_id", "")
            // 先取历史再判断成败：模型侧失败（例如 HTTP 503）时 SubagentExecutor 已经把
            // 部分对话写回 SessionStore，这一段正是「失败后接着聊」要用的上下文。
            val history = SubagentSessionStore.get(task.parentConversationKey, subagentId)
                ?.history
                ?.let { AgentConversationCodec.encodeTranscriptForStorage(it) }
                ?: "[]"
            if (!body.optBoolean("ok")) {
                val reason = body.optString("message", "子任务执行失败")
                val where = if (modelLabel.isBlank()) {
                    "预设 ${profile.name}"
                } else {
                    "预设 ${profile.name}，模型 $modelLabel"
                }
                val partialOutput = body.optString("partial_output").ifBlank { partialOutput(task.id) }
                throw SubagentTaskFailure("$reason（$where）", history, partialOutput)
            }
            val summary = body.optString("summary").ifBlank {
                val q = questionRecorder.latest()
                SubagentDelivery.compose(
                    SubagentDelivery.fallbackReport(latestOutputs[task.id].orEmpty(), recorder.snapshot(), q),
                    recorder.snapshot(),
                    q,
                )
            }
            SubagentTaskOutcome(output = summary, historyJson = history)
        } finally {
            activeScopes.remove(task.id, scope)
            activeRecorders.remove(task.id, recorder)
            activeQuestionRecorders.remove(task.id, questionRecorder)
            latestOutputs.remove(task.id)
        }
    }

    override fun partialOutput(taskId: String): String {
        val text = latestOutputs[taskId].orEmpty()
        val files = activeRecorders[taskId]?.snapshot().orEmpty()
        val question = activeQuestionRecorders[taskId]?.latest()
        val hasFilesHeader = text.contains(SubagentDelivery.FILES_HEADER)
        val hasQuestionHeader = text.contains(SubagentDelivery.QUESTION_HEADER)
        return if (hasFilesHeader || (question == null && files.isEmpty())) {
            text
        } else if (hasQuestionHeader) {
            SubagentDelivery.compose(text, files)
        } else {
            SubagentDelivery.compose(text, files, question)
        }
    }

    override fun cancel(taskId: String) {
        activeScopes[taskId]?.cancel()
    }
}
