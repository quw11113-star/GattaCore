package io.gatta.core.agent.tool

import android.content.Context
import io.gatta.core.agent.device.RootAccess
import io.gatta.core.agent.device.BoundedRootCommandExecutor
import io.gatta.core.agent.model.AgentModelClient
import io.gatta.core.agent.runtime.AgentAppContext
import io.gatta.core.agent.terminal.TerminalExecutionContext
import io.gatta.core.agent.terminal.DetachedTaskSupervisor
import io.gatta.core.agent.terminal.LinuxEnvironmentPaths
import io.gatta.core.agent.terminal.terminalEnvironment
import io.gatta.core.agent.terminal.RootShellTerminalController
import io.gatta.core.agent.terminal.SharedFolderMounts
import io.gatta.core.core.AgentLogger
import io.gatta.core.data.repository.LinuxEnvironmentSettingsRepository
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import org.json.JSONObject

internal class TerminalFileToolExecution(
    context: Context,
    logger: AgentLogger,
    rootCommandExecutor: BoundedRootCommandExecutor,
    rootAvailable: () -> Boolean,
    private val terminalToolsEnabled: () -> Boolean,
    private val closed: AtomicBoolean,
) : BoundToolProvider {
    private val imageTools = AgentImageTools(context, rootCommandExecutor, rootAvailable)
    val terminalExecutionContext = LinuxEnvironmentSettingsRepository.current(context).terminalEnvironment.let { environment ->
        TerminalExecutionContext(
            linuxEnvironment = environment,
            linuxRootfsPath = LinuxEnvironmentPaths.rootfsDir(context, checkNotNull(environment.linuxDistribution)).absolutePath,
        )
    }
    private val terminalController = RootShellTerminalController(
        logger = logger,
        rootAvailable = rootAvailable,
        executionContext = terminalExecutionContext,
        backgroundJobs = io.gatta.core.agent.terminal.TerminalRuntime.backgroundJobs(context),
        detachedSupervisor = io.gatta.core.agent.terminal.TerminalRuntime.detachedSupervisor(context),
        linuxSharedMountsProvider = { SharedFolderMounts.current() },
    )

    override fun close() = terminalController.interruptAll()

    override fun execute(name: String, args: JSONObject): AgentModelClient.ToolResult {
        if (!terminalToolsEnabled()) {
            return textResult(errorResult("TERMINAL_TOOLS_DISABLED", "请先启用终端/文件工具"))
        }
        return when (name) {
            "read_image" -> imageTools.readImage(args)
            in AgentTerminalToolCatalog.names -> textResult(
                if (name == "terminal" && args.optString("action").equals("check_root", ignoreCase = true)) checkRoot()
                else terminalController.executeTool(name, args),
            )
            in AgentFileToolCatalog.names -> textResult(terminalController.fileTool(name, args))
            GdriveRcloneTool.NAME -> GdriveRcloneTool.execute(
                runTerminal = { toolName, toolArgs -> textResult(terminalController.executeTool(toolName, toolArgs)) },
                args = args,
            )
            else -> textResult(errorResult("UNKNOWN_TOOL", "未知工具：$name"))
        }
    }

    private fun checkRoot(): String {
        val probe = RootAccess.request(requireContext())
        kotlinx.coroutines.runBlocking {
            while (probe.isActive && !closed.get()) kotlinx.coroutines.delay(100)
        }
        if (closed.get()) return errorResult("CANCELLED", "已取消等待 Root 检测")
        val state = RootAccess.state.value
        return JSONObject().put("ok", true).put("tool", "terminal").put("action", "check_root")
            .put("root_available", state.isGranted).put("status", state.status.name.lowercase(Locale.ROOT))
            .put("checking", state.isChecking).put("su_present", state.suPresent)
            .put("uid", if (state.isGranted) 0 else JSONObject.NULL)
            .put("message", if (state.isGranted) "已确认 Root 授权；后续新命令默认使用 Root" else
                "尚未确认 Root 授权；请根据 status 检查授权或检测结果，默认 user 不表示终端不支持 Root")
            .toString()
    }

    private fun requireContext(): Context =
        AgentAppContext.resolve()
            ?: error("无法获取 Android 进程 Context")

    private fun errorResult(code: String, message: String): String =
        JSONObject()
            .put("ok", false)
            .put("code", code)
            .put("message", message)
            .toString()

    private fun textResult(content: String): AgentModelClient.ToolResult =
        AgentModelClient.ToolResult(content)

}
