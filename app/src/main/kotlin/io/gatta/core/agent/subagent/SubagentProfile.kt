package io.gatta.core.agent.subagent

import io.gatta.core.agent.context.PersonalSearchTools
import io.gatta.core.agent.tool.AgentAskToolCatalog
import io.gatta.core.agent.tool.AgentFileToolCatalog
import io.gatta.core.agent.tool.AgentPhoneToolCatalog
import io.gatta.core.agent.tool.AgentTerminalToolCatalog
import io.gatta.core.agent.tool.AgentToolRequirements
import org.json.JSONArray
import org.json.JSONObject

/**
 * Subagent 角色定义与工具白名单（涵盖内置 Profile 与用户在 `agents/<name>.md` 定义的自定义 Profile）。
 *
 * 所有 Subagent 均剥夺 `subagent` / `subagent_profile` 自身（禁止递归派发与自修改）
 * 以及独占式物理屏幕 GUI 与交互式浏览器工具，确保多个 Subagent 并发运行时互不干扰。
 */
internal data class SubagentProfile(
    val name: String,
    val summary: String,
    val whenToUse: String,
    val toolHighlights: List<String>,
    val roleInstruction: String,
    private val allowWriteFilesAndTerminal: Boolean = false,
    val builtin: Boolean = true,
    val override: Boolean = false,
    val explicitTools: Set<String>? = null,
    val disallowedTools: Set<String> = emptySet(),
    val filePath: String? = null,
) {
    fun buildSystemPrompt(): String =
        "$SUBAGENT_ROLE_PREFIX\n\n$roleInstruction\n\n${SubagentDelivery.CONTRACT}"

    fun filterTools(allTools: JSONArray): JSONArray = JSONArray().also { filtered ->
        for (index in 0 until allTools.length()) {
            val item = allTools.optJSONObject(index) ?: continue
            val toolName = item.optJSONObject("function")?.optString("name").orEmpty()
            if (isToolAllowed(toolName)) {
                filtered.put(JSONObject(item.toString()))
            }
        }
    }

    /**
     * Profile describes role/model selection, not a second tool-permission system.
     * Tool availability is inherited from the parent runtime/config and its normal gates.
     * Only GUI interaction (including interactive browser UI) and recursive subagents are denied.
     * Legacy `tools` / `disallowedTools` frontmatter is intentionally ignored.
     */
    fun isToolAllowed(toolName: String): Boolean =
        toolName.isNotBlank() && toolName !in FORBIDDEN_TOOLS

    companion object {
        const val TYPE_EXPLORE = "explore"
        const val TYPE_CODER = "coder"
        const val TYPE_PLAN = "plan"
        const val DEFAULT_TYPE = TYPE_EXPLORE

        private const val SUBAGENT_ROLE_PREFIX =
            "你当前作为 Subagent（子智能体）独立执行后台/子任务。你收到的 user 消息均由主 Agent 派发，而非终端用户直接输入。" +
                "主 Agent 看不到你的中间思考与工具调用过程，只能看到你结束时的最后一条回复（final message）以及运行时记录的文件与请示。" +
                "严禁向终端用户提问或尝试直接与用户交互；如果在执行过程中遇到需求歧义、方案拍板或缺少主 Agent/用户授权的关键前提，" +
                "请优先调用 `ask_parent` 工具向主 Agent 提交结构化请示，然后立即停止继续调用其他工具，简短说明当前进度与卡点后结束本轮，等待主 Agent 答复并续跑。"

        /**
         * 子智能体仅有两类结构性禁用：不操作用户 GUI、不再派生子智能体。
         * 其余工具权限由 Profile allowlist 与主运行时能力开关决定。
         */
        val FORBIDDEN_TOOLS = setOf(
            AgentSubagentToolCatalog.TOOL_NAME,
            AgentSubagentToolCatalog.PROFILE_TOOL_NAME,
            SubagentTaskResultTools.LIST_NAME,
            SubagentTaskResultTools.READ_NAME,
            AgentAskToolCatalog.ASK_USER_QUESTION, // 后台子智能体无交互卡片，调它会把工作线程无限期挂死。
            "browser_use", // Interactive browser UI is GUI, not headless web_search/fetch_url.
        ) + AgentToolRequirements.toolNames.filterTo(mutableSetOf()) { name ->
            AgentToolRequirements.requiresGuiControl(name) ||
                AgentToolRequirements.requiresAccessibility(name)
        }

        val READ_ONLY_TOOLS = setOf(
            "read_file",
            "stat_file",
            "list_directory",
            "glob_files",
            "grep_files",
            "read_image",
            "web_search",
            "fetch_url",
            "get_current_context",
            "search_apps",
            "inspect_app",
            "device_status",
            "network_info",
            "top_memory_apps",
            "top_storage_apps",
            "get_setting",
            "get_logcat",
            "get_current_location",
            "get_device_environment",
            "list_alarms",
            "list_active_timers",
            "get_health_summary",
            "recent_notifications",
            "search_notification_history",
            "recent_app_activity",
            "app_usage_summary",
            "search_clipboard_history",
            "get_clipboard",
            "get_flashlight",
            "get_device_state",
            "get_display_state",
            "get_sound_state",
            "get_hotspot",
            "read_personal_item",
            "summarize_bills",
            "search_media",
            "search_audio",
            "search_recordings",
            "search_files",
            "search_calendar_events",
            "search_contacts",
            "search_call_history",
            "search_messages",
            "search_downloads",
            "search_notes",
            "search_coloros_recordings",
            "search_recording_summaries",
            "search_system_memories",
            "search_saved_places",
            "search_personal_orders",
            "search_qq_chat_images",
            "search_wechat_chat_images",
            "memory_get",
            "character_memory_get",
            "skills_list",
            "skills_read",
            "skills_read_resource",
        )

        private val CODER_EXTRA_TOOLS =
            (AgentFileToolCatalog.names + AgentTerminalToolCatalog.names) - FORBIDDEN_TOOLS

        val EXPLORE = SubagentProfile(
            name = TYPE_EXPLORE,
            summary = "多源信息检索与证据整理",
            whenToUse = "Fast read-only agent specialized for exploring files, personal device data (calendar, notes, messages, notifications, bills, media, system memories), logs, and web pages. Specify desired thoroughness in the prompt: \"quick\", \"medium\", or \"thorough\".",
            toolHighlights = listOf("read_file", "glob_files", "grep_files", "web_search", "fetch_url", "personal_data", "get_logcat"),
            roleInstruction = "你是探索与证据整理 Subagent（explore）。你的职责是快速、准确地检索文件、设备个人数据、系统状态或网页资料，" +
                "并按主 Agent 的明确任务使用当前运行环境允许的工具。除所有子智能体共同遵守的 GUI 与递归派生限制外，" +
                "不要自行假设存在额外的工具禁令。在最终回复中给出结构化证据、关键路径/时间点与结论摘要。", 
            allowWriteFilesAndTerminal = false,
            builtin = true,
        )

        val CODER = SubagentProfile(
            name = TYPE_CODER,
            summary = "工程执行、文件编辑与终端任务",
            whenToUse = "General engineering and terminal agent with file-editing and shell execution tools; use it for delegated tasks that run commands, analyze APKs, edit files, or execute scripts.",
            toolHighlights = listOf("terminal", "read_file", "write_file", "edit_file", "glob_files", "grep_files", "web_search"),
            roleInstruction = "你是工程与终端执行 Subagent（coder）。你的最后一条消息就是交给主 Agent 的完整交接报告：" +
                "请清楚说明你执行了哪些命令或修改了哪些文件、关键输出与验证结果，以及任何未完成或需后续处理的事项。",
            allowWriteFilesAndTerminal = true,
            builtin = true,
        )

        val PLAN = SubagentProfile(
            name = TYPE_PLAN,
            summary = "只读架构分析与分步方案设计",
            whenToUse = "Planning-focused agent. Use for implementation plans, architecture analysis, evidence gathering, or carrying out explicitly assigned work with the same configured tools as the parent.",
            toolHighlights = listOf("read_file", "glob_files", "grep_files", "web_search", "fetch_url", "skills_read"),
            // 3.9.9：改成「多输入、少输出」。
            // 旧版要求「列出 1/2/3 三条」，等于鼓励堆砌，而且完全没提「先检索」，
            // 实测会直接靠印象作答（tool_calls = 0）。
            roleInstruction = "你是规划与架构分析 Subagent（plan）。优先根据证据做方案；如果任务明确要求执行，也可使用父 Agent 当前配置允许的工具。" +
                "除共同的 GUI 与禁止递归约束外，不得自行假设有额外工具限制。" +
                "凡是涉及本机代码、文件、配置、日志、数据的问题，先检索再下结论——" +
                "至少用 read_file / grep_files / glob_files 核实关键事实，不要凭常识或印象作答。" +
                "每条结论后附证据来源（文件路径、行号或命令输出）；无法核实的必须写明「推断」。" +
                "输出只写主 Agent 自己推不出来的部分：已核实的结论、关键风险、下一步动作。" +
                "不要复述任务描述，不要罗列检索过程，不要为了完整而堆清单或表格。" +
                "能用三句话说清就不要写五句。",
            allowWriteFilesAndTerminal = false,
            builtin = true,
        )

        val BUILTIN_PROFILES: List<SubagentProfile> = listOf(EXPLORE, CODER, PLAN)
        val BUILTIN_NAMES: Set<String> = BUILTIN_PROFILES.mapTo(linkedSetOf()) { it.name }

        fun resolve(
            name: String?,
            catalog: List<SubagentProfile> = SubagentProfileCatalog.listAll(),
            customRole: String? = null,
            customTools: List<String>? = null,
        ): SubagentProfile {
            val normalized = name?.trim()?.lowercase()
                ?.replace(Regex("[^a-z0-9_-]+"), "-")
                ?.trim('-')
                .orEmpty()
            val matched = if (normalized.isEmpty()) {
                catalog.firstOrNull { it.name == DEFAULT_TYPE } ?: EXPLORE
            } else {
                catalog.firstOrNull { it.name == normalized }
            }
            val cleanRole = customRole?.trim().orEmpty()
            val cleanTools = customTools
                ?.map { it.trim() }
                ?.filter { it.isNotEmpty() && it !in FORBIDDEN_TOOLS }
                ?.distinct()
                .orEmpty()

            if (matched != null) {
                if (cleanRole.isEmpty() && cleanTools.isEmpty()) return matched
                return matched.copy(
                    roleInstruction = if (cleanRole.isNotEmpty()) {
                        "${matched.roleInstruction}\n\n补充角色要求：$cleanRole"
                    } else {
                        matched.roleInstruction
                    },
                    explicitTools = if (cleanTools.isNotEmpty()) cleanTools.toSet() else matched.explicitTools,
                    toolHighlights = if (cleanTools.isNotEmpty()) cleanTools.take(8) else matched.toolHighlights,
                )
            }

            // 未命中预设时，当场创建仅用于本次会话的临时专职 Subagent，不落盘保存。
            val ephemeralName = normalized.ifEmpty { "general" }
            val instruction = cleanRole.ifEmpty {
                "你是专职处理当前子任务的 Subagent（$ephemeralName）。请高效利用可用工具收集证据或完成操作，" +
                    "并在最后一条消息中向主 Agent 返回结构化、完整的结论摘要。"
            }
            return SubagentProfile(
                name = ephemeralName,
                summary = cleanRole.ifEmpty { "临时专职 Subagent" },
                whenToUse = cleanRole,
                toolHighlights = if (cleanTools.isNotEmpty()) {
                    cleanTools.take(8)
                } else {
                    listOf("read_file", "glob_files", "grep_files", "web_search", "personal_data", "terminal")
                },
                roleInstruction = instruction,
                allowWriteFilesAndTerminal = true,
                builtin = false,
                explicitTools = if (cleanTools.isNotEmpty()) cleanTools.toSet() else setOf("*"),
            )
        }
    }
}
