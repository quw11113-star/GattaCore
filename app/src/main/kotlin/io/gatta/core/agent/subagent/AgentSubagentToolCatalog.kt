package io.gatta.core.agent.subagent

import io.gatta.core.agent.model.AgentToolSchema
import org.json.JSONArray
import org.json.JSONObject

/**
 * 声明给主 Agent 的 `subagent` 与 `subagent_profile` 工具 Schema。
 */
internal object AgentSubagentToolCatalog {
    const val TOOL_NAME = "subagent"
    const val PROFILE_TOOL_NAME = "subagent_profile"

    val names = setOf(TOOL_NAME, PROFILE_TOOL_NAME)

    fun appendSchemas(
        tools: JSONArray,
        profiles: List<SubagentProfile> = SubagentProfileCatalog.listAll(),
    ) {
        tools.put(schema(profiles))
        tools.put(profileToolSchema())
    }

    fun schema(
        profiles: List<SubagentProfile> = SubagentProfileCatalog.listAll(),
    ): JSONObject {
        val profileLines = profiles.joinToString("\n") { profile ->
            val tag = if (profile.builtin) "" else " [custom]"
            "- ${profile.name}$tag: ${profile.whenToUse} (Example tools, not a permission limit: ${profile.toolHighlights.joinToString(", ")})"
        }
        val description = buildString {
            append("Launch a subagent in an isolated context to handle an autonomous subtask and return a concise summary. ")
            append("You can freely spawn as many specialized ephemeral subagents as needed for the conversation without saving them to disk, ")
            append("or use one of the preset types below. When multiple independent subtasks can run in parallel, issue multiple `subagent` tool calls in the same turn — the runtime executes them concurrently.\n\n")
            append("Writing the prompt:\n")
            append("- A fresh subagent starts with zero conversation history. State the goal clearly and include any known file paths, expected output file paths/formats, workspace environment (`android` or `linux`), time ranges, package names, or constraints.\n")
            append("- Prefer resuming an existing subagent (pass its `resume` id) when continuing earlier work so it retains its prior context.\n")
            append("- For ad-hoc specialized roles (e.g. `bill-analyzer`, `log-auditor`, `schedule-checker`), pass the role name in `subagent_type` and optionally specify `role` — it runs immediately as an ephemeral subagent. Tool access inherits the parent runtime/configuration; only GUI interaction, user-question prompts, and recursive subagent tools are blocked.\n")
            append("- Synchronous subagent output is returned in this call. Detached async tasks return a task_id; use `subagent_tasks` to list this conversation's tasks and `subagent_task_result` to read a completed (or failed/timed-out partial) result, including the runtime-verified `files` list (`path`, `tool`, `environment`, `identity`, `size_bytes`). Read or verify key files with matching `environment`/`identity` before summarizing for the user.\n\n")
            append("Preset agent types (or pass any custom kebab-case `subagent_type` for an ephemeral subagent):\n")
            append(profileLines)
        }
        return AgentToolSchema.tool(
            name = TOOL_NAME,
            description = description,
            properties = AgentToolSchema.props(
                "prompt" to AgentToolSchema.str("Complete task instructions and necessary context for the subagent.", maxLength = 16_000, minLength = 1),
                "description" to AgentToolSchema.str("Short task label (3-5 words) displayed in the timeline UI.", maxLength = 120, minLength = 1),
                "subagent_type" to AgentToolSchema.str(
                    "Preset type (\"explore\", \"coder\", \"plan\", or a saved custom profile) OR any ad-hoc kebab-case role name (e.g. \"bill-analyzer\", \"apk-inspector\") to spawn an ephemeral specialized subagent on the fly. Defaults to \"explore\" when omitted. Do not set when `resume` is provided.",
                    maxLength = 48,
                ),
                "role" to AgentToolSchema.str(
                    "Optional system role or persona instructions for an ad-hoc ephemeral subagent (only used for this subagent instance, not saved to disk).",
                    maxLength = 2_000,
                ),
                "resume" to AgentToolSchema.str(
                    "Optional subagent_id from a previous `subagent` result in this conversation to continue its existing context. Only works while that subagent is still alive in this process; use `resume_task_id` to continue a durable task after a restart.",
                    maxLength = 64,
                ),
                "resume_task_id" to AgentToolSchema.str(
                    "Restart a finished async task with its persisted history: pass the task_id of an earlier task to continue from where it stopped (works after a process restart). Cannot be combined with `resume`.",
                    maxLength = 64,
                ),
                "timeout_seconds" to AgentToolSchema.int(
                    "Deadline for this run in seconds; defaults to the scheduler deadline. 0 keeps the default. Timed-out tasks keep their partial progress in the task center.",
                    min = 0,
                    max = 21_600,
                ),
            ),
            "prompt",
            "description",
            additionalProperties = false,
        )
    }

    fun profileToolSchema(): JSONObject = AgentToolSchema.tool(
        name = PROFILE_TOOL_NAME,
        description = "Manage persistent reusable Subagent templates (`agents/<name>.md`). ONLY call `save` or `delete` when the user explicitly asks to save a reusable custom Subagent template for future sessions. For spawning specialized subagents to do work during a conversation, call `subagent` directly with an ad-hoc `subagent_type` and `role` without saving a profile.",
        properties = AgentToolSchema.props(
            "action" to AgentToolSchema.enumStr(
                "Action to perform: list all subagent profiles, get one profile's details, save (create/update) a custom subagent profile in `agents/<name>.md`, or delete a custom profile.",
                "list", "get", "save", "delete",
            ),
            "name" to AgentToolSchema.str(
                "Subagent profile name in kebab-case (e.g. \"bill-analyzer\", \"log-auditor\"). Required for get, save, and delete.",
                maxLength = 48,
            ),
            "description" to AgentToolSchema.str(
                "Required for save: concise one-line summary of what this custom subagent does.",
                maxLength = 240,
            ),
            "when_to_use" to AgentToolSchema.str(
                "Optional for save: guidance on when the main agent should delegate to this subagent.",
                maxLength = 500,
            ),
            "prompt" to AgentToolSchema.str(
                "Required for save: system instructions / role prompt for the custom subagent.",
                maxLength = 16_000,
            ),
        ),
        "action",
        additionalProperties = false,
    )
}
