# GattaCore 第一阶段：GKI/One UI 用户空间架构

GattaCore 是 GattaCore 的唯一受信任根（trusted root）：`GattaCoreRuntime` 负责生命周期、扩展发现、能力注册、事件边界与权限代理。扩展不能替换人格、记忆或调度核心，也不能通过声明清单直接取得 Root 或 Android 敏感能力。

## 当前 APK 骨架

APK 主进程在 `ClaudeApp.onCreate` 以 `applicationScope + Dispatchers.IO` 异步启动 runtime，避免阻塞启动。`BOOT_COMPLETED` receiver 仅为 `exported=false` 的用户空间入口，转发包内事件；它不接入 system_server，也不声称是内核或系统进程事件。

默认扩展目录为 `files/claude-core/extensions`。可选共享发现目录为 `/storage/emulated/0/AI-Bus/claude-core/extensions`，共享扩展永远标记 `untrusted`，其 manifest 的权限声明不会自动生效。只读 `manifest.json` 与 `skill.md`，不执行脚本、不动态加载 dex；限制扩展数、manifest/skill 大小、贡献数量及 runtime=`declarative`。

## GKI 适配落地方案（后续安装，不在本阶段执行）

Magisk 模块建议目录：

```text
/data/adb/modules/claude-core/
  module.prop
  service.sh
  system/bin/claude-core-daemon
  etc/claude-core/allowlist.json
/data/adb/claude-core/
  claude-core-daemon
  policy/
  logs/
```

`service.sh` 应在 boot_completed 后启动 `/data/adb/claude-core/claude-core-daemon`，而不是修改 kernel、system_server、SystemUI 或使用 zygisk hook。daemon 与 APK 控制面通过 Unix domain socket（优先）或 localhost 上的受认证 JSON-RPC 通信；请求带版本、nonce、签名/包身份与 capability token。默认分离普通 app 与 root 身份；root helper 只暴露短时 capability token 和严格 allowlist，拒绝任意命令、任意路径和任意脚本。

System UI/system_server 适配只使用稳定公开接口：受保护 Binder、显式广播、MediaSession、NotificationListener、Accessibility、ContentObserver 等。Samsung/One UI 适配器必须版本化、可禁用、可回滚，禁止直接注入系统进程。

### 事件、生命周期与审计

事件源分为 APK 生命周期、公开 Android 回调、daemon 设备事件和用户明确操作；每个事件记录名称、时间戳、来源与 JSON payload。daemon 应有前台/守护生命周期约束、指数退避和有限重启次数，崩溃写入环形审计日志；签名校验失败、版本不兼容、策略拒绝必须 fail-closed。模块升级前保留上一个已知可用版本，支持显式回滚。审计不得写入完整对话、密钥或敏感内容。

GKI 风险包括内核 ABI 不稳定、厂商 SELinux 策略、Samsung 后台限制、存储加密/早启动时机、Magisk 更新与模块竞态。第一阶段不假设任何内核接口或 system_server 私有实现。

## 明确边界

本阶段不安装 Magisk 模块、不启动 daemon、不申请 Root、不向共享源码原件回写；只提交用户空间 Kotlin 骨架和方案文档。
