package io.gatta.core.agent.mcp

import io.gatta.core.data.model.McpProtocolMode
import io.gatta.core.data.model.McpServerSetting
import io.gatta.core.data.model.McpToolDefinition
import io.gatta.core.data.model.McpTransport
import org.json.JSONObject

/**
 * MCP 传输层的统一门面。
 *
 * 上层（McpToolExecutor、McpServerManager）只认这个接口，
 * 不再关心对面是 HTTP 端点还是本机子进程。
 */
internal interface McpClient : AutoCloseable {
    data class Discovery(
        val protocolVersion: String,
        val tools: List<McpToolDefinition>,
        val cacheTtlMs: Long?,
    )

    fun discoverTools(): Discovery

    fun callTool(tool: McpToolDefinition, arguments: JSONObject): JSONObject
}

/** 按 transport 造客户端。这是全 App 唯一一处「HTTP 还是 stdio」的分叉。 */
internal object McpClients {
    fun open(server: McpServerSetting, bearerToken: String?): McpClient =
        if (server.transport == McpTransport.STDIO) {
            McpStdioClient(McpStdioLaunchSpec.from(server))
        } else {
            McpHttpAdapter(McpHttpClient(server, bearerToken))
        }
}

/** HTTP 实现的薄适配：不动 McpHttpClient 既有语义，只把内部 Discovery 换到门面上。 */
private class McpHttpAdapter(
    private val inner: McpHttpClient,
) : McpClient {
    override fun discoverTools(): McpClient.Discovery {
        val discovered = inner.discoverTools()
        return McpClient.Discovery(
            protocolVersion = discovered.protocolVersion,
            tools = discovered.tools,
            cacheTtlMs = discovered.cacheTtlMs,
        )
    }

    override fun callTool(tool: McpToolDefinition, arguments: JSONObject): JSONObject =
        inner.callTool(tool, arguments)

    override fun close() {
        inner.close()
    }
}

private const val MAX_TOOL_TITLE_CHARS = 160
private const val MAX_TOOL_DESCRIPTION_CHARS = 2_000

/**
 * tools/list 里单条工具声明的解析。HTTP 与 stdio 共用，避免两处走样。
 *
 * inputSchema 缺失时按空对象处理：MCP 规范允许工具不带参数，
 * 而执行侧需要的是一个可序列化的 object。
 */
internal fun parseMcpToolDefinition(source: JSONObject): McpToolDefinition {
    val annotations = source.optJSONObject("annotations")
    return McpToolDefinition(
        name = source.optString("name").trim(),
        title = source.optString("title").ifBlank {
            annotations?.optString("title").orEmpty()
        }.take(MAX_TOOL_TITLE_CHARS),
        description = source.optString("description").take(MAX_TOOL_DESCRIPTION_CHARS),
        inputSchemaJson = (source.optJSONObject("inputSchema") ?: JSONObject()).toString(),
        readOnlyHint = annotations?.nullableBoolean("readOnlyHint"),
        destructiveHint = annotations?.nullableBoolean("destructiveHint"),
        idempotentHint = annotations?.nullableBoolean("idempotentHint"),
        openWorldHint = annotations?.nullableBoolean("openWorldHint"),
    )
}

/** JSON null 与「没有这个键」必须区分：前者要变成 null，后者才是默认值。 */
private fun JSONObject.nullableBoolean(key: String): Boolean? =
    if (has(key) && !isNull(key)) optBoolean(key) else null

/** 握手里协商出的版本号要能落地成可读字符串；明显畸形的版本直接拒绝。 */
internal fun isPlausibleProtocolVersion(value: String): Boolean =
    (value.isNotBlank() && Regex("^[0-9]{4}-[0-9]{2}-[0-9]{2}$").matches(value)) ||
        value == McpProtocolMode.LATEST ||
        value == McpProtocolMode.LEGACY
