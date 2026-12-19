package io.gatta.core.agent.tool

import io.gatta.core.agent.model.AgentModelClient
import org.json.JSONArray
import org.json.JSONObject

/**
 * 终端、文件与图片读取域。
 *
 * 这是 P2 里第一个「声明、权限、执行同一处」的完整迁移样例：
 * - 声明：`AgentTerminalToolCatalog` / `AgentFileToolCatalog` / `AgentFileVisionToolCatalog`，
 *   三个文件已从 `agent/model/` 移入 `agent/tool/`，与 provider 同包；
 * - 权限：11 个工具统一 [RootRequirement.PARTIAL]。`identity=root` 的参数级抬档仍在
 *   `AgentToolRequirements.effectiveRequiredTier`，因为它要看参数而不是工具名；
 * - 执行：`TerminalFileToolExecution`，它本身已实现 [BoundToolProvider]。
 *
 * 与旧结构相比，新增一个终端或文件工具只需改两处：本文件（名字与权限）与对应 catalog（schema），
 * 不必再去 `AgentToolRequirements` 的旧表补一行。
 */
internal object TerminalFileToolProvider : AgentToolProvider {
    override val slot: ToolCatalogSlot = ToolCatalogSlot.TERMINAL

    override val requirements: Map<String, LocalToolRequirement> = buildMap {
        val names = AgentFileVisionToolCatalog.names + AgentTerminalToolCatalog.names + AgentFileToolCatalog.names + setOf(GdriveRcloneTool.NAME)
        for (name in names) {
            check(put(name, LocalToolRequirement(RootRequirement.PARTIAL)) == null) {
                "Duplicate terminal tool: " + name
            }
        }
    }

    override fun declare(tools: JSONArray, options: ToolProviderOptions) {
        if (!options.terminalTools) return
        AgentFileVisionToolCatalog.appendTo(tools)
        AgentTerminalToolCatalog.appendTo(tools)
        AgentFileToolCatalog.appendTo(tools)
        GdriveRcloneTool.appendSchema(tools)
    }

    override fun bind(environment: ToolProviderEnvironment): BoundToolProvider = object : BoundToolProvider {
        override fun execute(name: String, args: JSONObject): AgentModelClient.ToolResult =
            environment.terminal.execute(name, args)

        override fun dispatch(
            call: AgentModelClient.ToolCall,
            args: JSONObject,
            guiGeneration: Long?,
        ): AgentModelClient.ToolResult = environment.terminal.execute(call.name, args)

        /** 终端控制器靠 close 中断所有会话，不能在这里吞掉。 */
        override fun close() = environment.terminal.close()
    }
}
