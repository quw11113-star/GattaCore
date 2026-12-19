# GattaCore 对话 UI 基线

- 当前设计基线：`Liquid Glass Chat UI V3`
- 网页效果稿：`/storage/emulated/0/AI-Bus/KB/06-ui-design-library/prototype-agent-chat-v3.html`
- 当前正式源码：本目录
- 本轮范围：只重做对话页；其他分区保留原页面/底部导航，不改 Agent 运行、消息持久化或工具业务。
- 对话 UI 可替换边界：`app/src/main/kotlin/io/gatta/core/ui/components/ChatUiContract.kt`（`ChatUiSurface`、`ChatUiSurfaceHost`、`ChatUiTokens`）。
- 实际首页绘制入口：`app/src/main/kotlin/io/gatta/core/ui/skeleton/NextSkeletonApp.kt`，在此将真实运行的 CHAT 顶部与导航改成 V3。
- 聊天主体仍复用 `AgentHomeScreen` / `AgentChatBody`；消息动作、流式响应、输入、附件、历史、模型选择继续接原业务处理器。
- V3：会话/模型/摘要紧凑信息卡；图标型横向玻璃功能轨道；CHAT 下隐藏重复底部五项导航；会话背景加对比度遮罩；输入、用户消息、思考/运行提示卡采用可替换玻璃 tokens；顶栏/功能轨道使用 Miuix backdrop texture blur（设备支持时）；轨道支持原生横向滚动、吸附，以及 2 秒长按后按拖动距离连续浏览并提供触觉反馈。

## 构建与产物

- `versionName`: `3.11.62-debug`（代码版本 3.11.62）
- 构建任务：`:app:assembleDebug`，Gradle 返回 `BUILD SUCCESSFUL`。
- APK：`/storage/emulated/0/AI-Bus/ClaudeCore-v3.11.62-liquid-chat.apk`
- SHA256：`617c7a29abcae447bcb2114abf052dfdbe96d124a34d8b5ba4766a3750cbb86d`
- 电脑构建副本中为兼容离线环境移除了 Foojay 自动 JDK 插件，并设置了 Android Windows 路径检查选项；手机正式源码中的 `settings.gradle.kts` 未移除此插件。

## 回滚/快照

- V3 改动前完整快照：`/storage/emulated/0/AI-Bus/应用源码/ClaudeCore框架源码-liquid-chat-v3-before-source-20261118-015655`
- 初始完整快照：`/storage/emulated/0/AI-Bus/应用源码/ClaudeCore框架源码-backup-ui-chat-20261117-223420`
- 使用 `sh /storage/emulated/0/AI-Bus/应用源码/ClaudeCore框架源码/restore-chat-ui-baseline.sh` 可恢复初始完整快照；脚本会先把当前源码改名留存。

## 验收边界

构建成功并已把 APK 传回手机；本版尚未做安装后的完整真机交互/截图回归。安装后应先确认当前对话页的头部、横向轨道、聊天气泡/卡片、输入框与背景可读性，再测普通滑动、2 秒长按拖动、会话选择与发送。其他分区是否保持旧导航需一并检查。
