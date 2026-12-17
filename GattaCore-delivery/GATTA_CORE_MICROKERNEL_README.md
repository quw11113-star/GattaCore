# Gatta Core 微内核与备份框架交付说明

## 基线

补丁以当前共享源码为基线：

`/storage/emulated/0/AI-Bus/应用源码/GATTA框架源码`

该基线已经包含 Gatta Gifts 与聊天背景功能，因此补丁不会重复加入或覆盖这些历史改动，也不包含图标、模型 Logo、GIF 或其他二进制资源。

## 交付文件

- `/data/local/tmp/gatta-core-backup.patch`：仅 Gatta Core Backup v2、旧 Gatta JSON 兼容、备份 UI、文档与测试。
- `/data/local/tmp/gatta-core-microkernel.patch`：Gatta Core 微内核 + Backup v2 的完整增量。
- `/data/local/tmp/gatta-core-backup-files.txt`：Backup 补丁文件白名单。
- `/data/local/tmp/gatta-core-microkernel-files.txt`：完整补丁文件白名单。

## 应用方式（Windows）

在与你当前共享源码内容一致的仓库根目录执行：

```powershell
git apply --check gatta-core-microkernel.patch
git apply gatta-core-microkernel.patch
.\gradlew.bat :app:compileDebugKotlin :app:testDebugUnitTest :app:lintDebug
```

只需要备份框架时，改用 `gatta-core-backup.patch`。

## 签名警告

必须使用当前已安装 debug APK 对应的同一签名/keystore，并通过 `adb install -r` 覆盖安装。签名不同会要求卸载旧应用，导致 App 数据、会话、Skills 和配置被清空。

## 当前验证状态

- 已执行补丁文件白名单检查、`git diff --check`、XML 解析与静态调用点检查。
- 已在当前共享源码上执行 `git apply --check`。
- 当前环境没有 JDK/Android SDK，因此尚未实际编译、运行 JUnit/Robolectric、Lint 或安装 APK。

## 已知边界

- MCP/Provider 的密钥与 Token 永不进入明文备份；恢复后需重新登录或填写凭据。
- 旧 Gatta JSON 继续独立预检/导入；v2 内嵌 legacy 数据会先创建恢复快照。
- 文件与 Skill Section 有恢复前快照；回滚失败时保留最后快照供人工恢复。
- 背景文字可读性优化已记录，留到后续 UI 阶段，不包含在本次补丁。
