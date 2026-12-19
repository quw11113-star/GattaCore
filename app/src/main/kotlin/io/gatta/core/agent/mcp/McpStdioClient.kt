package io.gatta.core.agent.mcp

import io.gatta.core.data.model.McpToolDefinition
import java.io.IOException
import java.util.concurrent.atomic.AtomicLong
import org.json.JSONArray
import org.json.JSONObject

/**
 * stdio 传输：MCP 服务器作为一个本机子进程，stdin/stdout 走 JSON-RPC。
 *
 * 帧格式一行一个 JSON（UTF-8，换行结尾），不用 LSP 的 Content-Length 头。
 * 握手只做一次；进程意外死掉最多重启 McpStdioLimits.MAX_RESTARTS 次。
 */
internal class McpStdioClient(
    private val spec: McpStdioLaunchSpec,
) : McpClient {
    private val lifecycleLock = Any()
    private val requestIds = AtomicLong(1)

    private var process: McpStdioProcess? = null
    private var negotiatedVersion: String = ""
    private var hasStartedOnce = false
    private var restarts = 0
    private var closed = false

    override fun discoverTools(): McpClient.Discovery {
        ensureStarted()
        val tools = mutableListOf<McpToolDefinition>()
        var cacheTtlMs: Long? = null
        var cursor: String? = null
        repeat(McpStdioLimits.MAX_LIST_PAGES) {
            val params = JSONObject()
            cursor?.let { params.put("cursor", it) }
            val result = request("tools/list", params, McpStdioLimits.REQUEST_TIMEOUT_MS)
            val pageTtl = result.optLong("ttlMs", -1L)
            if (pageTtl >= 0L) {
                cacheTtlMs = cacheTtlMs?.let { minOf(it, pageTtl) } ?: pageTtl
            }
            val page = result.optJSONArray("tools") ?: JSONArray()
            for (index in 0 until page.length()) {
                if (tools.size >= McpStdioLimits.MAX_DISCOVERED_TOOLS) break
                page.optJSONObject(index)?.let { item ->
                    if (item.optString("name").isNotBlank()) {
                        tools += parseMcpToolDefinition(item)
                    }
                }
            }
            cursor = result.optString("nextCursor").takeIf { it.isNotBlank() }
            if (cursor == null || tools.size >= McpStdioLimits.MAX_DISCOVERED_TOOLS) {
                return McpClient.Discovery(negotiatedVersion, tools, cacheTtlMs)
            }
        }
        return McpClient.Discovery(negotiatedVersion, tools, cacheTtlMs)
    }

    override fun callTool(tool: McpToolDefinition, arguments: JSONObject): JSONObject {
        ensureStarted()
        val params = JSONObject()
            .put("name", tool.name)
            .put("arguments", arguments)
        return request("tools/call", params, McpStdioLimits.CALL_TIMEOUT_MS)
    }

    override fun close() {
        val target = synchronized(lifecycleLock) {
            if (closed) return
            closed = true
            process.also { process = null }
        }
        target?.shutdown()
    }

    /**
     * 保证「有活进程且已完成 initialize」。
     * 已就绪时直接返回协商版本，不重复握手。
     */
    private fun ensureStarted() {
        synchronized(lifecycleLock) {
            if (closed) throw McpStdioClosedException()
            val current = process
            if (current != null && current.isAlive() && negotiatedVersion.isNotBlank()) return
            if (current != null) {
                process = null
                negotiatedVersion = ""
                current.shutdown()
            }
            if (restarts >= McpStdioLimits.MAX_RESTARTS) {
                throw McpStdioRestartLimitException(restarts)
            }
            val started = McpStdioProcess(spec)
            if (hasStartedOnce) restarts += 1
            hasStartedOnce = true
            process = started
            try {
                negotiatedVersion = handshake(started)
            } catch (failure: Throwable) {
                process = null
                negotiatedVersion = ""
                started.shutdown()
                throw failure
            }
        }
    }

    private fun handshake(target: McpStdioProcess): String {
        val initialized = requestOn(
            target = target,
            method = "initialize",
            params = JSONObject()
                .put("protocolVersion", McpStdioLimits.DEFAULT_PROTOCOL_VERSION)
                .put("capabilities", JSONObject())
                .put(
                    "clientInfo",
                    JSONObject()
                        .put("name", "Gatta Core")
                        .put("version", McpStdioLimits.CLIENT_VERSION),
                ),
            timeoutMs = McpStdioLimits.STARTUP_TIMEOUT_MS,
        )
        val agreed = initialized.optString("protocolVersion")
            .ifBlank { McpStdioLimits.DEFAULT_PROTOCOL_VERSION }
        if (!isPlausibleProtocolVersion(agreed)) {
            throw McpStdioProtocolException("MCP 服务器返回了无法识别的协议版本：$agreed")
        }
        notifyOn(target, "notifications/initialized", JSONObject())
        return agreed
    }

    private fun request(method: String, params: JSONObject, timeoutMs: Long): JSONObject {
        val target = synchronized(lifecycleLock) {
            requireNotNull(process) { "MCP stdio 会话尚未启动" }
        }
        return requestOn(target, method, params, timeoutMs)
    }

    private fun requestOn(
        target: McpStdioProcess,
        method: String,
        params: JSONObject,
        timeoutMs: Long,
    ): JSONObject {
        if (!target.isAlive()) throw McpStdioChannelException("MCP stdio 通道不可用：$method")
        val id = requestIds.getAndIncrement()
        target.register(id)
        val message = JSONObject()
            .put("jsonrpc", "2.0")
            .put("id", id)
            .put("method", method)
            .put("params", params)
        val response = try {
            target.write(message)
            target.await(id, timeoutMs)
        } catch (failure: IOException) {
            throw McpStdioChannelException("MCP stdio 写入失败：$method")
        } finally {
            target.unregister(id)
        }
        if (response == null) {
            if (!target.isAlive()) throw McpStdioChannelException(target.failureSummary())
            throw McpStdioTimeoutException(method, timeoutMs)
        }
        response.optJSONObject("error")?.let { error ->
            throw McpStdioRpcException(error.optInt("code"), error.optString("message").take(200))
        }
        val rawId = response.opt("id")
        if (rawId == null || rawId == JSONObject.NULL || rawId.toString() != id.toString()) {
            throw McpStdioProtocolException("MCP stdio 响应 id 不匹配")
        }
        return response.optJSONObject("result")
            ?: throw McpStdioProtocolException("MCP stdio 响应缺少 result")
    }

    private fun notifyOn(target: McpStdioProcess, method: String, params: JSONObject) {
        val message = JSONObject()
            .put("jsonrpc", "2.0")
            .put("method", method)
            .put("params", params)
        target.write(message)
    }
}
