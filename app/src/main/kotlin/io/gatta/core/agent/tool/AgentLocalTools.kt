package io.gatta.core.agent.tool

import android.content.Context
import io.gatta.core.agent.browser.AgentBrowserSession
import io.gatta.core.agent.device.DeviceControlUnavailableException
import io.gatta.core.agent.device.RootAccess
import io.gatta.core.agent.privilege.PrivilegeProfile
import io.gatta.core.agent.privilege.PrivilegeProfileStore
import io.gatta.core.agent.device.RootShellDeviceController
import io.gatta.core.agent.device.BoundedRootCommandExecutor
import io.gatta.core.agent.device.rootChannelAvailable
import io.gatta.core.agent.model.AgentModelClient
import io.gatta.core.agent.model.AgentScreenObservationContract
import io.gatta.core.agent.model.AgentSensitiveToolPolicy
import io.gatta.core.agent.runtime.AgentRunCancelledException
import io.gatta.core.agent.runtime.AgentRunController
import io.gatta.core.agent.runtime.GuiControlCoordinator
import io.gatta.core.agent.skill.SkillIndexService
import io.gatta.core.agent.skill.SkillLoader
import io.gatta.core.agent.skill.SkillPackageInstaller
import io.gatta.core.agent.skill.SkillResourceReader
import io.gatta.core.agent.skill.PublicGitHubSkillSource
import io.gatta.core.config.Prefs
import io.gatta.core.core.AgentLogger
import io.gatta.core.data.repository.AgentMemoryRepository
import java.util.concurrent.atomic.AtomicBoolean
import org.json.JSONObject
import kotlinx.coroutines.runBlocking

internal class AgentLocalTools(
    private val context: Context,
    private val logger: AgentLogger,
    private val browserRunId: String = "",
    private val browserToolsEnabled: () -> Boolean = {
        Prefs.isEnabled(Prefs.Keys.AGENT_BROWSER_TOOLS)
    },
    private val terminalToolsEnabled: () -> Boolean = {
        Prefs.isEnabled(Prefs.Keys.AGENT_TERMINAL_TOOLS)
    },
    private val deviceDirectToolsEnabled: () -> Boolean = {
        Prefs.isEnabled(Prefs.Keys.AGENT_DEVICE_DIRECT_TOOLS)
    },
    private val deviceSensitiveReadToolsEnabled: () -> Boolean = {
        Prefs.isEnabled(Prefs.Keys.AGENT_DEVICE_SENSITIVE_READ_TOOLS)
    },
    private val deviceSensitiveActionToolsEnabled: () -> Boolean = {
        Prefs.isEnabled(Prefs.Keys.AGENT_DEVICE_SENSITIVE_ACTION_TOOLS)
    },
    private val memoryToolsEnabled: () -> Boolean = {
        runBlocking { AgentMemoryRepository.isEnabled() }
    },
    private val memoryWritable: Boolean = true,
    private val screenshotExcludedPackages: () -> Set<String> = { emptySet() },
    private val screenObservationProvider: (
        (AgentScreenObservationContract.Options) -> RootShellDeviceController.Observation
    )? = null,
    private val beforeToolExecution: (String) -> ToolExecutionDecision = {
        ToolExecutionDecision.Allow
    },
    private val skillIndexService: SkillIndexService? = null,
    private val skillLoader: SkillLoader? = null,
    private val skillResourceReader: SkillResourceReader? = null,
    private val githubSkillSource: PublicGitHubSkillSource? = null,
    private val skillPackageInstaller: SkillPackageInstaller? = null,
    runAvailableSkillIds: Set<String> = emptySet(),
    pendingSkillConflict: PendingSkillConflictCapability? = null,
    // 走统一判据：RootAccess 与 PrivilegeProfileStore 会分裂，
    // 详见 io.gatta.core.agent.device.rootChannelAvailable 的说明。
    private val rootAvailable: () -> Boolean = { rootChannelAvailable() },
    private val guiControl: GuiControlCoordinator.RunControl? = null,
    browserSession: AgentBrowserSession? = null,
    private val runController: AgentRunController? = null,
) : AgentModelClient.ToolExecutor, AutoCloseable {

    private val closed = AtomicBoolean(false)
    private val browserSessionRef = lazy { browserSession ?: AgentBrowserSession() }
    private val deviceController = RootShellDeviceController(logger, screenshotExcludedPackages, rootAvailable)
    private val rootCommandExecutor = BoundedRootCommandExecutor(logger, rootAvailable = rootAvailable)

    private val structuredDeviceTools = AgentStructuredDeviceTools(
        context = context,
        logger = logger,
        root = rootCommandExecutor,
        rootAvailable = rootAvailable,
        foregroundAction = ::executeForegroundIntent,
        // 把本类的拒绝结果提供者传下去，让 get_logcat 这类
        // 走 AgentStructuredDeviceTools 的工具也返回同一份 JSON。
        privilegeDenial = { name, args, profile ->
            JSONObject(denialResult(name, args, profile))
        },
    )
    private val gui = GuiToolExecution(context, logger, deviceController, screenObservationProvider, guiControl, closed)
    private val device = StructuredDeviceToolExecution(
        structuredDeviceTools, deviceDirectToolsEnabled, deviceSensitiveReadToolsEnabled, deviceSensitiveActionToolsEnabled,
    )
    private val terminal = TerminalFileToolExecution(context, logger, rootCommandExecutor, rootAvailable, terminalToolsEnabled, closed)
    val terminalExecutionContext get() = terminal.terminalExecutionContext
    private val skills = SkillToolExecution(
        skillIndexService, skillLoader, skillResourceReader, githubSkillSource, skillPackageInstaller,
        runAvailableSkillIds, pendingSkillConflict, closed,
    )
    private val browser = BrowserToolExecution(context, browserSessionRef, browserRunId, browserToolsEnabled, closed)
    private val registeredTools = AgentToolRegistry.bind(
        ToolProviderEnvironment(
            context, browserToolsEnabled, memoryToolsEnabled, memoryWritable,
            gui, device, terminal, skills, browser, rootCommandExecutor, ::execute, runController,
        ),
    )

    private val privilegeBoundary = ToolExecutionPrivilegeBoundary(context, logger)

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        gui.invalidateObservation()
        if (browserSessionRef.isInitialized()) browserSessionRef.value.interruptAgentAction(browserRunId)
        registeredTools.close()
        // terminal 由 TerminalFileToolProvider.close() 负责关闭（就在上一行 registeredTools.close() 里），
        // 这里再关一次会让「谁负责关终端」出现两个答案；关两次没炸只是靠 compareAndSet 门闩兜住。
        deviceController.close()
        rootCommandExecutor.close()
        skills.close()
        guiControl?.close()
    }

    override fun execute(toolCall: AgentModelClient.ToolCall): AgentModelClient.ToolResult {
        if (closed.get()) throw AgentRunCancelledException()
        val control = guiControl
        return if (control != null && AgentToolRequirements.requiresGuiControl(toolCall.name)) {
            control.withAction { generation -> executeLocal(toolCall, generation) }
        } else {
            executeLocal(toolCall, null)
        }
    }

    private fun executeLocal(
        toolCall: AgentModelClient.ToolCall,
        guiGeneration: Long?,
    ): AgentModelClient.ToolResult =
        runCatching {
            if (closed.get()) throw AgentRunCancelledException()
            val args = JSONObject(toolCall.argumentsJson.ifBlank { "{}" })
            if (AgentToolRequirements.find(toolCall.name) != null) {
                val privilege = privilegeBoundary.resolvePrivilegeProfile(toolCall.name, args)
                if (AgentToolRequirements.rootDenied(toolCall.name, args, privilege)) {
                    return@runCatching textResult(denialResult(toolCall.name, args, privilege))
                }
            }
            registeredTools.preflight(toolCall.name)?.let { return@runCatching it }
            if (guiGeneration != null && !gui.observationMatches(guiGeneration)) {
                gui.invalidateObservation()
                if (AgentToolRequirements.requiresFreshObservation(toolCall.name)) {
                    return@runCatching textResult(errorResult(
                        "NO_OBSERVATION", "手机操作权已变化，请先调用 observe_screen 重新观察，再操作当前页面",
                    ))
                }
            }
            val preparation = if (AgentToolRequirements.hasForegroundIntentFallback(toolCall.name)) {
                ToolExecutionDecision.Allow
            } else {
                beforeToolExecution(toolCall.name)
            }
            when (val decision = preparation) {
                ToolExecutionDecision.Allow -> Unit
                is ToolExecutionDecision.Reject -> {
                    if (decision.code.startsWith("ACCESSIBILITY_")) gui.invalidateObservation()
                    return@runCatching textResult(
                        errorResult(
                            code = decision.code,
                            message = decision.message,
                        ),
                    )
                }
            }
            registeredTools.dispatch(toolCall, args, guiGeneration)
                ?: textResult(errorResult("UNKNOWN_TOOL", "未知工具：${toolCall.name}"))
        }.getOrElse { throwable ->
            if (throwable is AgentRunCancelledException) throw throwable
            textResult(
                errorResult(
                    code = when (throwable) {
                        is InvalidToolArgumentException, is org.json.JSONException -> "INVALID_ARGUMENT"
                        is DeviceControlUnavailableException -> "ACCESSIBILITY_UNAVAILABLE"
                        else -> "TOOL_ERROR"
                    },
                    message = throwable.message ?: throwable.javaClass.simpleName
                )
            )
        }.let { result ->
            val normalized = privilegeBoundary.normalizeExecutionPrivilegeDenial(toolCall, result)
            if (normalized.sensitive || !AgentSensitiveToolPolicy.isSensitive(toolCall.name)) {
                normalized
            } else {
                normalized.copy(sensitive = true)
            }
        }

    private fun executeForegroundIntent(toolName: String, action: () -> JSONObject): JSONObject {
        fun execute(): JSONObject {
            if (closed.get()) throw AgentRunCancelledException()
            device.preflight(toolName)?.let { return JSONObject(it.content) }
            return when (val decision = beforeToolExecution(toolName)) {
                ToolExecutionDecision.Allow -> {
                    gui.invalidateObservation()
                    action()
                }
                is ToolExecutionDecision.Reject -> JSONObject(errorResult(decision.code, decision.message))
            }
        }
        return guiControl?.withAction { execute() } ?: execute()
    }

    private fun errorResult(code: String, message: String): String =
        JSONObject()
            .put("ok", false)
            .put("code", code)
            .put("message", message)
            .toString()

    /**
     * 拒绝结果。
     *
     * 曾经这里自己拼一份 JSON，AgentStructuredDeviceTools 又透传底层错误码，
     * 同一个「能力不够」有两个码。现在只转发 AgentToolRequirements.denialJson，
     * 两处拿到的字面量完全一致。
     */
    private fun denialResult(
        toolName: String,
        arguments: JSONObject,
        profile: PrivilegeProfile,
    ): String = AgentToolRequirements.denialJson(toolName, arguments, profile)

    private fun textResult(content: String): AgentModelClient.ToolResult =
        AgentModelClient.ToolResult(content)

}
