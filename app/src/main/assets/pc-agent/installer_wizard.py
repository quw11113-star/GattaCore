"""
Gatta Core PC Agent · 图形化安装向导（可打包为独立安装 EXE）
"""

from __future__ import annotations

import json
import os
import secrets
import shutil
import socket
import subprocess
import sys
import tkinter as tk
from pathlib import Path
from tkinter import filedialog, messagebox, ttk


def get_bundle_dir() -> Path:
    if getattr(sys, "frozen", False) and hasattr(sys, "_MEIPASS"):
        return Path(getattr(sys, "_MEIPASS"))
    return Path(__file__).resolve().parent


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


class InstallerWizardApp:
    def __init__(self, root: tk.Tk) -> None:
        self.root = root
        self.root.title("Gatta Core PC Agent 安装向导")
        self.root.geometry("540x430")
        self.root.resizable(False, False)

        default_dir = str(Path(os.environ.get("LOCALAPPDATA", os.path.expanduser("~"))) / "GattaCore" / "PCAgent")
        self.install_dir_var = tk.StringVar(value=default_dir)
        self.port_var = tk.StringVar(value="8765")
        self.token_var = tk.StringVar(value=secrets.token_urlsafe(20))
        self.create_shortcut_var = tk.BooleanVar(value=True)
        self.open_firewall_var = tk.BooleanVar(value=True)
        self.start_after_var = tk.BooleanVar(value=True)

        self._build_ui()

    def _build_ui(self) -> None:
        pad = {"padx": 18, "pady": 6}
        ttk.Label(self.root, text="Gatta Core · 电脑端控制代理安装程序", font=("Segoe UI", 14, "bold")).pack(anchor="w", padx=18, pady=(16, 2))
        ttk.Label(self.root, text="释放本地控制服务、生成独立连接密钥，并生成一键启动脚本。", foreground="#555555").pack(anchor="w", padx=18, pady=(0, 10))

        dir_frame = ttk.LabelFrame(self.root, text="安装目录")
        dir_frame.pack(fill="x", **pad)
        entry_row = ttk.Frame(dir_frame)
        entry_row.pack(fill="x", padx=10, pady=8)
        ttk.Entry(entry_row, textvariable=self.install_dir_var).pack(side="left", fill="x", expand=True, padx=(0, 8))
        ttk.Button(entry_row, text="浏览...", command=self._choose_dir).pack(side="right")

        net_frame = ttk.LabelFrame(self.root, text="服务端口与连接 Token")
        net_frame.pack(fill="x", **pad)
        grid = ttk.Frame(net_frame)
        grid.pack(fill="x", padx=10, pady=8)
        ttk.Label(grid, text="端口:").grid(row=0, column=0, sticky="w")
        ttk.Entry(grid, textvariable=self.port_var, width=10).grid(row=0, column=1, sticky="w", padx=(6, 18))
        ttk.Label(grid, text="Token:").grid(row=0, column=2, sticky="w")
        ttk.Entry(grid, textvariable=self.token_var, width=26).grid(row=0, column=3, sticky="w", padx=6)

        opt_frame = ttk.LabelFrame(self.root, text="安装选项")
        opt_frame.pack(fill="x", **pad)
        ttk.Checkbutton(opt_frame, text="在桌面创建「启动 Gatta Core PC Agent.bat」", variable=self.create_shortcut_var).pack(anchor="w", padx=10, pady=3)
        ttk.Checkbutton(opt_frame, text="尝试添加 Windows 防火墙入站放行规则（需管理员权限）", variable=self.open_firewall_var).pack(anchor="w", padx=10, pady=3)
        ttk.Checkbutton(opt_frame, text="安装完成后立即启动 PC Agent", variable=self.start_after_var).pack(anchor="w", padx=10, pady=(3, 8))

        self.status_label = ttk.Label(self.root, text="", foreground="#157347")
        self.status_label.pack(anchor="w", padx=18, pady=(4, 0))

        btn_bar = ttk.Frame(self.root)
        btn_bar.pack(fill="x", side="bottom", padx=18, pady=14)
        ttk.Button(btn_bar, text="取消", command=self.root.destroy).pack(side="right", padx=(8, 0))
        ttk.Button(btn_bar, text="立即安装", command=self._install).pack(side="right")

    def _choose_dir(self) -> None:
        chosen = filedialog.askdirectory(initialdir=self.install_dir_var.get())
        if chosen:
            self.install_dir_var.set(chosen)

    def _install(self) -> None:
        target = Path(self.install_dir_var.get().strip() or (Path.home() / "GattaCore" / "PCAgent"))
        try:
            port = int(self.port_var.get().strip() or "8765")
        except ValueError:
            messagebox.showerror("参数错误", "端口号必须是有效数字")
            return
        token = self.token_var.get().strip() or secrets.token_urlsafe(20)

        try:
            target.mkdir(parents=True, exist_ok=True)
            bundle = get_bundle_dir()
            for fname in ("pc_agent.py", "act_layer.py", "pty_layer.py"):
                src = bundle / fname
                if src.exists():
                    shutil.copy2(src, target / fname)

            # 安装包内置免 Python 的独立运行版 pc_agent.exe：优先用它；旧包没有时才退回系统 Python。
            bundled_exe = bundle / "pc_agent.exe"
            if bundled_exe.exists():
                shutil.copy2(bundled_exe, target / "pc_agent.exe")
                launch_line = f'"{target / "pc_agent.exe"}"'
            else:
                launch_line = f'"{find_python_exe()}" pc_agent.py'

            cfg = {"host": "0.0.0.0", "port": port, "token": token}
            (target / "pc_agent_config.json").write_text(
                json.dumps(cfg, indent=2, ensure_ascii=False) + "\n",
                encoding="utf-8",
            )

            launcher_bat = target / "start_pc_agent.bat"
            launcher_bat.write_text(
                "@echo off\n"
                "chcp 65001 >nul\n"
                f'cd /d "{target}"\n'
                f'set GB_PC_TOKEN={token}\n'
                f'{launch_line}\n'
                "pause\n",
                encoding="utf-8",
            )

            if self.create_shortcut_var.get():
                desktop = Path(os.environ.get("USERPROFILE", os.path.expanduser("~"))) / "Desktop"
                if desktop.exists():
                    shutil.copy2(launcher_bat, desktop / "启动 Gatta Core PC Agent.bat")

            if self.open_firewall_var.get():
                subprocess.run(
                    [
                        "powershell",
                        "-NoProfile",
                        "-Command",
                        f"New-NetFirewallRule -DisplayName 'GattaCore PCAgent' -Direction Inbound -Protocol TCP -LocalPort {port} -Action Allow -Profile Private -RemoteAddress LocalSubnet -ErrorAction SilentlyContinue | Out-Null",
                    ],
                    capture_output=True,
                )

            ip = detect_local_ip()
            if self.start_after_var.get():
                subprocess.Popen(["cmd.exe", "/c", "start", "", str(launcher_bat)], cwd=str(target))

            self.status_label.config(text=f"安装完成 · 地址: http://{ip}:{port}")
            messagebox.showinfo(
                "安装完成",
                f"已安装至:\n{target}\n\n"
                f"电脑端 IP: {ip}\n"
                f"端口: {port}\n"
                f"Token: {token}\n\n"
                "请在手机 Gatta Core 的电脑控制设置中填入以上信息。",
            )
        except Exception as exc:
            messagebox.showerror("安装失败", str(exc))


def main() -> None:
    root = tk.Tk()
    InstallerWizardApp(root)
    root.mainloop()


if __name__ == "__main__":
    main()
