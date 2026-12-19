package io.gatta.core.agent.subagent

import io.gatta.core.agent.memory.AgentMemoryContext
import io.gatta.core.agent.model.AgentModelClient
import io.gatta.core.agent.model.AgentToolSchema
import io.gatta.core.agent.prompt.PromptPreprocessChain
import io.gatta.core.agent.runtime.AgentEvent
import io.gatta.core.agent.runtime.AgentRunController
import io.gatta.core.agent.runtime.hasCancellationInCauseChain
import io.gatta.core.agent.skill.SkillContext
import io.gatta.core.agent.terminal.TerminalExecutionContext
import io.gatta.core.agent.tool.AgentToolCapabilities
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.supervisorScope
import org.json.JSONArray
import org.json.JSONObject

internal object AgentRoomToolCatalog {
    const val ROOM_DISPATCH = "room_dispatch"
    const val ROOM_SAY = "room_say"
    const val ROOM_BOARD = "room_board"

    val LEAD_NAMES = setOf(ROOM_DISPATCH, ROOM_BOARD, ROOM_SAY)

    fun appendLeadSchemas(tools: JSONArray) {
        tools.put(
            AgentToolSchema.function(
                name = ROOM_DISPATCH,
                description = "在前台群聊中拉起 1~4 个协作实例并发执行分工任务。不要把用户原话整段转发，只需下发清晰的子任务指令与验收标准。",
                parameters = JSONObject()
                    .put("type", "object")
                    .put(
                        "properties",
                        JSONObject().put(
                            "instances",
                            JSONObject()
                                .put("type", "array")
                                .put("minItems", 1)
                                .put("maxItems", 4)
                                .put(
                                    "items",
                                    JSONObject()
                                        .put("type", "object")
                                        .put(
                                            "properties",
                                            JSONObject()
                                                .put("role", JSONObject().put("type", "string").put("description", "简短角色名，如 勘察 / 代码 / 审校"))
                                                .put("task", JSONObject().put("type", "string").put("description", "分配给该实例的具体任务指令与验收标准")),
                                        )
                                        .put("required", JSONArray().put("role").put("task")),
                                ),
                        ),
                    )
                    .put("required", JSONArray().put("instances")),
            ),
        )
        appendSharedRoomSchemas(tools)
    }

    fun appendSharedRoomSchemas(tools: JSONArray) {
        tools.put(
            AgentToolSchema.function(
                name = ROOM_SAY,
                description = "在前台群聊中向特定队友喊话并唤醒对方继续接力（例如 to=\"实例2\"）。普通直接回复用户时不需要调用本工具。",
                parameters = JSONObject()
                    .put("type", "object")
                    .put(
                        "properties",
                        JSONObject()
                            .put("to", JSONObject().put("type", "string").put("description", "要唤醒的队友：实例1 / 实例2 / 实例3 / all"))
                            .put("content", JSONObject().put("type", "string").put("maxLength", 2000)),
                    )
                    .put("required", JSONArray().put("to").put("content")),
            ),
        )
        tools.put(
            AgentToolSchema.function(
                name = ROOM_BOARD,
                description = "读写群聊共享任务看板：用于复杂多步任务的分工认领、更新进度与标记完成。简单问答无需使用。",
                parameters = JSONObject()
                    .put("type", "object")
                    .put(
                        "properties",
                        JSONObject()
                            .put("action", JSONObject().put("type", "string").put("enum", JSONArray(listOf("list", "create", "claim", "done"))))
                            .put("task_id", JSONObject().put("type", "string"))
                            .put("title", JSONObject().put("type", "string"))
                            .put("note", JSONObject().put("type", "string")),
                    )
                    .put("required", JSONArray().put("action")),
            ),
        )
    }
}

/**
 * 独立群聊协作引擎（事件驱动 · 按需唤醒）：
 * - 第 1 轮全员收到用户消息后直接响应；若无人通过 `room_say(to="实例N")` 点名唤醒队友，
 *   本轮自然结束，绝不反复激活；
 * - 只有被明确 `@` 到的队友才会被下一波按需唤醒继续协作。
 */
internal class AgentRoomEngine(
    private val config: AgentModelClient.ModelConfig,
    private val routingExecutor: AgentModelClient.ToolExecutor,
    private val runController: AgentRunController,
    private val skillContext: SkillContext,
    private val memoryContext: AgentMemoryContext,
    private val mcpTools: JSONArray,
    private val executionContext: TerminalExecutionContext?,
    private val capabilitiesProvider: () -> AgentToolCapabilities,
    private val onEvent: (AgentEvent) -> Unit,
) {
    private data class BoardTask(val id: String, val title: String, val owner: String, val status: String, val note: String)
    private data class RoomMessage(val speaker: String, val to: String, val content: String)

    private val boardLock = Any()
    private val boardTasks = linkedMapOf<String, BoardTask>()
    private val boardSeq = AtomicInteger(0)
    private val roomMessages = mutableListOf<RoomMessage>()
    private val fileWriteLocks = ConcurrentHashMap<String, String>()
    private val blockSeq = AtomicInteger(100)

    fun executeLeadTool(call: AgentModelClient.ToolCall): AgentModelClient.ToolResult {
        val args = runCatching { JSONObject(call.argumentsJson.ifBlank { "{}" }) }.getOrNull() ?: JSONObject()
        return when (call.name) {
            AgentRoomToolCatalog.ROOM_BOARD -> AgentModelClient.ToolResult(handleBoard("主AI", args))
            AgentRoomToolCatalog.ROOM_SAY -> {
                val content = args.optString("content").trim()
                val to = args.optString("to", "all").trim().ifBlank { "all" }
                if (content.isNotBlank()) {
                    recordSay("主AI", to, content)
                    emitForegroundBlock("【主 AI】\n$content")
                }
                AgentModelClient.ToolResult(JSONObject().put("ok", true).toString())
            }
            AgentRoomToolCatalog.ROOM_DISPATCH -> executeLeadDispatch(args)
            else -> AgentModelClient.ToolResult(JSONObject().put("ok", false).put("code", "UNKNOWN_ROOM_TOOL").toString())
        }
    }

    private fun executeLeadDispatch(args: JSONObject): AgentModelClient.ToolResult {
        val arr = args.optJSONArray("instances")
            ?: return AgentModelClient.ToolResult(JSONObject().put("ok", false).put("message", "缺少 instances 参数").toString())
        val specs = buildList {
            for (i in 0 until minOf(arr.length(), 4)) {
                val obj = arr.optJSONObject(i) ?: continue
                val role = obj.optString("role").trim().ifBlank { "协作者" }
                val task = obj.optString("task").trim()
                if (task.isNotEmpty()) add(Triple(i + 1, role, task))
            }
        }
        if (specs.isEmpty()) {
            return AgentModelClient.ToolResult(JSONObject().put("ok", false).put("message", "instances 不能为空").toString())
        }

        val reports = runBlocking(Dispatchers.IO) {
            supervisorScope {
                specs.map { (slot, role, taskPrompt) ->
                    async {
                        val (speaker, reply, _) = runSinglePeerTurn(
                            slotIndex = slot,
                            roleTitle = role,
                            turnPrompt = "主 AI 向你分配了以下前台协作任务（你看不到用户原始对话，请严格按此指令执行）：\n$taskPrompt",
                        )
                        speaker to reply
                    }
                }.awaitAll()
            }
        }

        return AgentModelClient.ToolResult(
            JSONObject()
                .put("ok", true)
                .put("board", boardSummaryText())
                .put(
                    "reports",
                    JSONArray().also { out ->
                        reports.forEach { (speaker, summary) ->
                            out.put(JSONObject().put("speaker", speaker).put("summary", summary.take(3000)))
                        }
                    },
                )
                .toString(),
        )
    }

    /**
     * 无主群聊：
     * - 第 1 波：全员并发响应用户消息；
     * - 后续波次：仅当上一波有人通过 `room_say` 明确 `@` 了某个队友时，才按需唤醒被点名的队友；
     *   若无人点名协作（例如简单回复“收到”），第 1 波结束即刻自然收尾。
     */
    fun runPeerSwarm(
        userPrompt: String,
        peerCount: Int,
        runId: String,
    ): AgentModelClient.ModelResponse.Text {
        val startedAt = System.nanoTime()
        val count = peerCount.coerceIn(2, 4)
        val presets = listOf(1 to "勘察", 2 to "执行", 3 to "审校", 4 to "测试").take(count)

        val transcript = mutableListOf<AgentModelClient.ConversationMessage>()
        val finalOutputs = mutableListOf<String>()

        var wave = 1
        var targetsToWake: List<Pair<Int, String>> = presets

        while (targetsToWake.isNotEmpty() && wave <= SAFETY_MAX_WAVES) {
            runController.throwIfCancelled()
            val boardSnapshot = boardSummaryText()
            val recentChat = recentChatText()
            val nextWakeSlots = ConcurrentHashMap.newKeySet<Int>()

            val waveResults = runBlocking(Dispatchers.IO) {
                supervisorScope {
                    targetsToWake.map { (slot, role) ->
                        async {
                            val prompt = buildString {
                                append("用户消息：\n").append(userPrompt).append("\n\n")
                                append("群内成员：").append(presets.joinToString("、") { "实例${it.first}(${it.second})" }).append("\n")
                                if (boardSnapshot.isNotBlank()) append("\n【共享任务板】\n").append(boardSnapshot).append("\n")
                                if (recentChat.isNotBlank()) append("\n【群聊记录】\n").append(recentChat).append("\n")
                                append("\n协作原则：\n")
                                append("1. 如果只是简单指令（如打招呼、回复收到、单步问答），直接简短回复即可，不要调用 room_say 或 room_board。\n")
                                append("2. 只有当任务需要多实例接力协作时，才用 room_board 分工，或用 room_say(to=\"实例N\", content=\"...\") 显式唤醒对应队友继续处理。")
                            }
                            val (speaker, reply, mentionedSlots) = runSinglePeerTurn(slot, role, prompt)
                            mentionedSlots.filter { it != slot }.forEach { nextWakeSlots.add(it) }
                            speaker to reply
                        }
                    }.awaitAll()
                }
            }

            waveResults.forEach { (speaker, reply) ->
                if (reply.isNotBlank()) {
                    val block = "$speaker\n$reply"
                    finalOutputs += block
                    transcript += AgentModelClient.ConversationMessage(
                        role = "assistant",
                        content = block,
                        messageId = "assistant-$runId-peer-$wave-${blockSeq.incrementAndGet()}",
                    )
                }
            }

            // 无人通过 room_say 显式点名唤醒队友 -> 自然结束！
            if (nextWakeSlots.isEmpty()) break
            targetsToWake = presets.filter { (slot, _) -> slot in nextWakeSlots }
            wave++
        }

        val finalContent = finalOutputs.lastOrNull() ?: "群聊实例已完成响应。"
        onEvent(
            AgentEvent.RunFinished(
                round = wave,
                contentChars = finalContent.length,
                elapsedMs = (System.nanoTime() - startedAt) / 1_000_000L,
            ),
        )
        return AgentModelClient.ModelResponse.Text(content = finalContent, transcript = transcript)
    }

    private fun runSinglePeerTurn(
        slotIndex: Int,
        roleTitle: String,
        turnPrompt: String,
    ): Triple<String, String, Set<Int>> {
        val speakerTag = AgentRoomSpeakerCodec.formatHeader(slotIndex, roleTitle)
        val speakerName = "实例$slotIndex($roleTitle)"
        val mentionedSlots = linkedSetOf<Int>()

        val roomTools = JSONArray(mcpTools.toString()).also {
            AgentRoomToolCatalog.appendSharedRoomSchemas(it)
        }
        val peerConfig = config.copy(
            systemPrompt = "你是前台群聊中的 $speakerName。直接、简洁地回应；仅在确实需要队友接力时才调用 room_say 唤醒对方。",
            subagentTools = false,
            supportsSearchSuggestions = false,
        )
        val peerExecutor = AgentModelClient.ToolExecutor { call ->
            runController.throwIfCancelled()
            val args = runCatching { JSONObject(call.argumentsJson.ifBlank { "{}" }) }.getOrNull() ?: JSONObject()
            when (call.name) {
                AgentRoomToolCatalog.ROOM_SAY -> {
                    val content = args.optString("content").trim()
                    val to = args.optString("to", "").trim()
                    if (content.isNotBlank()) {
                        recordSay(speakerName, to.ifBlank { "all" }, content)
                        emitForegroundBlock("${AgentRoomSpeakerCodec.formatHeader(slotIndex, roleTitle, to)}\n$content")
                        parseMentionedSlots(to).forEach { mentionedSlots.add(it) }
                    }
                    AgentModelClient.ToolResult(JSONObject().put("ok", true).toString())
                }
                AgentRoomToolCatalog.ROOM_BOARD -> AgentModelClient.ToolResult(handleBoard(speakerName, args))
                else -> executeWithFileLease(speakerName, call, args)
            }
        }

        val response = try {
            AgentModelClient.complete(
                config = peerConfig,
                prompt = turnPrompt,
                toolExecutor = peerExecutor,
                runController = runController,
                skillContext = skillContext,
                memoryContext = memoryContext,
                additionalTools = roomTools,
                executionContext = executionContext,
                capabilitiesProvider = capabilitiesProvider,
                inputPreprocess = PromptPreprocessChain.fromPrefs(),
                toolFilter = { DetachedSubagentToolPolicy.filterTools(it) },
            )
        } catch (err: Throwable) {
            if (err.hasCancellationInCauseChain()) throw err
            val msg = "执行异常：${err.message ?: err.javaClass.simpleName}"
            emitForegroundBlock("$speakerTag\n$msg")
            return Triple(speakerTag, msg, emptySet())
        }

        val cleanReply = response.content.trim()
        if (cleanReply.isNotBlank()) {
            recordSay(speakerName, "all", cleanReply.take(500))
            emitForegroundBlock("$speakerTag\n$cleanReply")
        }
        return Triple(speakerTag, cleanReply, mentionedSlots)
    }

    private fun parseMentionedSlots(target: String): Set<Int> {
        val t = target.trim().lowercase()
        if (t.isEmpty()) return emptySet()
        if (t == "all" || t == "全体") return emptySet()
        return SLOT_DIGIT_REGEX.findAll(t)
            .mapNotNull { it.groupValues[1].toIntOrNull()?.takeIf { n -> n in 1..4 } }
            .toSet()
    }

    private fun executeWithFileLease(
        speakerName: String,
        call: AgentModelClient.ToolCall,
        args: JSONObject,
    ): AgentModelClient.ToolResult {
        val blocked = io.gatta.core.agent.tool.ToolAuthorizationGuard.interceptIfDangerous(
            conversationId = null,
            toolName = call.name,
            argumentsJson = call.argumentsJson,
            runController = runController,
            criticalOnly = false,
            interactiveUiAvailable = true,
        )
        if (blocked != null) return blocked
        if (call.name !in setOf("write_file", "edit_file")) return routingExecutor.execute(call)
        val path = args.optString("path").trim()
        if (path.isEmpty()) return routingExecutor.execute(call)
        val holder = fileWriteLocks.putIfAbsent(path, speakerName)
        if (holder != null && holder != speakerName) {
            return AgentModelClient.ToolResult(
                JSONObject()
                    .put("ok", false)
                    .put("code", "FILE_LOCKED_BY_PEER")
                    .put("message", "文件 $path 正由 $holder 编辑中，请先用 room_say 协调或处理其他文件。")
                    .toString(),
            )
        }
        return try {
            routingExecutor.execute(call)
        } finally {
            fileWriteLocks.remove(path, speakerName)
        }
    }

    private fun handleBoard(speaker: String, args: JSONObject): String = synchronized(boardLock) {
        when (args.optString("action", "list").lowercase()) {
            "create" -> {
                val id = "T${boardSeq.incrementAndGet()}"
                val title = args.optString("title").trim().ifBlank { "未命名子任务" }
                val note = args.optString("note").trim()
                boardTasks[id] = BoardTask(id, title, speaker, "in_progress", note)
                JSONObject().put("ok", true).put("task_id", id).put("board", boardSummaryText()).toString()
            }
            "claim" -> {
                val id = args.optString("task_id").trim()
                val existing = boardTasks[id]
                    ?: return@synchronized JSONObject().put("ok", false).put("message", "任务 $id 不存在").toString()
                if (existing.status == "done") {
                    return@synchronized JSONObject().put("ok", false).put("message", "任务 $id 已完成").toString()
                }
                boardTasks[id] = existing.copy(owner = speaker, status = "in_progress", note = args.optString("note").ifBlank { existing.note })
                JSONObject().put("ok", true).put("task_id", id).put("owner", speaker).toString()
            }
            "done" -> {
                val id = args.optString("task_id").trim()
                val existing = boardTasks[id]
                    ?: return@synchronized JSONObject().put("ok", false).put("message", "任务 $id 不存在").toString()
                boardTasks[id] = existing.copy(owner = speaker, status = "done", note = args.optString("note").ifBlank { existing.note })
                JSONObject().put("ok", true).put("task_id", id).put("status", "done").toString()
            }
            else -> JSONObject().put("ok", true).put("board", boardSummaryText()).toString()
        }
    }

    private fun recordSay(speaker: String, to: String, content: String) = synchronized(boardLock) {
        roomMessages += RoomMessage(speaker, to, content)
        if (roomMessages.size > 30) roomMessages.removeAt(0)
    }

    private fun boardSummaryText(): String = synchronized(boardLock) {
        if (boardTasks.isEmpty()) return@synchronized ""
        boardTasks.values.joinToString("\n") { t ->
            "- [${t.id}] (${t.status}) ${t.title} · 负责:${t.owner}" + if (t.note.isNotBlank()) " · ${t.note}" else ""
        }
    }

    private fun recentChatText(): String = synchronized(boardLock) {
        if (roomMessages.isEmpty()) return@synchronized ""
        roomMessages.takeLast(12).joinToString("\n") { m ->
            "${m.speaker} -> @${m.to}: ${m.content.take(360)}"
        }
    }

    private fun emitForegroundBlock(text: String) {
        val idx = blockSeq.incrementAndGet()
        onEvent(AgentEvent.AssistantBlockStart(round = 1, kind = AgentEvent.AssistantBlockKind.TEXT, index = idx))
        onEvent(AgentEvent.AssistantBlockDelta(round = 1, kind = AgentEvent.AssistantBlockKind.TEXT, index = idx, deltaChars = text.length, delta = text))
        onEvent(AgentEvent.AssistantBlockEnd(round = 1, kind = AgentEvent.AssistantBlockKind.TEXT, index = idx, contentChars = text.length))
    }

    private companion object {
        /** 仅作为极端互 @ 死循环的内部安全熔断上限，不对正常对话做强制多轮驱动。 */
        const val SAFETY_MAX_WAVES = 12
        val SLOT_DIGIT_REGEX = Regex("""(\d)""")
    }
}
