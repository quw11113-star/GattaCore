# GattaCore Backup v2（实际边界）

## 格式与流程

v2 是带 `manifest.json` 的 ZIP。导出先写入应用 cache 临时目录，完成 ZIP 并同步后才复制到用户选择的输出流。manifest 记录 schema、模式、依赖、文件路径、长度和 SHA-256。

导入先 staging，再执行统一的 `stageAndValidate()`：校验 manifest 大小、section 数量、重复 section、相对路径、重复路径、ZIP 条目数、单文件/总大小、ZIP bomb 压缩比、payload 与 manifest 完整一致性、SHA-256 和 provider validate。`inspect()` 与 `import()` 共用这套校验。导入随后生成 `ImportPlan`；存在 `CONFLICT` 或 `INCOMPATIBLE` 时直接拒绝提交。`SKIP` 和 `RELOGIN_REQUIRED` 不会执行 restore provider。

这不是跨 section 的数据库事务。能安全恢复的文件 section 会先制作恢复快照；提交失败时尝试恢复。没有可靠回滚边界的 section 不能自动提交，不能宣称全局原子或事务。

## 实际支持的 section

- `claude.legacy-data`：保留旧 GattaCore JSON 解析器。用户直接选择旧 JSON 时，会先调用旧校验器显示会话/消息/角色摘要，再经独立旧入口导入，不参与多 Section 联合提交。v2 内嵌的 legacy 数据在导出时清除 API Key、自定义 Header/Body 和 OAuth 凭据；恢复前先把设备当前 GattaCore 数据导出到私有 cache 快照，后续 Section 提交失败时使用旧导入器恢复该快照。
- `claude-core.extensions`：GattaCore extensions 文件树，排除 cache/temp。
- `claude-core.user-model`：profile/evidence 文件树，标记为个人敏感数据但不含密钥；不导出整段对话。文件树恢复带快照。
- `claude-core.permissions`：只处理明确的 PermissionBroker grant 键和 audit 键；未知 SharedPreferences 键永不导出。恢复前保存允许键的快照，可 rollback。
- `skills.user`：只导出用户 skill 子目录和结构化文本文件，明确排除 `self-improving-agent`、`skill-creator`、`skill-installer`、cache、scripts、evals、日志及执行产物。恢复只替换用户 skill 子目录，不删除 builtin。
- `claude.gifts`：只导出 `proactive_enabled`、`quiet_hours_enabled`、`target_conversation_id`、`roll_history`，按 key snapshot 恢复并可 rollback。
- `appearance.background`：使用真实的 `filesDir/background` 目录，作为独立文件 section。背景设置键仍由现有 legacy GattaCore 设置负责，避免重复写 SettingsDataStore；背景文件恢复带快照。

## 仅 omission / 不假装覆盖

- MCP：当前源码没有可确认的独立 `filesDir/mcp` repository 存储路径，也没有足够的脱敏/恢复协议，因此只生成 metadata/omission，不导出伪造文件。
- Provider config：Provider 数据实际由 Room 与凭据存储管理；没有 crypto/password UI 时不导出 API key、Authorization、OAuth 或其他凭据。provider metadata 只标记 `RELOGIN_REQUIRED`，不自动恢复。
- 任何 `containsSecrets` provider：导出前直接跳过，不会因为只写 omission 仍把文件打进 ZIP。

## UI

DataBackupScreen 选择文件后先调用 `inspectBackup`，显示 legacy/v2、restore/skip/relogin/conflict/incompatible 数量；只有 `ImportPlan.canCommit` 时才启用二次确认。现有 AgentAppState 的运行态检查、持久化暂停和导入后 reload 流程保留。

## 兼容性声明

已确认兼容的是旧 GattaCore JSON 备份入口；没有证据证明存在另一种旧 GattaCore ZIP 格式，因此不宣称旧 GattaCore ZIP 兼容。v2 ZIP 只按本 manifest/schema 解析。

## 永不导出

API key、Authorization、Root token、验证码/OTP、剪贴板、日志、缓存、运行态、执行产物、builtin skills、未知 SharedPreferences 键和 user-model 中的整段对话均排除。

## 第四阶段安全验证

已为纯规则和 Robolectric 环境补充测试样例：安全相对路径、路径穿越、控制字符、Section 依赖顺序与循环、ImportPlan 门禁、未知可选 Section、安全跳过、未知 Section 的哈希错误、未声明 payload、重复 manifest 路径和单 entry 字节上限。

回滚状态机遵循以下原则：

- 文件树恢复失败时，若恢复旧快照本身失败，清理阶段保留快照供人工修复，不删除最后一份恢复材料；
- 用户 Skill 联合回滚时，会删除本次新安装的 Skill，再恢复原有 Skill 快照；
- Section `prepareImport()` 中途失败时，已经准备的 Section 会执行 cleanup，不长期遗留暂存目录；
- 所有 manifest payload（包括未知但可跳过的未来可选 Section）均校验长度与 SHA-256，不能以“未知所以不恢复”为由跳过完整性检查。


## 第五阶段备份界面

备份页已更新为 GattaCore Backup v2：

- 首页明确显示实际包含范围与永不包含的敏感数据，不再声称备份文件包含 API Key；
- 默认导出文件名改为 `Claude-Core-backup-YYYYMMDD-HHmm.zip`；
- 选择导入文件后先运行完整预检，再显示 legacy/v2 类型与 restore、skip、relogin、conflict、incompatible 数量；
- 确认框逐项显示对话与角色、扩展、用户模型、权限、用户 Skills、GattaCore Gifts、背景图片、MCP 和 Provider 的处理状态；
- 出现冲突或不兼容时禁用确认按钮；恢复完成后明确提醒对已省略凭据的服务重新登录；
- 英文、简体中文和繁体中文资源已同步。
