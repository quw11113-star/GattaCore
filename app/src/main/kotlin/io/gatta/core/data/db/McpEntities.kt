package io.gatta.core.data.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey
import io.gatta.core.data.model.McpServerSetting
import io.gatta.core.data.model.McpToolDefinition
import io.gatta.core.data.model.McpTransport
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.SetSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

/**
 * 新列都带 defaultValue，且与 MIGRATION_27_28 的 SQL 字面完全一致——
 * Room 打开库时会逐列比对 defaultValue，两处写法不一致会抛
 * 「Migration didn't properly handle mcp_servers」。
 */
@Entity(tableName = "mcp_servers")
internal data class McpServerEntity(
    @PrimaryKey val id: String,
    val name: String,
    val url: String,
    val enabled: Boolean,
    @ColumnInfo(name = "protocol_mode") val protocolMode: String,
    @ColumnInfo(name = "authorization_type") val authorizationType: String,
    @ColumnInfo(name = "tools_json") val toolsJson: String,
    @ColumnInfo(name = "enabled_tool_names_json") val enabledToolNamesJson: String,
    @ColumnInfo(name = "created_at") val createdAt: Long,
    @ColumnInfo(name = "sort_order") val sortOrder: Int,
    @ColumnInfo(name = "last_refreshed_at") val lastRefreshedAt: Long?,
    @ColumnInfo(name = "last_protocol_version") val lastProtocolVersion: String?,
    @ColumnInfo(name = "tools_expire_at") val toolsExpireAt: Long?,
    @ColumnInfo(name = "transport", defaultValue = "'http'") val transport: String = "http",
    @ColumnInfo(name = "stdio_command_json", defaultValue = "'[]'") val stdioCommandJson: String = "[]",
    @ColumnInfo(name = "stdio_env_json", defaultValue = "'{}'") val stdioEnvJson: String = "{}",
    @ColumnInfo(name = "stdio_work_dir", defaultValue = "''") val stdioWorkDir: String = "",
    @ColumnInfo(name = "stdio_as_root", defaultValue = "0") val stdioAsRoot: Boolean = false,
)

private val mcpJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
}

private val stringListSerializer = ListSerializer(String.serializer())
private val stringMapSerializer = MapSerializer(String.serializer(), String.serializer())

internal fun McpServerSetting.toEntity(): McpServerEntity = McpServerEntity(
    id = id,
    name = name,
    url = url,
    enabled = enabled,
    protocolMode = protocolMode,
    authorizationType = authorizationType,
    toolsJson = mcpJson.encodeToString(ListSerializer(McpToolDefinition.serializer()), tools),
    enabledToolNamesJson = mcpJson.encodeToString(SetSerializer(String.serializer()), enabledToolNames),
    createdAt = createdAt,
    sortOrder = sortOrder,
    lastRefreshedAt = lastRefreshedAt,
    lastProtocolVersion = lastProtocolVersion,
    toolsExpireAt = toolsExpireAt,
    transport = transport,
    stdioCommandJson = mcpJson.encodeToString(stringListSerializer, stdioCommand),
    stdioEnvJson = mcpJson.encodeToString(stringMapSerializer, stdioEnv),
    stdioWorkDir = stdioWorkDir,
    stdioAsRoot = stdioAsRoot,
)

internal fun McpServerEntity.toDomain(): McpServerSetting = McpServerSetting(
    id = id,
    name = name,
    url = url,
    enabled = enabled,
    protocolMode = protocolMode,
    authorizationType = authorizationType,
    tools = runCatching {
        mcpJson.decodeFromString(ListSerializer(McpToolDefinition.serializer()), toolsJson)
    }.getOrDefault(emptyList()),
    enabledToolNames = runCatching {
        mcpJson.decodeFromString(SetSerializer(String.serializer()), enabledToolNamesJson)
    }.getOrDefault(emptySet()),
    createdAt = createdAt,
    sortOrder = sortOrder,
    lastRefreshedAt = lastRefreshedAt,
    lastProtocolVersion = lastProtocolVersion,
    toolsExpireAt = toolsExpireAt,
    transport = transport.takeIf(McpTransport::isKnown) ?: McpTransport.HTTP,
    stdioCommand = runCatching {
        mcpJson.decodeFromString(stringListSerializer, stdioCommandJson)
    }.getOrDefault(emptyList()),
    stdioEnv = runCatching {
        mcpJson.decodeFromString(stringMapSerializer, stdioEnvJson)
    }.getOrDefault(emptyMap()),
    stdioWorkDir = stdioWorkDir,
    stdioAsRoot = stdioAsRoot,
)
