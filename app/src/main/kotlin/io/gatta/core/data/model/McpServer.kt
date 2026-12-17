package io.gatta.core.data.model

import kotlinx.serialization.Serializable

internal object McpProtocolMode {
    const val AUTO = "auto"
    const val LATEST = "2026-07-28"
    const val LEGACY = "2025-11-25"
}

internal object McpAuthorizationType {
    const val NONE = "none"
    const val BEARER = "bearer"
}

/**
 * 传输方式。
 *
 * HTTP 是原有的 streamable HTTP（含旧版 initialize 协商）；
 * STDIO 是本机子进程，用 stdin/stdout 跑 JSON-RPC。
 */
internal object McpTransport {
    const val HTTP = "http"
    const val STDIO = "stdio"

    val ALL: List<String> = listOf(HTTP, STDIO)

    fun isKnown(value: String): Boolean = value in ALL
}

@Serializable
internal data class McpToolDefinition(
    val name: String,
    val title: String = "",
    val description: String = "",
    val inputSchemaJson: String,
    val readOnlyHint: Boolean? = null,
    val destructiveHint: Boolean? = null,
    val idempotentHint: Boolean? = null,
    val openWorldHint: Boolean? = null,
)

/**
 * 新字段一律追加在末尾：既有调用方多用命名参数，但位置构造同样存在，
 * 插在中间会让同名 String 参数错位且不报编译错——这是最容易埋的雷。
 */
@Serializable
internal data class McpServerSetting(
    val id: String,
    val name: String,
    val url: String = "",
    val enabled: Boolean = true,
    val protocolMode: String = McpProtocolMode.AUTO,
    val authorizationType: String = McpAuthorizationType.NONE,
    val tools: List<McpToolDefinition> = emptyList(),
    val enabledToolNames: Set<String> = emptySet(),
    val createdAt: Long = System.currentTimeMillis(),
    val sortOrder: Int = 0,
    val lastRefreshedAt: Long? = null,
    val lastProtocolVersion: String? = null,
    val toolsExpireAt: Long? = null,
    val transport: String = McpTransport.HTTP,
    /** stdio 专用：已经切好的 argv，落库前由 parseMcpCommandLine 生成。 */
    val stdioCommand: List<String> = emptyList(),
    /** stdio 专用：子进程环境变量。 */
    val stdioEnv: Map<String, String> = emptyMap(),
    /** stdio 专用：子进程工作目录，空表示继承当前目录。 */
    val stdioWorkDir: String = "",
    /** stdio 专用：是否经 su 启动。无 root 通道时启动会直接失败并给出原因。 */
    val stdioAsRoot: Boolean = false,
) {
    val isStdio: Boolean get() = transport == McpTransport.STDIO

    val activeTools: List<McpToolDefinition>
        get() = if (!enabled) {
            emptyList()
        } else {
            tools.filter { it.name in enabledToolNames }
        }

    /** 展示用的一行启动命令；不在这里做 shell 转义。 */
    val stdioDisplay: String
        get() = stdioCommand.joinToString(" ")
}
