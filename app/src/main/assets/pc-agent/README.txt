Gatta Core 电脑端控制服务（PC Agent v1.06）—— 使用说明
============================================================

一、标准安装目录结构（不要拆开）
------------------------------------------------------------
运行文件（由安装向导自动释放或覆盖升级）：
  1. pc_agent.exe             独立运行版服务本体（免装 Python，优先由 start_pc_agent.bat 启动）
  2. pc_agent.py              HTTP 服务源码（监听局域网请求、后台任务管理、ConPTY 路由、审计）
  3. act_layer.py             动作执行层（glob/grep/read/edit/patch/outline/verify/git/窗口等）
  4. pty_layer.py             Windows ConPTY 交互式伪终端层
  5. pc_agent_config.json     本地配置（host、port、token、default_cwd、allowed_roots）
  6. start_pc_agent.bat       一键启动脚本（不硬编码 Token，始终读取 pc_agent_config.json）
  7. README.txt               本说明文件

用户工作目录（原地覆盖升级时完整保留，绝不删除或覆盖）：
  - docs/  logs/  projects/  scripts/  tools/  _archive/


二、全新安装与原地覆盖升级（推荐：GattaCore-PCAgent-Setup.exe）
------------------------------------------------------------
  1. 双击运行 GattaCore-PCAgent-Setup.exe。
  2. 向导启动时会自动检测已有安装目录（优先级：当前 EXE 所在目录 → 当前工作目录 →
     已记录状态 / 注册表 → 桌面快捷方式目标目录 → %LOCALAPPDATA%\GattaCore\PCAgent）。
  3. 检测到已有安装时自动进入「覆盖升级」模式：
     - 自动停止旧的 pc_agent.exe / pc_agent.py 进程；
     - 安全覆盖替换运行文件；
     - 完整保留原有 token、port、default_cwd、allowed_roots 与自定义配置，手机端无需重新配对。
  4. 也支持静默命令行升级：
       GattaCore-PCAgent-Setup.exe --upgrade --dir "E:\Gatta Bianca"


三、防火墙放行（首次运行一次）
------------------------------------------------------------
首次启动时 Windows 可能弹窗询问网络权限：
  - 勾选「专用网络」，点「允许访问」。
手动放行路径：
  控制面板 → Windows Defender 防火墙 → 高级设置 → 入站规则 → 新建规则
  → 端口 → TCP → 8765 → 允许连接 → 专用。


四、手机端连接
------------------------------------------------------------
打开 Gatta Core → 设置 → 电脑端控制：
  - 电脑端地址 : http://【电脑局域网 IP】:8765
  - 访问令牌   : 【pc_agent_config.json 中的 token】
  - 单次超时   : 60

填好后点「测试连接」，会显示「连接正常（v1.06）」，再点「保存配置」。
别忘了确认「工具」页里的「电脑端控制」总开关已打开。


五、v1.06 主要更新
------------------------------------------------------------
  - M1 大代码库读写/搜索/原子编辑/Codex+Unified Patch 补丁引擎（保留 CRLF 与 streaming SHA-256）
  - M2 工作区 allowed_roots 隔离、全端点审计脱敏与 Git 检查点/回滚
  - M3 Windows ConPTY 真实交互终端、/bg_wait 增量游标流式等待、DPI 缩放 JPEG 截屏与剪贴板恢复
  - M4 强类型 PC 编程工具、act_outline 符号大纲、act_verify 结构化报错诊断（已修复多层 Traceback 配对）
  - 安装向导自动检测已有安装并原地覆盖升级（保留 Token 与工作目录）


八、开机自启与监听地址窗口（2026-12-20 增补）
------------------------------------------------------------
   - autostart_pc_agent.ps1      自启脚本：端口 8765 未监听则启动服务（优先 pythonw+pc_agent.py，其次 pc_agent.exe），
                                 等端口就绪后弹出地址窗口；已监听则只弹窗口不重复启动。日志：logs\autostart.log
   - show_pc_agent_endpoint.ps1  监听地址窗口（WinForms 置顶小窗）：列出本机所有 IP 对应的 http://IP:8765，
                                 每条带「复制」按钮，可显示/隐藏并复制 Token，每 3 秒自动刷新（热点换网后 IP 会跟着更新）
   - show_pc_agent_endpoint.bat  随时双击打开地址窗口（单实例，已开着不会再开第二个）
   - start_pc_agent.bat（含桌面） 现在也走 autostart_pc_agent.ps1：服务已在跑时只弹地址窗口，不会撞端口
   - 自启入口：
       * 计划任务 GattaCore-PCAgent-Elevated（最高权限，登录触发）-> pythonw pc_agent.py，启动后自己也会弹地址窗口
       * HKCU Run「GattaCorePCAgent」-> autostart_pc_agent.ps1（延迟 8 秒，给计划任务让路；任务没起来时由它补启动）
       * 已删除失效的 Run 项：PCAgentService（E:\claude\agent\pc_autostart.bat 不存在）、TTSService
   - 服务启动记录写入 logs\audit.log（event: startup，含当时全部 IP）
