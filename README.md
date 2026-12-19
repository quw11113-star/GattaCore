
<h1 align="center">Gatta Core</h1>

<p align="center"><strong>简体中文</strong> | <a href="README_EN.md">English</a></p>

<p align="center"><strong>基于 Eta 构建的 Android 系统级 AI 助手 · 新增电脑端操控</strong></p>

<p align="center"><a href="https://github.com/quw11113-star/GattaCore/stargazers"><img src="https://img.shields.io/github/stars/quw11113-star/GattaCore?logo=github&amp;label=Stars&amp;color=1677FF" alt="GitHub Stars"></a> <a href="https://github.com/quw11113-star/GattaCore/releases"><img src="https://img.shields.io/github/downloads/quw11113-star/GattaCore/total?logo=github&amp;label=Downloads&amp;color=1677FF" alt="GitHub Releases 累计下载量"></a> <img src="https://img.shields.io/badge/minSdk-33-3DDC84?logo=android&amp;logoColor=white" alt="minSdk 33"></p>

Gatta Core 是基于 [Eta](https://github.com/Mangi-11/Eta) 构建的 Android 系统级 AI 助手。在沿用 Eta 全部能力的基础上，新增了**电脑端操控**：手机上的 AI 可以直接连上你的 Windows 电脑，执行命令、读写文件、管理窗口，甚至截屏和模拟键鼠。

## 新增：电脑端操控（PC Agent）

### 手机端工具

在「设置 → 电脑端控制」填入电脑端服务地址与访问令牌后，AI 即可调用三个工具：

| 工具 | 作用 |
| --- | --- |
| `pc_ping` | 检查电脑端服务是否在线，返回主机名、系统和当前目录 |
| `pc_act` | 向电脑发送结构化动作，详见下 |
| `pc_file` | 读写电脑上的文本文件 |

`pc_act` 支持的动作：

- **命令执行**：`exec`（同步 PowerShell / cmd）、`exec_bg`（后台长任务）、`bg_status`、`bg_wait`、`log`、`kill`
- **文件操作**：`ls`、`read_text`、`write_text`、`edit_text`、`grep`
- **脚本与环境**：`run_python`、`which`
- **桌面交互**：`window`（列出 / 聚焦 / 最小化 / 最大化 / 关闭）、`clipboard`（读写剪贴板）、`shot`（截屏）、`keys`（键盘）、`mouse`（鼠标）

地址、令牌和单次请求超时都放在设置里，可见可改；命令类操作的异步处理与状态读回都在工具层完成。

### 电脑端服务

电脑端安装程序直接从仓库下载：[`pc-agent/GattaCore-PCAgent-Setup.exe`](pc-agent/GattaCore-PCAgent-Setup.exe)，下载后双击按向导安装即可（不需要手工拷贝脚本）：

- 安装包自带运行环境（无需安装 Python）：向导会释放服务文件、生成访问令牌和一键启动脚本，并可自动放行 Windows 防火墙的 8765 端口
- 服务默认监听 `8765`，带访问令牌鉴权；装完后在手机「设置 → 电脑端控制」填 `http://<电脑IP>:8765` 和向导显示的令牌

（电脑端源码在 `app/src/main/assets/pc-agent/`。）

## 为什么做 Gatta Core

冬天不想下床。

被窝里刷着手机，电脑还晾在桌子上——想让它干点什么，就得爬起来坐过去。既然手机里的 Agent 已经能替我把手机上的事办了，那顺手把电脑也接进它的工具箱，也就一步之遥。

落到功能上就一件事：躺在床上说一句话，AI 替我在电脑上执行命令、改文件、开程序。

## 快速开始

1. 到 [Releases](https://github.com/quw11113-star/GattaCore/releases) 下载 APK 安装（Android 13 及以上，ARM64）
2. 在「模型提供商」里填写 API Key，或登录 Codex / Grok 订阅账号
3. 要用电脑操控：到仓库下载并运行 [电脑端安装程序](pc-agent/GattaCore-PCAgent-Setup.exe)，手机「设置 → 电脑端控制」填入安装向导显示的地址与令牌

## 其余能力

除了上面这些新增，Gatta Core 的其余功能、系统级助手能力、权限与数据边界、模型与 BYOK、界面预览等，都与基于 Eta 构建的版本一致，详见 [Eta 的 README](https://github.com/Mangi-11/Eta)。

## 许可证

Gatta Core 遵循 [GNU General Public License v3.0](LICENSE) 开源分发，与上游 [Eta](https://github.com/Mangi-11/Eta) 保持一致。保留原作者版权声明 Copyright © 2026 蛮吉 (Mangi-11)。本软件按「原样」提供，不附带任何明示或暗示担保。
