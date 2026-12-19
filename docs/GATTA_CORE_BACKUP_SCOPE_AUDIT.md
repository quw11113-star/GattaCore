# GattaCore 备份范围审计

本文件记录第二阶段对真实存储位置与安全边界的核对结果，供后续实现使用。此阶段不处理聊天背景 UI。

## 已确认的数据源

- 主 Room 数据库：`databases/claude.db`。会话、消息、上下文 checkpoint、角色、MCP server、Provider 与模型均在这里。
- Settings DataStore：`datastore/claude_settings.preferences_pb`（逻辑名称 `claude_settings`）。保存 Provider/模型选择、Memory、外观和背景图设置。
- 角色资产与角色记忆：现有 `CharacterBackupTransfer` 已随 legacy GattaCore JSON 导出。
- GattaCore extensions：`files/claude-core/extensions/`。
- GattaCore User Model：`files/claude-core/user-model/`，只允许 `profile.json`、`evidence.jsonl`、`checkpoint`。
- PermissionBroker：SharedPreferences `gatta_core_permissions`，仅允许 `grant:*` 与六个 `audit:last_*` 键。
- GattaCore Gifts：SharedPreferences `claude_gifts`，仅允许 `proactive_enabled`、`quiet_hours_enabled`、`target_conversation_id`、`roll_history`。
- 用户 Skills：`files/skills/<id>/`；内置 ID `self-improving-agent`、`skill-creator`、`skill-installer` 不进入用户技能备份。
- 背景图文件：`files/background/`；启停、文件名和 scrim 由 `claude_settings` / legacy 设置保存。

## 当前真实覆盖

### `claude.legacy-data`

现有 GattaCore JSON 已真实覆盖：Provider/Model 的脱敏数据、会话、消息、checkpoint、当前会话状态、Agent Memory、角色、persona、角色头像、角色记忆，以及选中的 Provider/Model。API Key 会清空。

旧导入器使用 Room transaction，并恢复 Memory、角色资产和设置。旧 JSON 现在走独立预检/导入路径；v2 内嵌 legacy 数据在提交前额外创建当前状态快照，后续 Section 失败时使用旧导入器恢复快照。v2 导出的 legacy 数据会清空 API Key、自定义 Header/Body 与 OAuth 凭据；恢复后需要重新填写凭据。

### 可独立安全恢复

- `claude-core.extensions`
- `claude-core.user-model`
- `claude-core.permissions`（显式 key allowlist）
- `skills.user`
- `claude.gifts`（显式 key allowlist）
- `appearance.background`

这些 section 使用文件树快照或 key 级 SharedPreferences 快照进行 rollback。

## 目前只做 omission / metadata

### MCP

真实配置位于 Room 表 `mcp_servers`，Bearer Token 位于 `McpSecretStore` 的独立 SharedPreferences。后续应新增字段级脱敏的 `McpMetadataBackupSection`；Token 永不导出，恢复后要求重新登录。

### Provider

真实配置位于 Room 表 `providers` / `provider_models`；ProviderEntity 包含 `apiKey`、`customHeadersJson`，OAuth 凭据另有 CredentialRepository。当前继续依赖 legacy adapter 的脱敏语义；独立 Provider section 在字段级脱敏与事务恢复完成前不得启用。

## 永不备份

API Key、Authorization、OAuth Token、MCP Bearer Token、Root Token、验证码/OTP、剪贴板、日志、缓存、临时文件、运行态、后台任务输出、内置 Skills、脚本执行产物，以及 User Model 中重复保存的完整对话 transcript。

## 本阶段发现并修复

1. `StructuredPreferencesSection` 校验原先会错误拒绝合法 `grant:*` 前缀；现已统一使用 key + prefix allowlist。
2. `Set<String>` 恢复前原先会错误强转为 `JsonPrimitive`；现已按 `JsonArray` / `JsonPrimitive` 分支解析。

## UI 待办（最后阶段）

用户反馈：自定义背景与人物图层的深色区域重叠时，文字可读性不足。后续单独处理动态文字对比度、局部 scrim / gradient、人物遮挡区域和消息气泡材质；本阶段不修改 UI。
