package io.gatta.core.agent.tool

import android.content.Context
import io.gatta.core.agent.browser.AgentBrowserSession
import io.gatta.core.agent.model.AgentModelClient
import io.gatta.core.agent.runtime.AgentRunCancelledException
import java.util.concurrent.atomic.AtomicBoolean
import org.json.JSONObject

internal class BrowserToolExecution(
    private val context: Context,
    private val browserSessionRef: Lazy<AgentBrowserSession>,
    private val browserRunId: String,
    private val browserToolsEnabled: () -> Boolean,
    private val closed: AtomicBoolean,
) {
    fun execute(args: JSONObject, toolCallId: String): AgentModelClient.ToolResult {
        if (!browserToolsEnabled()) {
            return textResult(errorResult("BROWSER_TOOLS_DISABLED", "请先启用网页浏览工具"))
        }
        val result = browserSessionRef.value.execute(
            context = context,
            args = args,
            runId = browserRunId,
            toolCallId = toolCallId,
            checkCancellation = { if (closed.get()) throw AgentRunCancelledException() },
        )
        return AgentModelClient.ToolResult(
            content = result.content,
            images = result.images.map { image ->
                AgentModelClient.ModelImage(
                    reference = image.dataUrl,
                    mimeType = image.mimeType,
                    bytes = image.bytes,
                    width = image.width,
                    height = image.height,
                    source = "agent_browser",
                    preserveOriginal = true,
                )
            },
        )
    }

    private fun errorResult(code: String, message: String): String =
        JSONObject()
            .put("ok", false)
            .put("code", code)
            .put("message", message)
            .toString()

    private fun textResult(content: String): AgentModelClient.ToolResult =
        AgentModelClient.ToolResult(content)

}
