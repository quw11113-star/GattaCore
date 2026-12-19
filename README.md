
<h1 align="center">Gatta Core</h1>

<p align="center"><strong>简体中文</strong> | <a href="README_EN.md">English</a></p>

<p align="center"><strong>基于 Eta 构建的 Android 系统级 AI 助手 · 新增电脑端操控</strong></p>

<p align="center"><a href="https://github.com/quw11113-star/GattaCore/stargazers"><img src="https://img.shields.io/github/stars/quw11113-star/GattaCore?logo=github&amp;label=Stars&amp;color=1677FF" alt="GitHub Stars"></a> <a href="https://github.com/quw11113-star/GattaCore/releases"><img src="https://img.shields.io/github/downloads/quw11113-star/GattaCore/total?logo=github&amp;label=Downloads&amp;color=1677FF" alt="GitHub Releases 累计下载量"></a> <img src="https://img.shields.io/badge/minSdk-33-3DDC84?logo=android&amp;logoColor=white" alt="minSdk 33"></p>

Gatta Core 是基于 [Eta](https://github.com/Mangi-11/Eta) 构建的 Android 系统级 AI 助手。在沿用 Eta 全部能力的基础上，新增了**电脑端操控（PC Agent v1.06）**：手机上的 AI 可以直接连上你的 Windows 电脑，执行命令、读写与搜索大代码库、使用 ConPTY 交互终端、管理窗口，甚至截屏和模拟键鼠。

## 新增：电脑端操控（PC Agent v1.06）

### 手机端工具

在「设置 → 电脑端控制」填入电脑端服务地址与访问令牌后，AI 即可调用 9 个工具：

| 类型 | 工具 | 作用 |
| --- | --- | --- |
| 基础 | `pc_ping` | 检查电脑端服务是否在线，返回主机名、系统和当前目录 |
| 基础 | `pc_act` | 向电脑发送结构化动作（命令、后台任务、ConPTY、Git、桌面交互等），详见下 |
| 基础 | `pc_file` | 读写电脑上的文本文件 |
| 编程 | `pc_glob` | 递归按 glob 查找文件（ripgrep 优先，遵循 `.gitignore`，按修改时间倒序） |
| 编程 | `pc_grep` | 在代码库中搜索文本或正则（支持 `content` / `files_with_matches` / `count`） |
| 编程 | `pc_read` | 分片读取文本、批量读取或提取符号大纲（`outline`） |
| 编程 | `pc_edit` | 多处原子文本编辑，带 revision 校验 |
| 编程 | `pc_patch` | 应用 Codex / Unified Diff 多文件补丁，失败自动回滚 |
| 编程 | `pc_exec` | 同步/后台执行命令，支持 `verify` 结构化报错诊断 |

`pc_act` 支持的动作：

- **命令与后台任务**：`exec`（同步 PowerShell / cmd）、`exec_bg`（后台长任务）、`bg_status`、`bg_wait`（增量游标等待）、`log`、`kill`
- **交互式终端（ConPTY）**：`pty_start`、`pty_write`、`pty_read`、`pty_resize`、`pty_list`、`pty_kill`
- **代码库与 Git**：`ls`、`glob`、`read_text`、`read_many`、`write_text`、`edit_text`、`apply_patch`、`grep`、`outline`、`verify`、`git`
- **脚本、系统与桌面交互**：`run_python`、`which`、`window`（列出 / 聚焦 / 最小化 / 最大化 / 关闭）、`clipboard`（读写剪贴板）、`shot`（DPI 缩放截屏）、`keys`（键盘）、`mouse`（鼠标）、`volume`、`say`

服务支持 `allowed_roots` 工作区目录隔离与全端点审计脱敏；地址、令牌和单次请求超时均在设置中可见可改。

### 电脑端服务

电脑端安装程序直接从仓库下载：[`pc-agent/GattaCore-PCAgent-Setup.exe`](pc-agent/GattaCore-PCAgent-Setup.exe)（校验值见 [`pc-agent/SHA256SUMS`](pc-agent/SHA256SUMS)），下载后双击按向导安装即可：

- **自带运行环境（免装 Python）**：向导会释放服务文件、生成访问令牌与一键启动脚本，并可协助放行 Windows 防火墙的 `8765` 端口
- **全新安装与原地覆盖升级**：自动检测已有安装目录、停止旧进程、替换运行文件，完整保留原有 Token、端口与工作目录，手机端无需重新配对；也支持静默升级（`--upgrade --dir "<目录>"`）
- 服务默认监听 `8765` 并带访问令牌鉴权；装完后在手机「设置 → 电脑端控制」填 `http://<电脑IP>:8765` 和向导显示的令牌

电脑端源码与详细说明见 [`app/src/main/assets/pc-agent/README.txt`](app/src/main/assets/pc-agent/README.txt)。

## 为什么做 Gatta Core

冬天不想下床。

被窝里刷着手机，电脑还晾在桌子上——想让它干点什么，就得爬起来坐过去。既然手机里的 Agent 已经能替我把手机上的事办了，那顺手把电脑也接进它的工具箱，也就一步之遥。

落到功能上就一件事：躺在床上说一句话，AI 替我在电脑上执行命令、改文件、开程序。

## 快速开始

1. 到 [Releases](https://github.com/quw11113-star/GattaCore/releases) 下载 APK 安装（Android 13 及以上，ARM64）
2. 在「模型提供商」里填写 API Key，或登录 Codex / Grok 订阅账号
3. 要用电脑操控：下载并运行 [电脑端安装程序](pc-agent/GattaCore-PCAgent-Setup.exe)，在手机「设置 → 电脑端控制」填入地址与令牌并开启总开关

## 其余能力

除了上面这些新增，Gatta Core 的其余功能、系统级助手能力、权限与数据边界、模型与 BYOK、界面预览等，都与基于 Eta 构建的版本一致，详见 [Eta 的 README](https://github.com/Mangi-11/Eta)。

## 文档导航

- [编译指南](BUILD_GUIDE.md)：从源码构建 APK 与 PC Agent 安装程序
- [发布流程](.github/RELEASING.md)：`publish-release.yml` 与 `android-release.yml` 发版说明
- [Agent Runtime](docs/AGENT_RUNTIME.md)：Agent Loop、模型协议、工具注册、Steering 与恢复机制
- [技术实现](docs/TECHNICAL.md)：系统工具、数据检索、浏览器、终端与系统集成
- [普通设备与 Root 设备](docs/ROOTLESS_SUPPORT.md)：权限边界、工作区与后台执行说明
- [HyperOS 系统入口适配](docs/HYPEROS_SYSTEM_ENTRY.md)：电源键与一圈即搜集成说明
- [终端原生组件](docs/TERMINAL_NATIVE.md)：PTY 与 PRoot 组件及源码重编说明
- [语音识别与播报](docs/VOICE.md) · [可选角色](docs/CHARACTERS.md)

## 许可证

Gatta Core 遵循 [GNU General Public License v3.0](LICENSE) 开源分发，与上游 [Eta](https://github.com/Mangi-11/Eta) 保持一致。保留原作者版权声明 Copyright © 2026 蛮吉 (Mangi-11)。本软件按「原样」提供，不附带任何明示或暗示担保。
