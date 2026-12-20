"""
Gatta Core PC Agent · 图形化安装 / 覆盖升级向导（可打包为独立安装 EXE）

特性：
1. 启动时自动检测已有安装目录（优先当前 EXE 所在目录 → 当前工作目录 →
   已保存状态/注册表 → 桌面快捷方式目标目录 → 默认安装目录）。
2. 检测到已有安装时自动进入「覆盖升级」模式：
   - 保留原有 Token、端口与自定义配置（default_cwd、allowed_roots 等）；
   - 先停止正在运行的目标 PC Agent 进程再安全替换文件；
   - 生成的 start_pc_agent.bat 不再硬编码 GB_PC_TOKEN，始终读取 pc_agent_config.json。
3. 支持 --upgrade 静默命令行升级模式（可选 --dir / --no-start / --no-firewall / --no-shortcut）。
"""

from __future__ import annotations

import argparse
import json
import os
import re
import secrets
import shutil
import socket
import subprocess
import sys
import time
from pathlib import Path
from typing import Any

CREATE_NO_WINDOW = 0x08000000 if os.name == "nt" else 0
DESKTOP_SHORTCUT_NAME = "启动 Gatta Core PC Agent.bat"
AGENT_FILES = (
    "pc_agent.py",
    "act_layer.py",
    "pty_layer.py",
    "autostart_pc_agent.ps1",
    "show_pc_agent_endpoint.ps1",
    "show_pc_agent_endpoint.bat",
    "README.txt",
)
REG_KEY_PATH = r"Software\GattaCore\PCAgent"
REG_VALUE_INSTALL_DIR = "InstallDir"


def get_bundle_dir() -> Path:
    if getattr(sys, "frozen", False) and hasattr(sys, "_MEIPASS"):
        return Path(getattr(sys, "_MEIPASS"))
    return Path(__file__).resolve().parent


def get_exe_dir() -> Path:
    if getattr(sys, "frozen", False):
        return Path(sys.executable).resolve().parent
    return Path.cwd().resolve()


def get_default_install_dir() -> Path:
    return Path(os.environ.get("LOCALAPPDATA", os.path.expanduser("~"))) / "GattaCore" / "PCAgent"


def get_default_state_file() -> Path:
    return Path(os.environ.get("LOCALAPPDATA", os.path.expanduser("~"))) / "GattaCore" / "install_state.json"


def get_default_desktop_dir() -> Path:
    return Path(os.environ.get("USERPROFILE", os.path.expanduser("~"))) / "Desktop"


def _parse_version_from_file(py_file: Path) -> str:
    if not py_file.is_file():
        return ""
    try:
        text = py_file.read_text(encoding="utf-8", errors="ignore")
    except OSError:
        return ""
    m = re.search(r'^VERSION\s*=\s*["\']([^"\']+)["\']', text, re.MULTILINE)
    return m.group(1).strip() if m else ""


def read_bundled_version(bundle_dir: Path | None = None) -> str:
    base = bundle_dir if bundle_dir is not None else get_bundle_dir()
    return _parse_version_from_file(base / "pc_agent.py") or "unknown"


def _read_json_dict(path: Path) -> dict[str, Any]:
    if not path.is_file():
        return {}
    try:
        data = json.loads(path.read_text(encoding="utf-8"))
        return data if isinstance(data, dict) else {}
    except Exception:
        return {}


def inspect_install_dir(path: Path | None) -> dict[str, Any] | None:
    if path is None:
        return None
    try:
        cand = path.expanduser()
        if not cand.exists() or not cand.is_dir():
            return None
    except OSError:
        return None

    cfg_file = cand / "pc_agent_config.json"
    exe_file = cand / "pc_agent.exe"
    bat_file = cand / "start_pc_agent.bat"
    py_file = cand / "pc_agent.py"

    # 避免误把纯源码目录（如 app/src/main/assets/pc-agent）当作已安装目录。
    has_marker = cfg_file.is_file() or exe_file.is_file() or (bat_file.is_file() and py_file.is_file())
    if not has_marker:
        return None

    cfg = _read_json_dict(cfg_file)
    token = str(cfg.get("token") or "").strip()
    return {
        "exists": True,
        "path": cand.resolve(),
        "version": _parse_version_from_file(py_file),
        "config": cfg,
        "has_token": bool(token),
    }


def _read_registry_install_dir() -> Path | None:
    if os.name != "nt":
        return None
    try:
        import winreg

        with winreg.OpenKey(winreg.HKEY_CURRENT_USER, REG_KEY_PATH) as key:
            val, _ = winreg.QueryValueEx(key, REG_VALUE_INSTALL_DIR)
            if isinstance(val, str) and val.strip():
                return Path(val.strip())
    except Exception:
        return None
    return None


def _write_registry_install_dir(target: Path) -> None:
    if os.name != "nt":
        return
    try:
        import winreg

        with winreg.CreateKey(winreg.HKEY_CURRENT_USER, REG_KEY_PATH) as key:
            winreg.SetValueEx(key, REG_VALUE_INSTALL_DIR, 0, winreg.REG_SZ, str(target.resolve()))
    except Exception:
        pass


def read_saved_install_dir(state_file: Path | None = None) -> Path | None:
    sf = state_file if state_file is not None else get_default_state_file()
    data = _read_json_dict(sf)
    raw = str(data.get("install_dir") or "").strip()
    if raw:
        return Path(raw)
    if state_file is None:
        return _read_registry_install_dir()
    return None


def save_install_state(target: Path, version: str, state_file: Path | None = None) -> None:
    sf = state_file if state_file is not None else get_default_state_file()
    try:
        sf.parent.mkdir(parents=True, exist_ok=True)
        payload = {
            "install_dir": str(target.resolve()),
            "version": version,
            "updated_at": int(time.time()),
        }
        sf.write_text(json.dumps(payload, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")
    except OSError:
        pass
    if state_file is None:
        _write_registry_install_dir(target)


def parse_desktop_shortcut_dir(desktop_dir: Path | None = None) -> Path | None:
    desk = desktop_dir if desktop_dir is not None else get_default_desktop_dir()
    bat = desk / DESKTOP_SHORTCUT_NAME
    if not bat.is_file():
        return None
    try:
        text = bat.read_text(encoding="utf-8", errors="ignore")
    except OSError:
        return None
    m = re.search(r'^\s*cd\s+/d\s+"([^"]+)"', text, re.IGNORECASE | re.MULTILINE)
    if not m:
        m = re.search(r'^\s*cd\s+/d\s+([^\r\n]+)', text, re.IGNORECASE | re.MULTILINE)
    if not m:
        return None
    raw = m.group(1).strip().strip('"')
    return Path(raw) if raw else None


def detect_existing_install_dir(
    exe_dir: Path | None = None,
    cwd: Path | None = None,
    state_file: Path | None = None,
    desktop_dir: Path | None = None,
    default_dir: Path | None = None,
) -> Path | None:
    cand_exe = exe_dir if exe_dir is not None else get_exe_dir()
    cand_cwd = cwd if cwd is not None else Path.cwd()
    cand_default = default_dir if default_dir is not None else get_default_install_dir()

    candidates: list[Path | None] = [
        cand_exe,
        cand_cwd,
        read_saved_install_dir(state_file),
        parse_desktop_shortcut_dir(desktop_dir),
        cand_default,
    ]
    seen: set[str] = set()
    for cand in candidates:
        if cand is None:
            continue
        try:
            norm = os.path.normcase(str(cand.expanduser().resolve()))
        except OSError:
            continue
        if norm in seen:
            continue
        seen.add(norm)
        info = inspect_install_dir(cand)
        if info is not None:
            return info["path"]
    return None


def merge_config(existing_cfg: dict[str, Any] | None, port: int, token: str) -> dict[str, Any]:
    cfg: dict[str, Any] = dict(existing_cfg) if isinstance(existing_cfg, dict) else {}
    cfg.setdefault("host", "0.0.0.0")
    cfg["port"] = int(port)
    cfg["token"] = token
    cfg.setdefault("default_cwd", "")
    cfg.setdefault("allowed_roots", [])
    cfg.setdefault("created_at", int(time.time()))
    return cfg


def get_port_listening_pids(port: int | None) -> list[int]:
    if os.name != "nt" or not port or int(port) <= 0:
        return []
    ps_script = (
        "$ErrorActionPreference='SilentlyContinue';"
        f"$p = @((Get-NetTCPConnection -LocalPort {int(port)} -State Listen).OwningProcess | Select-Object -Unique);"
        "if ($p.Count -gt 0) { ConvertTo-Json -Compress -InputObject $p } else { '[]' }"
    )
    try:
        proc = subprocess.run(
            ["powershell", "-NoProfile", "-Command", ps_script],
            capture_output=True,
            text=True,
            timeout=6,
            creationflags=CREATE_NO_WINDOW,
        )
        raw = (proc.stdout or "").strip()
        parsed = json.loads(raw) if raw.startswith("[") else []
        return [int(x) for x in parsed if isinstance(x, (int, str)) and str(x).isdigit() and int(x) != os.getpid()]
    except Exception:
        return []


def stop_running_agent(target: Path, port: int | None = None, wait_seconds: float = 3.0) -> list[int]:
    if os.name != "nt":
        return []
    target_norm = str(target.resolve()).rstrip("\\/")
    port_val = int(port) if port and int(port) > 0 else 0
    ps_script = (
        "$ErrorActionPreference='SilentlyContinue';"
        f"$target={json.dumps(target_norm)};"
        f"$selfPid={os.getpid()};"
        f"$port={port_val};"
        "$pids = New-Object System.Collections.Generic.HashSet[int];"
        "$ownerPids = New-Object System.Collections.Generic.HashSet[int];"
        "if ($port -gt 0) {"
        "  Get-NetTCPConnection -LocalPort $port -State Listen | ForEach-Object { [void]$ownerPids.Add([int]$_.OwningProcess) }"
        "};"
        "Get-CimInstance Win32_Process | ForEach-Object {"
        "  $p = [int]$_.ProcessId;"
        "  if ($p -eq $selfPid) { return };"
        "  $name = [string]$_.Name;"
        "  $exe = [string]$_.ExecutablePath;"
        "  $cmd = [string]$_.CommandLine;"
        "  if ($name -ieq 'pc_agent.exe') {"
        "    if (-not $exe -or $exe.StartsWith($target, [System.StringComparison]::OrdinalIgnoreCase) -or $ownerPids.Contains($p)) {"
        "      [void]$pids.Add($p)"
        "    }"
        "  } elseif ($name -ieq 'python.exe' -or $name -ieq 'pythonw.exe' -or $name -ieq 'py.exe') {"
        "    if (($ownerPids.Contains($p) -and (-not $cmd -or $cmd -match 'pc_agent\\.py')) -or ($cmd -match 'pc_agent\\.py' -and $cmd.IndexOf($target, [System.StringComparison]::OrdinalIgnoreCase) -ge 0)) {"
        "      [void]$pids.Add($p)"
        "    }"
        "  }"
        "};"
        "$arr = @($pids);"
        "foreach ($p in $arr) { Stop-Process -Id $p -Force -ErrorAction SilentlyContinue };"
        "if ($arr.Count -gt 0) { ConvertTo-Json -Compress -InputObject $arr } else { '[]' }"
    )
    try:
        proc = subprocess.run(
            ["powershell", "-NoProfile", "-Command", ps_script],
            capture_output=True,
            text=True,
            timeout=10,
            creationflags=CREATE_NO_WINDOW,
        )
        raw = (proc.stdout or "").strip()
        stopped = json.loads(raw) if raw.startswith("[") else []
        stopped_pids = [int(p) for p in stopped if isinstance(p, (int, str)) and str(p).isdigit()]
    except Exception:
        return []

    if not stopped_pids or wait_seconds <= 0:
        return stopped_pids

    deadline = time.monotonic() + wait_seconds
    while time.monotonic() < deadline:
        id_list = ",".join(str(p) for p in stopped_pids)
        check = subprocess.run(
            [
                "powershell",
                "-NoProfile",
                "-Command",
                f"@(Get-Process -Id {id_list} -ErrorAction SilentlyContinue).Count",
            ],
            capture_output=True,
            text=True,
            timeout=5,
            creationflags=CREATE_NO_WINDOW,
        )
        if (check.stdout or "").strip() == "0":
            break
        time.sleep(0.2)
    return stopped_pids


def safe_replace_file(src: Path, dst: Path, retries: int = 10, delay: float = 0.25) -> None:
    dst.parent.mkdir(parents=True, exist_ok=True)
    tmp = dst.parent / f"{dst.name}.new"
    shutil.copy2(src, tmp)
    last_err: Exception | None = None
    for attempt in range(max(1, retries)):
        try:
            os.replace(tmp, dst)
            return
        except PermissionError as exc:
            last_err = exc
            if attempt < retries - 1:
                time.sleep(delay)

    # 兜底：若目标 EXE 仍被占用，先改名为 .old，再落新文件。
    old = dst.parent / f"{dst.name}.old"
    if old.exists():
        try:
            old.unlink()
        except OSError:
            pass
    try:
        if dst.exists():
            os.replace(dst, old)
        os.replace(tmp, dst)
    except Exception:
        if tmp.exists():
            try:
                tmp.unlink()
            except OSError:
                pass
        if last_err is not None:
            raise last_err
        raise
    try:
        if old.exists():
            old.unlink()
    except OSError:
        pass


def _cleanup_temp_artifacts(target: Path) -> None:
    for pattern in ("*.old", "*.new"):
        for stale in target.glob(pattern):
            try:
                stale.unlink()
            except OSError:
                pass


def detect_local_ip() -> str:
    try:
        s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        s.connect(("8.8.8.8", 80))
        ip = s.getsockname()[0]
        s.close()
        if ip:
            return ip
    except Exception:
        pass
    return "127.0.0.1"


def find_python_exe() -> str:
    for cand in ("python", "python3"):
        exe = shutil.which(cand)
        if exe and "WindowsApps" not in exe:
            return exe
    py_launcher = shutil.which("py")
    if py_launcher:
        return py_launcher
    return sys.executable


def _build_launcher_bat(target: Path, launch_line: str) -> str:
    # 不在 bat 中硬编码 GB_PC_TOKEN，让 pc_agent 始终以 pc_agent_config.json 为唯一权威来源。
    return (
        "@echo off\n"
        "chcp 65001 >nul\n"
        f'cd /d "{target}"\n'
        'if exist "%~dp0autostart_pc_agent.ps1" (\n'
        '  powershell.exe -NoProfile -ExecutionPolicy Bypass -WindowStyle Hidden -File "%~dp0autostart_pc_agent.ps1" -DelaySeconds 0\n'
        '  exit /b 0\n'
        ')\n'
        f"{launch_line}\n"
        "pause\n"
    )


def perform_install(
    target: Path,
    port: int,
    token: str,
    bundle_dir: Path | None = None,
    create_shortcut: bool = True,
    open_firewall: bool = True,
    start_after: bool = True,
    stop_existing: bool = True,
    state_file: Path | None = None,
    desktop_dir: Path | None = None,
) -> dict[str, Any]:
    bundle = bundle_dir if bundle_dir is not None else get_bundle_dir()
    resolved_target = target.expanduser()
    existing = inspect_install_dir(resolved_target)
    is_upgrade = existing is not None
    existing_cfg = existing["config"] if existing is not None else {}
    previous_version = existing["version"] if existing is not None else ""
    existing_token = str(existing_cfg.get("token") or "").strip()
    new_version = read_bundled_version(bundle)

    stopped_pids: list[int] = []
    still_listening_pids: list[int] = []
    if is_upgrade and stop_existing:
        stop_port = int(existing_cfg.get("port") or port or 8765)
        stopped_pids = stop_running_agent(resolved_target, port=stop_port)
        still_listening_pids = get_port_listening_pids(stop_port)

    resolved_target.mkdir(parents=True, exist_ok=True)
    _cleanup_temp_artifacts(resolved_target)

    for fname in AGENT_FILES:
        src = bundle / fname
        if src.exists():
            safe_replace_file(src, resolved_target / fname)

    # 安装包内置免 Python 的独立运行版 pc_agent.exe：优先用它；旧包没有时才退回系统 Python。
    bundled_exe = bundle / "pc_agent.exe"
    if bundled_exe.exists():
        safe_replace_file(bundled_exe, resolved_target / "pc_agent.exe")
        launch_line = f'"{resolved_target / "pc_agent.exe"}"'
    else:
        launch_line = f'"{find_python_exe()}" pc_agent.py'

    merged_cfg = merge_config(existing_cfg, port=port, token=token)
    (resolved_target / "pc_agent_config.json").write_text(
        json.dumps(merged_cfg, indent=2, ensure_ascii=False) + "\n",
        encoding="utf-8",
    )

    launcher_bat = resolved_target / "start_pc_agent.bat"
    launcher_bat.write_text(_build_launcher_bat(resolved_target, launch_line), encoding="utf-8")

    # 登录自启：指向 autostart_pc_agent.ps1（幂等：端口已监听则只弹地址窗口）
    try:
        import winreg

        autostart_ps1 = resolved_target / "autostart_pc_agent.ps1"
        if autostart_ps1.exists():
            with winreg.CreateKey(winreg.HKEY_CURRENT_USER, r"Software\Microsoft\Windows\CurrentVersion\Run") as run_key:
                winreg.SetValueEx(
                    run_key,
                    "GattaCorePCAgent",
                    0,
                    winreg.REG_SZ,
                    f'powershell.exe -NoProfile -ExecutionPolicy Bypass -WindowStyle Hidden -File "{autostart_ps1}"',
                )
    except Exception:
        pass

    if create_shortcut:
        desk = desktop_dir if desktop_dir is not None else get_default_desktop_dir()
        if desk.exists():
            safe_replace_file(launcher_bat, desk / DESKTOP_SHORTCUT_NAME)

    if open_firewall and os.name == "nt":
        subprocess.run(
            [
                "powershell",
                "-NoProfile",
                "-Command",
                f"New-NetFirewallRule -DisplayName 'GattaCore PCAgent' -Direction Inbound -Protocol TCP -LocalPort {int(port)} -Action Allow -Profile Private -RemoteAddress LocalSubnet -ErrorAction SilentlyContinue | Out-Null",
            ],
            capture_output=True,
            creationflags=CREATE_NO_WINDOW,
        )

    save_install_state(resolved_target, new_version, state_file=state_file)

    if start_after and os.name == "nt" and not still_listening_pids:
        subprocess.Popen(["cmd.exe", "/c", "start", "", str(launcher_bat)], cwd=str(resolved_target))

    return {
        "mode": "upgrade" if is_upgrade else "install",
        "target": str(resolved_target),
        "version": new_version,
        "previous_version": previous_version,
        "port": int(port),
        "token": token,
        "preserved_token": bool(is_upgrade and existing_token and token == existing_token),
        "stopped_pids": stopped_pids,
        "port_still_occupied_pids": still_listening_pids,
    }


class InstallerWizardApp:
    def __init__(self, root: Any, tk_mod: Any, filedialog_mod: Any, messagebox_mod: Any, ttk_mod: Any) -> None:
        self.root = root
        self.tk = tk_mod
        self.filedialog = filedialog_mod
        self.messagebox = messagebox_mod
        self.ttk = ttk_mod

        self.bundle_version = read_bundled_version()
        self.root.title(f"Gatta Core PC Agent 安装 / 升级向导 ({self.bundle_version})")
        self.root.geometry("560x475")
        self.root.resizable(False, False)

        detected = detect_existing_install_dir()
        initial_dir = detected if detected is not None else get_default_install_dir()
        self._fresh_token = secrets.token_urlsafe(20)
        self._token_from_existing = False

        self.install_dir_var = tk_mod.StringVar(value=str(initial_dir))
        self.port_var = tk_mod.StringVar(value="8765")
        self.token_var = tk_mod.StringVar(value=self._fresh_token)
        self.preserve_token_var = tk_mod.BooleanVar(value=True)
        self.create_shortcut_var = tk_mod.BooleanVar(value=True)
        self.open_firewall_var = tk_mod.BooleanVar(value=True)
        self.start_after_var = tk_mod.BooleanVar(value=True)
        self._is_upgrade_mode = False

        self._build_ui()
        self._refresh_target_state()
        self.install_dir_var.trace_add("write", lambda *_: self._refresh_target_state())

    def _build_ui(self) -> None:
        ttk = self.ttk
        pad = {"padx": 18, "pady": 6}
        ttk.Label(
            self.root,
            text=f"Gatta Core · 电脑端控制代理（{self.bundle_version}）",
            font=("Segoe UI", 14, "bold"),
        ).pack(anchor="w", padx=18, pady=(16, 2))
        ttk.Label(
            self.root,
            text="自动检测已有安装并支持原地覆盖升级，保留原有 Token 与工作区配置。",
            foreground="#555555",
        ).pack(anchor="w", padx=18, pady=(0, 6))

        self.mode_banner = ttk.Label(self.root, text="", foreground="#0d6efd", wraplength=520, justify="left")
        self.mode_banner.pack(anchor="w", padx=18, pady=(0, 4))

        dir_frame = ttk.LabelFrame(self.root, text="安装目录")
        dir_frame.pack(fill="x", **pad)
        entry_row = ttk.Frame(dir_frame)
        entry_row.pack(fill="x", padx=10, pady=8)
        ttk.Entry(entry_row, textvariable=self.install_dir_var).pack(side="left", fill="x", expand=True, padx=(0, 8))
        ttk.Button(entry_row, text="浏览...", command=self._choose_dir).pack(side="right")

        net_frame = ttk.LabelFrame(self.root, text="服务端口与连接 Token")
        net_frame.pack(fill="x", **pad)
        grid = ttk.Frame(net_frame)
        grid.pack(fill="x", padx=10, pady=(8, 4))
        ttk.Label(grid, text="端口:").grid(row=0, column=0, sticky="w")
        ttk.Entry(grid, textvariable=self.port_var, width=10).grid(row=0, column=1, sticky="w", padx=(6, 18))
        ttk.Label(grid, text="Token:").grid(row=0, column=2, sticky="w")
        ttk.Entry(grid, textvariable=self.token_var, width=28).grid(row=0, column=3, sticky="w", padx=6)
        self.preserve_chk = ttk.Checkbutton(
            net_frame,
            text="检测到已有安装时保留原有 Token 与自定义配置（手机端无需重填）",
            variable=self.preserve_token_var,
            command=self._on_preserve_toggle,
        )
        self.preserve_chk.pack(anchor="w", padx=10, pady=(0, 8))

        opt_frame = ttk.LabelFrame(self.root, text="安装选项")
        opt_frame.pack(fill="x", **pad)
        ttk.Checkbutton(opt_frame, text=f"在桌面创建 / 更新「{DESKTOP_SHORTCUT_NAME}」", variable=self.create_shortcut_var).pack(anchor="w", padx=10, pady=3)
        ttk.Checkbutton(opt_frame, text="尝试添加 Windows 防火墙入站放行规则（需管理员权限）", variable=self.open_firewall_var).pack(anchor="w", padx=10, pady=3)
        ttk.Checkbutton(opt_frame, text="完成后立即启动 PC Agent", variable=self.start_after_var).pack(anchor="w", padx=10, pady=(3, 8))

        self.status_label = ttk.Label(self.root, text="", foreground="#157347")
        self.status_label.pack(anchor="w", padx=18, pady=(4, 0))

        btn_bar = ttk.Frame(self.root)
        btn_bar.pack(fill="x", side="bottom", padx=18, pady=14)
        ttk.Button(btn_bar, text="取消", command=self.root.destroy).pack(side="right", padx=(8, 0))
        self.install_btn = ttk.Button(btn_bar, text="立即安装", command=self._install)
        self.install_btn.pack(side="right")

    def _refresh_target_state(self) -> None:
        raw = self.install_dir_var.get().strip()
        info = inspect_install_dir(Path(raw)) if raw else None
        if info is not None:
            self._is_upgrade_mode = True
            old_ver = info["version"] or "未知版本"
            self.mode_banner.config(
                text=f"检测到已有安装（{old_ver} → {self.bundle_version}），将直接覆盖替换程序并保留原有 Token 与配置。",
                foreground="#0d6efd",
            )
            self.install_btn.config(text="覆盖升级")
            cfg = info["config"]
            if cfg.get("port"):
                self.port_var.set(str(cfg["port"]))
            existing_token = str(cfg.get("token") or "").strip()
            if existing_token and self.preserve_token_var.get():
                self.token_var.set(existing_token)
                self._token_from_existing = True
        else:
            self._is_upgrade_mode = False
            self.mode_banner.config(
                text=f"全新安装（{self.bundle_version}）· 将释放服务并生成独立连接 Token。",
                foreground="#555555",
            )
            self.install_btn.config(text="立即安装")
            if self._token_from_existing:
                self.token_var.set(self._fresh_token)
                self._token_from_existing = False

    def _on_preserve_toggle(self) -> None:
        if self._is_upgrade_mode:
            if self.preserve_token_var.get():
                self._refresh_target_state()
            else:
                self.token_var.set(self._fresh_token)
                self._token_from_existing = False

    def _choose_dir(self) -> None:
        chosen = self.filedialog.askdirectory(initialdir=self.install_dir_var.get())
        if chosen:
            self.install_dir_var.set(chosen)

    def _install(self) -> None:
        target = Path(self.install_dir_var.get().strip() or str(get_default_install_dir()))
        try:
            port = int(self.port_var.get().strip() or "8765")
            if not (1 <= port <= 65535):
                raise ValueError("out of range")
        except ValueError:
            self.messagebox.showerror("参数错误", "端口号必须是 1~65535 之间的有效数字")
            return
        token = self.token_var.get().strip() or secrets.token_urlsafe(20)

        try:
            result = perform_install(
                target=target,
                port=port,
                token=token,
                create_shortcut=self.create_shortcut_var.get(),
                open_firewall=self.open_firewall_var.get(),
                start_after=self.start_after_var.get(),
                stop_existing=True,
            )
            ip = detect_local_ip()
            if result["mode"] == "upgrade":
                self.status_label.config(text=f"覆盖升级完成（{result['version']}）· 地址: http://{ip}:{port}")
                title = "覆盖升级完成"
                header = (
                    "覆盖升级完成（已自动保留原有 Token，手机端无需重新配对）"
                    if result["preserved_token"]
                    else "覆盖升级完成（已更新 Token，请在手机端同步更新）"
                )
            else:
                self.status_label.config(text=f"安装完成（{result['version']}）· 地址: http://{ip}:{port}")
                title = "安装完成"
                header = "安装完成，请在手机 Gatta Core 的电脑控制设置中填入以下信息。"

            occupied = result.get("port_still_occupied_pids") or []
            if occupied:
                pid_str = ", ".join(str(p) for p in occupied)
                self.status_label.config(text=f"文件已更新为 {result['version']}，但端口 {port} 仍被 PID {pid_str} 占用")
                self.messagebox.showwarning(
                    "升级文件已写入，需结束旧进程",
                    f"新版 {result['version']} 文件已写入：\n{result['target']}\n\n"
                    f"但旧进程（PID: {pid_str}，可能为管理员权限）仍占用端口 {port}，未能自动重启。\n"
                    f"请在管理员 PowerShell 中结束 PID {pid_str} 后，再双击启动：\n"
                    f"{Path(result['target']) / 'start_pc_agent.bat'}",
                )
            else:
                self.messagebox.showinfo(
                    title,
                    f"{header}\n\n"
                    f"安装目录:\n{result['target']}\n"
                    f"版本: {result['version']}\n"
                    f"电脑端 IP: {ip}\n"
                    f"端口: {port}\n"
                    f"Token: {token}",
                )
        except Exception as exc:
            self.messagebox.showerror("安装失败", str(exc))


def _run_cli_upgrade(args: argparse.Namespace) -> int:
    target = Path(args.dir).expanduser() if args.dir else detect_existing_install_dir()
    if target is None:
        target = get_default_install_dir()
    info = inspect_install_dir(target)
    cfg = info["config"] if info is not None else {}
    port = int(args.port) if args.port else int(cfg.get("port") or 8765)
    token = str(cfg.get("token") or "").strip() or secrets.token_urlsafe(20)
    result = perform_install(
        target=target,
        port=port,
        token=token,
        create_shortcut=not args.no_shortcut,
        open_firewall=not args.no_firewall,
        start_after=not args.no_start,
        stop_existing=True,
    )
    print(json.dumps(result, ensure_ascii=False, indent=2))
    return 0


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="Gatta Core PC Agent 安装 / 覆盖升级向导")
    parser.add_argument("--upgrade", action="store_true", help="静默检测并覆盖升级已有安装")
    parser.add_argument("--dir", type=str, default="", help="指定目标安装目录")
    parser.add_argument("--port", type=int, default=0, help="覆盖服务端口（默认保留原有配置或 8765）")
    parser.add_argument("--no-start", action="store_true", help="完成后不自动启动 PC Agent")
    parser.add_argument("--no-firewall", action="store_true", help="不尝试修改防火墙规则")
    parser.add_argument("--no-shortcut", action="store_true", help="不创建或更新桌面快捷方式")
    args = parser.parse_args(argv)

    if args.upgrade:
        return _run_cli_upgrade(args)

    import tkinter as tk
    from tkinter import filedialog, messagebox, ttk

    root = tk.Tk()
    InstallerWizardApp(root, tk, filedialog, messagebox, ttk)
    root.mainloop()
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
