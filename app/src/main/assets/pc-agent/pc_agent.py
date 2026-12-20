"""
Gatta Core PC Agent · 本地 HTTP 控制服务 v1.06（默认端口 8765）
支持同步动作、后台长任务（/exec_bg + /bg_status + /bg_wait + /log + /kill）、文件传输与桌面操作。
"""

from __future__ import annotations

import base64
import ctypes
import json
import os
import secrets
import socket
import subprocess
import sys
import threading
import time
import urllib.parse
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from typing import Any

from act_layer import (
    CREATE_NO_WINDOW,
    _default_cwd,
    act_apply_patch,
    act_clipboard,
    act_edit_text,
    act_exec,
    act_git,
    act_glob,
    act_grep,
    act_ls,
    act_outline,
    act_read_many,
    act_read_text,
    act_run_python,
    act_say,
    act_verify,
    act_volume,
    act_which,
    act_window,
    act_write_text,
)
from pty_layer import (
    pty_kill,
    pty_list,
    pty_read,
    pty_resize,
    pty_start,
    pty_write,
)

VERSION = "v1.06"
# 打包成独立 exe（PyInstaller 冻结）时，__file__ 在临时解包目录里；配置与日志要跟着 exe 走。
# 非冻结模式下允许 GB_PC_CONFIG_DIR 覆盖（供测试隔离使用，避免污染源码目录）。
_ENV_CONFIG_DIR = os.environ.get("GB_PC_CONFIG_DIR", "").strip()
BASE_DIR = (
    Path(sys.executable).resolve().parent
    if getattr(sys, "frozen", False)
    else (Path(_ENV_CONFIG_DIR).resolve() if _ENV_CONFIG_DIR else Path(__file__).resolve().parent)
)
CONFIG_FILE = BASE_DIR / "pc_agent_config.json"
LOG_DIR = BASE_DIR / "logs"
LOG_DIR.mkdir(parents=True, exist_ok=True)


def load_or_init_config() -> dict[str, Any]:
    if CONFIG_FILE.exists():
        try:
            cfg = json.loads(CONFIG_FILE.read_text(encoding="utf-8"))
            if isinstance(cfg, dict) and cfg.get("token"):
                return cfg
        except Exception:
            pass
    cfg = {
        "host": "0.0.0.0",
        "port": 8765,
        "token": secrets.token_urlsafe(24),
        # 默认工作目录；留空则用启动用户的主目录。填了就必须是真实存在的目录。
        "default_cwd": "",
        # 允许写入的工作区根目录列表；留空表示保持旧行为不限制。
        "allowed_roots": [],
        "created_at": int(time.time()),
    }
    CONFIG_FILE.write_text(json.dumps(cfg, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")
    return cfg


CONFIG = load_or_init_config()
AUTH_TOKEN = os.environ.get("GB_PC_TOKEN", "").strip() or str(CONFIG["token"])
# 让 act_layer 的 act_exec 与这里的后台任务共用同一个默认工作目录。
os.environ["GB_DEFAULT_CWD"] = str(CONFIG.get("default_cwd") or "").strip()
BG_JOBS: dict[str, dict[str, Any]] = {}
BG_LOCK = threading.Lock()

AUDIT_LOG = LOG_DIR / "audit.log"
AUDIT_LOCK = threading.Lock()
PROTECTED_READ_SUBSTRINGS = (
    "/appdata/roaming/microsoft/credentials",
    "/appdata/local/microsoft/credentials",
)
PROTECTED_WRITE_PREFIXES = (
    "c:/windows",
    "c:/program files",
    "c:/program files (x86)",
    "c:/programdata",
    "/etc",
    "/usr",
    "/bin",
    "/sbin",
    "/boot",
)


class PayloadTooLarge(Exception):
    pass


def _norm_path(raw: str) -> str | None:
    try:
        return str(Path(os.path.expanduser(raw)).resolve()).lower().replace("\\", "/")
    except Exception:
        return None


def _get_allowed_roots() -> list[Path]:
    env_val = os.environ.get("GB_PC_ALLOWED_ROOTS", "").strip()
    raw_items: list[str]
    if env_val:
        raw_items = [part.strip() for part in env_val.split(os.pathsep) if part.strip()]
    else:
        cfg_val = CONFIG.get("allowed_roots")
        raw_items = [str(p).strip() for p in cfg_val if str(p).strip()] if isinstance(cfg_val, list) else []
    roots: list[Path] = []
    for item in raw_items:
        try:
            roots.append(Path(os.path.expanduser(item)).resolve())
        except Exception:
            continue
    return roots


def _path_guard(raw_path: str, write: bool) -> str | None:
    """远端路径保护：返回拒绝原因，None 表示放行。"""
    if not raw_path or not str(raw_path).strip():
        return None
    norm = _norm_path(str(raw_path))
    if norm is None:
        return "invalid path"
    if norm == str(CONFIG_FILE).lower().replace("\\", "/"):
        return "refuse to access pc_agent config file"
    if ".ssh" in norm.split("/") or any(part in norm for part in PROTECTED_READ_SUBSTRINGS):
        return "refuse to access credential path"
    if write:
        if any(norm.startswith(prefix) for prefix in PROTECTED_WRITE_PREFIXES):
            return "refuse to write protected system path"
        if "start menu/programs/startup" in norm:
            return "refuse to write Windows startup folder"
        roots = _get_allowed_roots()
        if roots:
            try:
                target = Path(os.path.expanduser(str(raw_path))).resolve()
                if not any(target.is_relative_to(r) for r in roots):
                    return "refuse to write outside allowed_roots"
            except Exception:
                return "invalid path"
    return None


def _within_log_dir(path: Path) -> bool:
    try:
        return path.resolve().is_relative_to(LOG_DIR.resolve())
    except Exception:
        return False


_AUDIT_REDACTED_LEN_KEYS = {
    "text",
    "text_b64",
    "content",
    "content_b64",
    "patch",
    "patch_text",
    "old_text",
    "new_text",
}


def _summarize_audit_detail(payload: dict[str, Any]) -> str:
    """脱敏摘要：对大文本/补丁/敏感输入仅记录长度或条数，避免落盘源码全文或明文密码。"""
    nested = payload.get("args")
    src = nested if isinstance(nested, dict) else payload
    if not isinstance(src, dict):
        return str(src)[:200]
    safe: dict[str, Any] = {}
    for k, v in src.items():
        lk = str(k).lower()
        if lk in _AUDIT_REDACTED_LEN_KEYS:
            safe[f"{k}_len"] = len(str(v))
        elif lk == "edits" and isinstance(v, list):
            safe["edits_count"] = len(v)
        elif lk == "keys" and isinstance(v, list):
            safe["keys_count"] = len(v)
        elif isinstance(v, (int, float, bool)):
            safe[k] = v
        elif isinstance(v, str):
            safe[k] = v[:120]
        else:
            safe[k] = f"<{type(v).__name__}>"
    return json.dumps(safe, ensure_ascii=False)[:300]


def _audit(event: str, **fields: Any) -> None:
    try:
        rec: dict[str, Any] = {"ts": time.strftime("%Y-%m-%d %H:%M:%S"), "event": event}
        for key, value in fields.items():
            rec[key] = value if isinstance(value, (int, float, bool)) else str(value)[:300]
        line = json.dumps(rec, ensure_ascii=False)
        with AUDIT_LOCK:
            with AUDIT_LOG.open("a", encoding="utf-8") as fh:
                fh.write(line + "\n")
    except Exception:
        pass


def get_local_ips() -> list[str]:
    ips: list[str] = []
    try:
        hostname = socket.gethostname()
        for info in socket.getaddrinfo(hostname, None, socket.AF_INET):
            ip = info[4][0]
            if ip and not ip.startswith("127.") and ip not in ips:
                ips.append(ip)
    except Exception:
        pass
    try:
        s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        s.connect(("8.8.8.8", 80))
        ip = s.getsockname()[0]
        s.close()
        if ip and ip not in ips:
            ips.insert(0, ip)
    except Exception:
        pass
    return ips or ["127.0.0.1"]


def _tail_file(path: Path, tail_lines: int = 80) -> str:
    """从文件末尾反向 seek 分块读取最后 N 行，避免大日志整文件读入内存。"""
    if not path.exists():
        return ""
    try:
        file_size = os.path.getsize(path)
        n = max(1, min(int(tail_lines or 80), 1000))
        block = 8192
        pos = file_size
        collected = b""
        with path.open("rb") as f:
            while pos > 0 and collected.count(b"\n") <= n and len(collected) < 4 * 1024 * 1024:
                read_size = min(block, pos)
                pos -= read_size
                f.seek(pos)
                collected = f.read(read_size) + collected
        text = collected.decode("utf-8", errors="replace")
        return "\n".join(text.splitlines()[-n:])[-12000:]
    except Exception:
        return ""


def _tail_file_bytes(path: Path, byte_offset: int | None = None, max_bytes: int = 65536) -> dict[str, Any]:
    """增量读取模式：给定 byte_offset 从该位置读最多 max_bytes。"""
    if not path.exists():
        return {"text": "", "next_offset": 0, "file_size": 0, "eof": True}
    try:
        file_size = os.path.getsize(path)
        start = 0 if byte_offset is None else max(0, min(int(byte_offset), file_size))
        with path.open("rb") as f:
            f.seek(start)
            chunk = f.read(max_bytes)
            next_off = f.tell()
        return {
            "text": chunk.decode("utf-8", errors="replace"),
            "next_offset": next_off,
            "file_size": file_size,
            "eof": next_off >= file_size,
        }
    except Exception:
        return {"text": "", "next_offset": 0, "file_size": 0, "eof": True}


MAX_FINISHED_BG_JOBS = 50


def _prune_finished_bg_jobs(max_finished: int = MAX_FINISHED_BG_JOBS) -> int:
    """仅淘汰已结束任务；按结束时间升序保留最近 max_finished 条，运行中的永不淘汰。"""
    with BG_LOCK:
        finished = [
            (jid, rec.get("finished_at") or rec.get("started_at") or 0.0)
            for jid, rec in BG_JOBS.items()
            if rec.get("exit_code") is not None
        ]
        if len(finished) <= max_finished:
            return 0
        finished.sort(key=lambda it: it[1])
        removed = 0
        for jid, _ in finished[: len(finished) - max_finished]:
            rec = BG_JOBS.pop(jid, None)
            if rec is not None:
                removed += 1
        return removed


def _start_bg_job(cmd: str, cwd: str | None = None, shell: str = "powershell") -> dict[str, Any]:
    if not cmd or not cmd.strip():
        return {"ok": False, "error": "empty cmd"}
    job_id = f"bg_{int(time.time() * 1000)}_{secrets.token_hex(3)}"
    log_path = LOG_DIR / f"{job_id}.log"
    work_dir = cwd if (cwd and Path(cwd).exists()) else _default_cwd()
    log_file = open(log_path, "w", encoding="utf-8", errors="replace")
    done_event = threading.Event()
    started_at = time.time()

    use_cmd = (shell or "powershell").strip().lower() == "cmd"
    # cmd 分支走字符串直传（shell=True），避免 cmd.exe /c 的引号剥离规则
    # 把含空格的路径吃掉；powershell 分支保持 list 形式。
    common = dict(
        cwd=work_dir,
        stdin=subprocess.DEVNULL,
        stdout=log_file,
        stderr=subprocess.STDOUT,
        text=True,
        creationflags=CREATE_NO_WINDOW,
    )
    try:
        if use_cmd:
            proc = subprocess.Popen(cmd, shell=True, **common)
        else:
            proc = subprocess.Popen(
                ["powershell", "-NoProfile", "-NonInteractive", "-ExecutionPolicy", "Bypass", "-Command", cmd],
                **common,
            )
    except Exception:
        log_file.close()
        raise
    record: dict[str, Any] = {
        "job_id": job_id,
        "pid": proc.pid,
        "cmd": cmd,
        "cwd": work_dir,
        "log_path": str(log_path),
        "started_at": started_at,
        "finished_at": None,
        "exit_code": None,
        "proc": proc,
        "log_file": log_file,
        "done_event": done_event,
    }
    with BG_LOCK:
        BG_JOBS[job_id] = record
    _prune_finished_bg_jobs()

    def _waiter():
        code = proc.wait()
        try:
            log_file.flush()
            log_file.close()
        except Exception:
            pass
        with BG_LOCK:
            record["exit_code"] = code
            record["finished_at"] = time.time()
        done_event.set()

    threading.Thread(target=_waiter, daemon=True).start()
    return {
        "ok": True,
        "job_id": job_id,
        "pid": proc.pid,
        "status": "running",
        "log_path": str(log_path),
    }


def _bg_status(job_id: str = "", tail_lines: int = 80) -> dict[str, Any]:
    now = time.time()
    with BG_LOCK:
        if not job_id:
            items = []
            for jid, rec in list(BG_JOBS.items())[-30:]:
                code = rec["proc"].poll() if rec["exit_code"] is None else rec["exit_code"]
                running = code is None
                end_t = now if running else (rec["finished_at"] or now)
                items.append(
                    {
                        "job_id": jid,
                        "pid": rec["pid"],
                        "status": "running" if running else "exited",
                        "exit_code": code,
                        "elapsed_sec": round(end_t - rec["started_at"], 1),
                        "cmd": rec["cmd"][:160],
                    }
                )
            return {"ok": True, "count": len(items), "jobs": items}

        rec = BG_JOBS.get(job_id)
        if not rec:
            return {"ok": False, "error": f"job not found: {job_id}"}
        code = rec["proc"].poll() if rec["exit_code"] is None else rec["exit_code"]
        running = code is None
        end_t = now if running else (rec["finished_at"] or now)
        log_path = Path(rec["log_path"])
        pid = rec["pid"]
        cmd = rec["cmd"]
        elapsed = round(end_t - rec["started_at"], 1)

    return {
        "ok": True,
        "job_id": job_id,
        "pid": pid,
        "status": "running" if running else "exited",
        "exit_code": code,
        "elapsed_sec": elapsed,
        "cmd": cmd,
        "log_path": str(log_path),
        "tail": _tail_file(log_path, tail_lines=tail_lines),
    }


def _bg_wait(
    job_id: str,
    timeout_sec: int = 20,
    tail_lines: int = 100,
    byte_offset: int | None = None,
) -> dict[str, Any]:
    if not job_id:
        return {"ok": False, "error": "job_id is required"}
    with BG_LOCK:
        rec = BG_JOBS.get(job_id)
        if not rec:
            return {"ok": False, "error": f"job not found: {job_id}"}
        done_event: threading.Event = rec["done_event"]
        log_path = Path(rec["log_path"])

    wait_s = max(1, min(int(timeout_sec or 20), 55))
    woken_early = done_event.wait(timeout=wait_s)
    res = _bg_status(job_id=job_id, tail_lines=tail_lines)
    if byte_offset is not None:
        chunk = _tail_file_bytes(log_path, byte_offset=byte_offset)
        res.pop("tail", None)
        res["content"] = chunk["text"]
        res["next_offset"] = chunk["next_offset"]
        res["file_size"] = chunk["file_size"]
        res["eof"] = bool(chunk["eof"]) and res.get("status") == "exited"
    res["woken_early"] = bool(woken_early)
    res["waited_limit_sec"] = wait_s
    return res


def _read_bg_log(
    job_id: str = "",
    log_path: str = "",
    tail_lines: int = 120,
    byte_offset: int | None = None,
) -> dict[str, Any]:
    # 增量模式（byte_offset 指定）：返回 content / next_offset / eof，不整段重读。
    if byte_offset is not None:
        target: Path | None = None
        if job_id:
            with BG_LOCK:
                rec = BG_JOBS.get(job_id)
                if rec:
                    target = Path(rec["log_path"])
        elif log_path:
            target = Path(os.path.expanduser(log_path))
            if not _within_log_dir(target):
                return {"ok": False, "error": "log_path restricted to logs directory"}
        if target is None or not target.exists():
            return {"ok": False, "error": "log not found"}
        chunk = _tail_file_bytes(target, byte_offset=byte_offset)
        return {
            "ok": True,
            "log_path": str(target),
            "content": chunk["text"],
            "next_offset": chunk["next_offset"],
            "file_size": chunk["file_size"],
            "eof": chunk["eof"],
        }
    if job_id:
        return _bg_status(job_id=job_id, tail_lines=tail_lines)
    target = Path(os.path.expanduser(log_path)) if log_path else None
    if target and not _within_log_dir(target):
        return {"ok": False, "error": "log_path restricted to logs directory"}
    if not target or not target.exists():
        return {"ok": False, "error": "log not found"}
    return {
        "ok": True,
        "log_path": str(target),
        "tail": _tail_file(target, tail_lines=tail_lines),
    }


def _kill_process(pid: int | None = None, name: str = "", job_id: str = "") -> dict[str, Any]:
    if job_id:
        with BG_LOCK:
            rec = BG_JOBS.get(job_id)
            if rec:
                pid = rec["pid"]
    if pid and int(pid) > 0:
        if int(pid) in (os.getpid(), os.getppid()):
            return {"ok": False, "error": "refuse to kill pc_agent itself"}
        r = subprocess.run(
            ["taskkill", "/F", "/T", "/PID", str(int(pid))],
            stdin=subprocess.DEVNULL,
            capture_output=True,
            text=True,
            encoding="utf-8",
            errors="replace",
            creationflags=CREATE_NO_WINDOW,
        )
        return {"ok": r.returncode == 0, "pid": int(pid), "output": (r.stdout or r.stderr or "").strip()}
    if name and name.strip():
        clean_name = name.strip()
        if not clean_name.lower().endswith(".exe"):
            clean_name += ".exe"
        own_image = Path(sys.executable).name.lower()
        if clean_name.lower() in {own_image, "python.exe", "pythonw.exe", "pc_agent.exe"}:
            return {"ok": False, "error": "refuse to kill pc_agent runtime"}
        r = subprocess.run(
            ["taskkill", "/F", "/IM", clean_name],
            stdin=subprocess.DEVNULL,
            capture_output=True,
            text=True,
            encoding="utf-8",
            errors="replace",
            creationflags=CREATE_NO_WINDOW,
        )
        return {"ok": r.returncode == 0, "image": clean_name, "output": (r.stdout or r.stderr or "").strip()}
    return {"ok": False, "error": "provide job_id, pid, or name"}


_DPI_INITIALIZED = False


def _ensure_dpi_aware() -> None:
    """启用 Per-Monitor v2 DPI Awareness，确保截屏分辨率与鼠标坐标 1:1 对齐。"""
    global _DPI_INITIALIZED
    if _DPI_INITIALIZED or os.name != "nt":
        return
    try:
        user32 = ctypes.windll.user32
        # DPI_AWARENESS_CONTEXT_PER_MONITOR_AWARE_V2 = -4
        if hasattr(user32, "SetProcessDpiAwarenessContext"):
            user32.SetProcessDpiAwarenessContext(ctypes.c_void_p(-4))
        elif hasattr(user32, "SetProcessDPIAware"):
            user32.SetProcessDPIAware()
    except Exception:
        pass
    _DPI_INITIALIZED = True


def _take_screenshot(max_edge: int = 1600, quality: int = 80, fmt: str = "jpeg") -> dict[str, Any]:
    fmt_norm = (fmt or "jpeg").strip().lower()
    is_png = fmt_norm == "png"
    ext = "png" if is_png else "jpg"
    target_edge = max(320, min(int(max_edge or 1600), 4096))
    jpeg_q = max(40, min(int(quality or 80), 95))
    shot_path = LOG_DIR / f"shot_{int(time.time() * 1000)}.{ext}"
    b64_out = base64.b64encode(str(shot_path).encode("utf-8")).decode("ascii")
    save_block = (
        "$outBmp.Save($p, [System.Drawing.Imaging.ImageFormat]::Png); "
        if is_png
        else (
            "$enc = [System.Drawing.Imaging.ImageCodecInfo]::GetImageEncoders() | Where-Object { $_.MimeType -eq 'image/jpeg' }; "
            "$ep = New-Object System.Drawing.Imaging.EncoderParameters(1); "
            f"$ep.Param[0] = New-Object System.Drawing.Imaging.EncoderParameter([System.Drawing.Imaging.Encoder]::Quality, [long]{jpeg_q}); "
            "$outBmp.Save($p, $enc, $ep); "
        )
    )
    ps = (
        "Add-Type -TypeDefinition 'using System.Runtime.InteropServices; public class GattaDpi { "
        "[DllImport(\"user32.dll\")] public static extern bool SetProcessDPIAware(); "
        "[DllImport(\"user32.dll\")] public static extern bool SetProcessDpiAwarenessContext(System.IntPtr value); }' -ErrorAction SilentlyContinue; "
        "try { [GattaDpi]::SetProcessDpiAwarenessContext([System.IntPtr](-4)) | Out-Null } catch { [GattaDpi]::SetProcessDPIAware() | Out-Null }; "
        "Add-Type -AssemblyName System.Windows.Forms,System.Drawing; "
        "$b = [System.Windows.Forms.Screen]::PrimaryScreen.Bounds; "
        "$pw = $b.Width; $ph = $b.Height; "
        "$bmp = New-Object System.Drawing.Bitmap($pw, $ph); "
        "$g = [System.Drawing.Graphics]::FromImage($bmp); "
        "$g.CopyFromScreen($b.Location, [System.Drawing.Point]::Empty, $b.Size); "
        f"$maxE = {target_edge}; "
        "$ow = $pw; $oh = $ph; $outBmp = $bmp; "
        "if ([Math]::Max($pw, $ph) -gt $maxE) { "
        "  $scale = [double]$maxE / [double][Math]::Max($pw, $ph); "
        "  $ow = [Math]::Max(1, [int][Math]::Round($pw * $scale)); "
        "  $oh = [Math]::Max(1, [int][Math]::Round($ph * $scale)); "
        "  $outBmp = New-Object System.Drawing.Bitmap($ow, $oh); "
        "  $g2 = [System.Drawing.Graphics]::FromImage($outBmp); "
        "  $g2.InterpolationMode = [System.Drawing.Drawing2D.InterpolationMode]::HighQualityBicubic; "
        "  $g2.DrawImage($bmp, 0, 0, $ow, $oh); $g2.Dispose(); "
        "}; "
        f"$p = [System.Text.Encoding]::UTF8.GetString([System.Convert]::FromBase64String('{b64_out}')); "
        + save_block
        + "if ($outBmp -ne $bmp) { $outBmp.Dispose() }; $g.Dispose(); $bmp.Dispose(); "
        "Write-Output \"DIM:$ow,$oh,$pw,$ph\""
    )
    r = subprocess.run(
        ["powershell", "-NoProfile", "-NonInteractive", "-Command", ps],
        stdin=subprocess.DEVNULL,
        capture_output=True,
        text=True,
        encoding="utf-8",
        errors="replace",
        timeout=15,
        creationflags=CREATE_NO_WINDOW,
    )
    if r.returncode != 0 or not shot_path.exists():
        return {"ok": False, "error": (r.stderr or r.stdout or "screenshot failed").strip()}
    out_w = out_h = phys_w = phys_h = None
    for line in (r.stdout or "").splitlines():
        if line.startswith("DIM:"):
            parts = line[4:].strip().split(",")
            if len(parts) == 4 and all(p.isdigit() for p in parts):
                out_w, out_h, phys_w, phys_h = (int(p) for p in parts)
            break
    data = shot_path.read_bytes()
    res: dict[str, Any] = {
        "ok": True,
        "path": str(shot_path),
        "format": "png" if is_png else "jpeg",
        "size_bytes": len(data),
        "image_b64": base64.b64encode(data).decode("ascii"),
    }
    if out_w and out_h:
        res["width"] = out_w
        res["height"] = out_h
    if phys_w and phys_h:
        res["phys_width"] = phys_w
        res["phys_height"] = phys_h
    return res


def _send_keys(text: str = "", keys: list[str] | None = None) -> dict[str, Any]:
    parts = ["Add-Type -AssemblyName System.Windows.Forms"]
    if text:
        b64 = base64.b64encode(text.encode("utf-8")).decode("ascii")
        parts.append(
            "$oldClip = Get-Clipboard -Raw -ErrorAction SilentlyContinue; "
            f"$t = [System.Text.Encoding]::UTF8.GetString([System.Convert]::FromBase64String('{b64}')); "
            "Set-Clipboard -Value $t; "
            "[System.Windows.Forms.SendKeys]::SendWait('^v'); "
            "Start-Sleep -Milliseconds 120; "
            "if ($null -ne $oldClip) { Set-Clipboard -Value $oldClip }"
        )
    if keys:
        for k in keys:
            safe_k = str(k).replace("'", "''")
            parts.append(f"[System.Windows.Forms.SendKeys]::SendWait('{safe_k}')")
    r = subprocess.run(
        ["powershell", "-NoProfile", "-NonInteractive", "-Command", "; ".join(parts)],
        stdin=subprocess.DEVNULL,
        capture_output=True,
        text=True,
        encoding="utf-8",
        errors="replace",
        timeout=10,
        creationflags=CREATE_NO_WINDOW,
    )
    return {"ok": r.returncode == 0, "error": None if r.returncode == 0 else (r.stderr or r.stdout or "").strip()}


def _mouse_op(
    action: str = "click",
    x: int | None = None,
    y: int | None = None,
    button: str = "left",
    delta: int = 120,
    from_width: int | None = None,
    from_height: int | None = None,
) -> dict[str, Any]:
    _ensure_dpi_aware()
    user32 = ctypes.windll.user32
    target_x = int(x) if x is not None else None
    target_y = int(y) if y is not None else None
    if target_x is not None and target_y is not None:
        if from_width and from_height and int(from_width) > 0 and int(from_height) > 0:
            phys_w = int(user32.GetSystemMetrics(0))
            phys_h = int(user32.GetSystemMetrics(1))
            if phys_w > 0 and phys_h > 0:
                target_x = int(round(target_x * phys_w / int(from_width)))
                target_y = int(round(target_y * phys_h / int(from_height)))
        user32.SetCursorPos(target_x, target_y)
    act = (action or "click").lower()
    btn = (button or "left").lower()
    if act == "move":
        return {"ok": True, "action": "move", "x": target_x, "y": target_y}
    if act == "scroll":
        user32.mouse_event(0x0800, 0, 0, int(delta), 0)
        return {"ok": True, "action": "scroll", "delta": delta}
    down_flag, up_flag = (0x0002, 0x0004) if btn == "left" else ((0x0008, 0x0010) if btn == "right" else (0x0020, 0x0040))
    user32.mouse_event(down_flag, 0, 0, 0, 0)
    time.sleep(0.03)
    user32.mouse_event(up_flag, 0, 0, 0, 0)
    if act == "double_click":
        time.sleep(0.05)
        user32.mouse_event(down_flag, 0, 0, 0, 0)
        time.sleep(0.03)
        user32.mouse_event(up_flag, 0, 0, 0, 0)
    return {"ok": True, "action": act, "button": btn, "x": target_x, "y": target_y}


def dispatch_action(payload: dict[str, Any]) -> dict[str, Any]:
    op = str(payload.get("type") or payload.get("action") or "").strip().lower()
    # 兼容手机端嵌套 {"action": "...", "args": {...}} 以及扁平 JSON 两种形态
    nested = payload.get("args")
    params: dict[str, Any] = {**payload, **nested} if isinstance(nested, dict) else payload

    if op == "exec":
        return act_exec(
            cmd=str(params.get("cmd") or ""),
            cwd=params.get("cwd"),
            timeout=int(params.get("timeout") or 60),
            shell=str(params.get("shell") or "powershell"),
            session_id=(str(params.get("session_id")) if params.get("session_id") else None),
        )
    if op == "exec_bg":
        return _start_bg_job(
            cmd=str(params.get("cmd") or ""),
            cwd=params.get("cwd"),
            shell=str(params.get("shell") or "powershell"),
        )
    if op == "bg_status":
        return _bg_status(job_id=str(params.get("job_id") or ""), tail_lines=int(params.get("tail_lines") or 80))
    if op == "bg_wait":
        raw_off = params.get("byte_offset")
        byte_offset = int(raw_off) if raw_off not in (None, "") else None
        return _bg_wait(
            job_id=str(params.get("job_id") or ""),
            timeout_sec=int(params.get("timeout_sec") or 20),
            tail_lines=int(params.get("tail_lines") or 100),
            byte_offset=byte_offset,
        )
    if op == "pty_start":
        return pty_start(
            cmd=str(params.get("cmd") or ""),
            cwd=params.get("cwd"),
            cols=int(params.get("cols") or 120),
            rows=int(params.get("rows") or 36),
            shell=str(params.get("shell") or "powershell"),
        )
    if op == "pty_write":
        return pty_write(
            session_id=str(params.get("session_id") or ""),
            data=str(params.get("data") or ""),
            enter=bool(params.get("enter", False)),
            ctrl_c=bool(params.get("ctrl_c", False)),
        )
    if op == "pty_read":
        return pty_read(
            session_id=str(params.get("session_id") or ""),
            cursor=int(params.get("cursor") or 0),
            wait_sec=float(params.get("wait_sec") if params.get("wait_sec") not in (None, "") else 2.0),
            max_chars=int(params.get("max_chars") or 16000),
            strip_ansi=bool(params.get("strip_ansi", True)),
        )
    if op == "pty_resize":
        return pty_resize(
            session_id=str(params.get("session_id") or ""),
            cols=int(params.get("cols") or 120),
            rows=int(params.get("rows") or 36),
        )
    if op == "pty_list":
        return pty_list()
    if op == "pty_kill":
        return pty_kill(session_id=str(params.get("session_id") or ""))
    if op == "log":
        raw_offset = params.get("byte_offset")
        byte_offset = int(raw_offset) if raw_offset not in (None, "") else None
        return _read_bg_log(
            job_id=str(params.get("job_id") or ""),
            log_path=str(params.get("log_path") or ""),
            tail_lines=int(params.get("tail_lines") or params.get("tail") or 120),
            byte_offset=byte_offset,
        )
    if op == "kill":
        return _kill_process(pid=params.get("pid"), name=str(params.get("name") or ""), job_id=str(params.get("job_id") or ""))
    if op == "ls":
        guard = _path_guard(str(params.get("path") or ""), write=False)
        if guard:
            return {"ok": False, "error": guard}
        return act_ls(path=str(params.get("path") or "."), pattern=str(params.get("pattern") or "*"), limit=int(params.get("limit") or 100))
    if op == "read_text":
        guard = _path_guard(str(params.get("path") or ""), write=False)
        if guard:
            return {"ok": False, "error": guard}
        return act_read_text(
            path=str(params.get("path") or ""),
            max_chars=int(params.get("max_chars") or 32000),
            start_line=params.get("start_line"),
            max_lines=params.get("max_lines"),
        )
    if op == "write_text":
        guard = _path_guard(str(params.get("path") or ""), write=True)
        if guard:
            return {"ok": False, "error": guard}
        return act_write_text(
            path=str(params.get("path") or ""),
            text=str(params.get("text") or ""),
            text_b64=str(params.get("text_b64") or ""),
            append=bool(params.get("append", False)),
            crlf=bool(params.get("crlf", False)),
        )
    if op == "glob":
        guard = _path_guard(str(params.get("path") or ""), write=False)
        if guard:
            return {"ok": False, "error": guard}
        return act_glob(
            path=str(params.get("path") or "."),
            pattern=str(params.get("pattern") or "**/*"),
            max_results=int(params.get("max_results") or params.get("limit") or 200),
            include_hidden=bool(params.get("include_hidden", False)),
            respect_gitignore=bool(params.get("respect_gitignore", True)),
        )
    if op == "read_many":
        return act_read_many(
            items=params.get("items") if isinstance(params.get("items"), list) else [],
            max_total_chars=int(params.get("max_total_chars") or 48000),
            path_guard=_path_guard,
        )
    if op == "edit_text":
        guard = _path_guard(str(params.get("path") or ""), write=True)
        if guard:
            return {"ok": False, "error": guard}
        return act_edit_text(
            path=str(params.get("path") or ""),
            old_text=str(params.get("old_text") or ""),
            new_text=str(params.get("new_text") or ""),
            replace_all=bool(params.get("replace_all", False)),
            expected_revision=(str(params.get("expected_revision")) if params.get("expected_revision") else None),
            edits=params.get("edits") if isinstance(params.get("edits"), list) else None,
        )
    if op == "apply_patch":
        guard = _path_guard(str(params.get("root") or params.get("path") or ""), write=True)
        if guard:
            return {"ok": False, "error": guard}
        return act_apply_patch(
            patch_text=str(params.get("patch") or params.get("patch_text") or ""),
            root=str(params.get("root") or params.get("path") or "."),
            expected_revisions=params.get("expected_revisions") if isinstance(params.get("expected_revisions"), dict) else None,
            path_guard=_path_guard,
        )
    if op == "grep":
        guard = _path_guard(str(params.get("path") or ""), write=False)
        if guard:
            return {"ok": False, "error": guard}
        return act_grep(
            path=str(params.get("path") or "."),
            pattern=str(params.get("pattern") or ""),
            glob_filter=str(params.get("glob") or "*"),
            regex=bool(params.get("regex", False)),
            max_matches=int(params.get("max_matches") or 80),
            mode=str(params.get("mode") or "content"),
            context_lines=int(params.get("context_lines") or 0),
            ignore_case=bool(params.get("ignore_case", False)),
            file_type=str(params.get("file_type") or ""),
            respect_gitignore=bool(params.get("respect_gitignore", True)),
        )
    if op == "git":
        git_action = str(params.get("git_action") or params.get("sub_action") or "status").strip().lower()
        cwd_raw = str(params.get("cwd") or "").strip()
        path_raw = str(params.get("path") or "").strip()
        is_write_git = git_action in ("rollback", "restore")
        guard_cwd = _path_guard(cwd_raw or _default_cwd(), write=is_write_git)
        if guard_cwd:
            return {"ok": False, "error": guard_cwd}
        if path_raw and not is_write_git:
            guard_path = _path_guard(path_raw, write=False)
            if guard_path:
                return {"ok": False, "error": guard_path}
        return act_git(
            action=git_action,
            cwd=(cwd_raw or None),
            path=path_raw,
            paths=params.get("paths") if isinstance(params.get("paths"), list) else None,
            stat=bool(params.get("stat", False)),
            staged=bool(params.get("staged", False)),
            ref=str(params.get("ref") or ""),
            limit=int(params.get("limit") or 15),
            checkpoint=str(params.get("checkpoint") or ""),
            message=str(params.get("message") or ""),
            confirm_all=bool(params.get("confirm_all", False)),
            max_chars=int(params.get("max_chars") or 16000),
            path_guard=_path_guard,
        )
    if op == "outline":
        guard = _path_guard(str(params.get("path") or ""), write=False)
        if guard:
            return {"ok": False, "error": guard}
        return act_outline(
            path=str(params.get("path") or ""),
            max_symbols=int(params.get("max_symbols") or 200),
        )
    if op == "verify":
        return act_verify(
            cmd=str(params.get("cmd") or ""),
            cwd=params.get("cwd"),
            timeout=int(params.get("timeout") or 120),
            shell=str(params.get("shell") or "powershell"),
            max_diagnostics=int(params.get("max_diagnostics") or 30),
        )
    if op == "run_python":
        return act_run_python(
            file_path=str(params.get("file") or params.get("path") or ""),
            args=params.get("args") if isinstance(params.get("args"), list) else [],
            cwd=params.get("cwd"),
            timeout=int(params.get("timeout") or 60),
        )
    if op == "which":
        return act_which(names=params.get("names") if isinstance(params.get("names"), list) else [])
    if op == "window":
        return act_window(
            action=str(params.get("window_action") or params.get("sub_action") or "list"),
            title=str(params.get("title") or ""),
            hwnd=int(params.get("hwnd") or 0),
        )
    if op == "clipboard":
        return act_clipboard(
            action=str(params.get("clipboard_action") or params.get("sub_action") or "get"),
            text=str(params.get("text") or ""),
        )
    if op == "volume":
        return act_volume(level=params.get("level"), mute=params.get("mute"))
    if op == "say":
        return act_say(text=str(params.get("text") or ""), voice_wav=str(params.get("voice_wav") or ""))
    if op == "shot":
        return _take_screenshot(
            max_edge=int(params.get("max_edge") or 1600),
            quality=int(params.get("quality") or 80),
            fmt=str(params.get("format") or "jpeg"),
        )
    if op == "keys":
        return _send_keys(text=str(params.get("text") or ""), keys=params.get("keys"))
    if op == "mouse":
        return _mouse_op(
            action=str(params.get("mouse_action") or "click"),
            x=params.get("x"),
            y=params.get("y"),
            button=str(params.get("button") or "left"),
            delta=int(params.get("delta") or 120),
            from_width=params.get("from_width"),
            from_height=params.get("from_height"),
        )
    return {"ok": False, "error": f"unknown action type: {op}"}


class AgentHandler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def log_message(self, format: str, *args: Any) -> None:
        ts = time.strftime("%H:%M:%S")
        path = (getattr(self, "path", "") or "").split("?", 1)[0]
        print(f"[{ts}] {self.address_string()} - {self.command} {path}", flush=True)

    def _authorized(self) -> bool:
        if not AUTH_TOKEN:
            return False
        auth = self.headers.get("Authorization", "").strip()
        if auth.startswith("Bearer ") and secrets.compare_digest(auth[7:].strip(), AUTH_TOKEN):
            return True
        token = self.headers.get("X-Agent-Token", "").strip()
        return bool(token) and secrets.compare_digest(token, AUTH_TOKEN)

    def _send_json(self, code: int, body: dict[str, Any]) -> None:
        raw = json.dumps(body, ensure_ascii=False).encode("utf-8")
        self.send_response(code)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(raw)))
        # 客户端显式要求 close 才断开，否则走 HTTP/1.1 Keep-Alive 复用连接。
        conn_hdr = (self.headers.get("Connection") or "").lower()
        if "close" in conn_hdr:
            self.close_connection = True
            self.send_header("Connection", "close")
        else:
            self.send_header("Connection", "keep-alive")
        self.end_headers()
        self.wfile.write(raw)
        try:
            self.wfile.flush()
        except Exception:
            pass

    def _read_raw(self, max_bytes: int = 16 * 1024 * 1024) -> bytes:
        try:
            length = int(self.headers.get("Content-Length") or "0")
        except ValueError:
            self.close_connection = True
            raise PayloadTooLarge("invalid content-length")
        if length <= 0:
            return b""
        if length > max_bytes:
            # 不读余下的字节：直接关闭连接，避免污染 Keep-Alive 的下一请求。
            self.close_connection = True
            raise PayloadTooLarge(f"request body {length} exceeds limit {max_bytes}")
        return self.rfile.read(length)

    def _read_json(self) -> dict[str, Any]:
        data = self._read_raw(8 * 1024 * 1024)
        if not data:
            return {}
        return json.loads(data.decode("utf-8", errors="replace"))

    def do_GET(self) -> None:
        parsed = urllib.parse.urlparse(self.path)
        if not self._authorized():
            self._send_json(401, {"ok": False, "error": "unauthorized"})
            return
        if parsed.path == "/ping":
            self._send_json(
                200,
                {
                    "ok": True,
                    "service": "GattaCore-PCAgent",
                    "version": VERSION,
                    "hostname": socket.gethostname(),
                    "platform": sys.platform,
                    "cwd": os.getcwd(),
                    "ips": get_local_ips(),
                    "port": int(CONFIG.get("port", 8765)),
                },
            )
            return

        qs = urllib.parse.parse_qs(parsed.query)
        if parsed.path == "/get":
            rel = qs.get("path", [""])[0]
            guard = _path_guard(rel, write=False)
            if guard:
                _audit("get", ip=self.client_address[0], path=rel, allowed=False, reason=guard)
                self._send_json(403, {"ok": False, "error": guard})
                return
            p = Path(os.path.expanduser(rel))
            if not p.exists() or not p.is_file():
                _audit("get", ip=self.client_address[0], path=rel, allowed=True, found=False)
                self._send_json(404, {"ok": False, "error": "file not found"})
                return
            data = p.read_bytes()
            _audit("get", ip=self.client_address[0], path=rel, allowed=True, bytes=len(data))
            self.send_response(200)
            self.send_header("Content-Type", "application/octet-stream")
            self.send_header("Content-Length", str(len(data)))
            conn_hdr = (self.headers.get("Connection") or "").lower()
            if "close" in conn_hdr:
                self.close_connection = True
                self.send_header("Connection", "close")
            else:
                self.send_header("Connection", "keep-alive")
            self.end_headers()
            self.wfile.write(data)
            try:
                self.wfile.flush()
            except Exception:
                pass
            return

        if parsed.path == "/bg_status":
            job_id = qs.get("job_id", [""])[0]
            tail = int(qs.get("tail", ["80"])[0] or "80")
            self._send_json(200, _bg_status(job_id=job_id, tail_lines=tail))
            return

        if parsed.path == "/log":
            job_id = qs.get("job_id", [""])[0]
            log_path = qs.get("log_path", [""])[0]
            tail = int(qs.get("tail", ["120"])[0] or "120")
            raw_off = (qs.get("byte_offset", [""])[0] or "").strip()
            byte_offset = int(raw_off) if raw_off.lstrip("-").isdigit() else None
            self._send_json(200, _read_bg_log(job_id=job_id, log_path=log_path, tail_lines=tail, byte_offset=byte_offset))
            return

        if parsed.path == "/pty_list":
            self._send_json(200, pty_list())
            return

        if parsed.path == "/pty_read":
            sid = qs.get("session_id", [""])[0]
            cursor = int(qs.get("cursor", ["0"])[0] or "0")
            wait_sec = float(qs.get("wait_sec", ["2"])[0] or "2")
            max_chars = int(qs.get("max_chars", ["16000"])[0] or "16000")
            strip_ansi = qs.get("strip_ansi", ["1"])[0].lower() not in ("0", "false", "no")
            self._send_json(200, pty_read(session_id=sid, cursor=cursor, wait_sec=wait_sec, max_chars=max_chars, strip_ansi=strip_ansi))
            return

        self._send_json(404, {"ok": False, "error": "not found"})

    def do_POST(self) -> None:
        try:
            self._do_post()
        except PayloadTooLarge as exc:
            self._send_json(413, {"ok": False, "error": str(exc)})
        except (BrokenPipeError, ConnectionResetError):
            pass

    def _do_post(self) -> None:
        parsed = urllib.parse.urlparse(self.path)
        if not self._authorized():
            self._send_json(401, {"ok": False, "error": "unauthorized"})
            return

        # /put 兼容原始二进制流（?path=...）和 JSON content_b64 两种上传方式
        if parsed.path == "/put":
            qs = urllib.parse.parse_qs(parsed.query)
            query_path = (qs.get("path") or [""])[0].strip()
            ctype = (self.headers.get("Content-Type") or "").lower()
            raw_body = self._read_raw(16 * 1024 * 1024)
            if query_path and "application/json" not in ctype:
                guard = _path_guard(query_path, write=True)
                if guard:
                    _audit("put", ip=self.client_address[0], path=query_path, bytes=len(raw_body), allowed=False, reason=guard)
                    self._send_json(403, {"ok": False, "error": guard})
                    return
                p = Path(os.path.expanduser(query_path))
                p.parent.mkdir(parents=True, exist_ok=True)
                p.write_bytes(raw_body)
                _audit("put", ip=self.client_address[0], path=query_path, bytes=len(raw_body), allowed=True)
                self._send_json(200, {"ok": True, "path": str(p.resolve()), "bytes_written": len(raw_body)})
                return
            try:
                body = json.loads(raw_body.decode("utf-8", errors="replace")) if raw_body else {}
            except Exception as exc:
                self._send_json(400, {"ok": False, "error": f"invalid json: {exc}"})
                return
            out_path = str(body.get("path") or query_path)
            content_b64 = str(body.get("content_b64") or "")
            if not out_path:
                self._send_json(400, {"ok": False, "error": "missing path"})
                return
            guard = _path_guard(out_path, write=True)
            if guard:
                _audit("put", ip=self.client_address[0], path=out_path, bytes=len(content_b64), allowed=False, reason=guard)
                self._send_json(403, {"ok": False, "error": guard})
                return
            p = Path(os.path.expanduser(out_path))
            p.parent.mkdir(parents=True, exist_ok=True)
            data = base64.b64decode(content_b64) if content_b64 else b""
            p.write_bytes(data)
            _audit("put", ip=self.client_address[0], path=out_path, bytes=len(data), allowed=True)
            self._send_json(200, {"ok": True, "path": str(p.resolve()), "bytes_written": len(data)})
            return

        try:
            body = self._read_json()
        except PayloadTooLarge:
            raise
        except Exception as exc:
            self._send_json(400, {"ok": False, "error": f"invalid json: {exc}"})
            return

        if parsed.path == "/act":
            result = dispatch_action(body)
            _audit(
                "act",
                ip=self.client_address[0],
                action=str(body.get("action") or body.get("type") or ""),
                ok=bool(result.get("ok", False)),
                detail=_summarize_audit_detail(body),
            )
            self._send_json(200, result)
            return
        if parsed.path == "/exec_bg":
            cmd_str = str(body.get("cmd") or "")
            cwd_val = body.get("cwd")
            shell_val = str(body.get("shell") or "powershell")
            _audit("exec_bg", ip=self.client_address[0], cmd=cmd_str[:200], cwd=str(cwd_val or ""), shell=shell_val)
            self._send_json(
                200,
                _start_bg_job(cmd=cmd_str, cwd=cwd_val, shell=shell_val),
            )
            return
        if parsed.path == "/bg_status":
            self._send_json(200, _bg_status(job_id=str(body.get("job_id") or ""), tail_lines=int(body.get("tail_lines") or 80)))
            return
        if parsed.path == "/bg_wait":
            raw_off = body.get("byte_offset")
            byte_offset = int(raw_off) if raw_off not in (None, "") else None
            self._send_json(
                200,
                _bg_wait(
                    job_id=str(body.get("job_id") or ""),
                    timeout_sec=int(body.get("timeout_sec") or 20),
                    tail_lines=int(body.get("tail_lines") or 100),
                    byte_offset=byte_offset,
                ),
            )
            return
        if parsed.path == "/pty_start":
            cmd_str = str(body.get("cmd") or "")
            cwd_val = body.get("cwd")
            _audit("pty_start", ip=self.client_address[0], cmd=cmd_str[:200], cwd=str(cwd_val or ""))
            self._send_json(
                200,
                pty_start(
                    cmd=cmd_str,
                    cwd=cwd_val,
                    cols=int(body.get("cols") or 120),
                    rows=int(body.get("rows") or 36),
                    shell=str(body.get("shell") or "powershell"),
                ),
            )
            return
        if parsed.path == "/pty_write":
            sid = str(body.get("session_id") or "")
            data_str = str(body.get("data") or "")
            ctrl_c = bool(body.get("ctrl_c", False))
            enter = bool(body.get("enter", False))
            _audit("pty_write", ip=self.client_address[0], session_id=sid, data_len=len(data_str), enter=enter, ctrl_c=ctrl_c)
            self._send_json(200, pty_write(session_id=sid, data=data_str, enter=enter, ctrl_c=ctrl_c))
            return
        if parsed.path == "/pty_resize":
            self._send_json(
                200,
                pty_resize(
                    session_id=str(body.get("session_id") or ""),
                    cols=int(body.get("cols") or 120),
                    rows=int(body.get("rows") or 36),
                ),
            )
            return
        if parsed.path == "/pty_kill":
            sid = str(body.get("session_id") or "")
            _audit("pty_kill", ip=self.client_address[0], session_id=sid)
            self._send_json(200, pty_kill(session_id=sid))
            return
        if parsed.path == "/kill":
            _audit(
                "kill",
                ip=self.client_address[0],
                pid=str(body.get("pid") or ""),
                name=str(body.get("name") or ""),
                job_id=str(body.get("job_id") or ""),
            )
            self._send_json(200, _kill_process(pid=body.get("pid"), name=str(body.get("name") or ""), job_id=str(body.get("job_id") or "")))
            return
        if parsed.path == "/shot":
            _audit("shot", ip=self.client_address[0])
            self._send_json(
                200,
                _take_screenshot(
                    max_edge=int(body.get("max_edge") or 1600),
                    quality=int(body.get("quality") or 80),
                    fmt=str(body.get("format") or "jpeg"),
                ),
            )
            return
        if parsed.path == "/keys":
            text_val = str(body.get("text") or "")
            keys_val = body.get("keys")
            _audit(
                "keys",
                ip=self.client_address[0],
                text_len=len(text_val),
                keys_count=len(keys_val) if isinstance(keys_val, list) else 0,
            )
            self._send_json(200, _send_keys(text=text_val, keys=keys_val))
            return
        if parsed.path == "/mouse":
            m_act = str(body.get("action") or "click")
            m_x = body.get("x")
            m_y = body.get("y")
            m_btn = str(body.get("button") or "left")
            _audit("mouse", ip=self.client_address[0], action=m_act, x=str(m_x), y=str(m_y), button=m_btn)
            self._send_json(
                200,
                _mouse_op(
                    action=m_act,
                    x=m_x,
                    y=m_y,
                    button=m_btn,
                    delta=int(body.get("delta") or 120),
                    from_width=body.get("from_width"),
                    from_height=body.get("from_height"),
                ),
            )
            return

        self._send_json(404, {"ok": False, "error": "not found"})


def _prune_old_screenshots(keep_days: int = 7) -> None:
    try:
        cutoff = time.time() - keep_days * 86400
        for f in LOG_DIR.iterdir():
            if f.is_file() and f.name.startswith("shot_") and f.stat().st_mtime < cutoff:
                f.unlink(missing_ok=True)
    except Exception:
        pass


def _show_endpoint_window() -> None:
    """无控制台启动（pythonw）时看不到监听地址，弹一个地址小窗方便手机填地址。
    可用环境变量 GB_PC_NO_ENDPOINT_WINDOW=1 关闭。"""
    if os.environ.get("GB_PC_NO_ENDPOINT_WINDOW", "").strip():
        return
    script = BASE_DIR / "show_pc_agent_endpoint.ps1"
    if not script.exists():
        return
    try:
        subprocess.Popen(
            [
                "powershell.exe",
                "-NoProfile",
                "-ExecutionPolicy",
                "Bypass",
                "-WindowStyle",
                "Hidden",
                "-File",
                str(script),
            ],
            cwd=str(BASE_DIR),
            creationflags=CREATE_NO_WINDOW,
            close_fds=True,
        )
    except Exception:
        pass


def main() -> None:
    _prune_old_screenshots()
    port = int(CONFIG.get("port", 8765))
    host = str(CONFIG.get("host") or "0.0.0.0").strip() or "0.0.0.0"
    ips = get_local_ips()
    _audit("startup", ips=",".join(ips), host=host, port=port)
    print("=" * 56)
    print(f"Gatta Core PC Agent {VERSION} 已启动")
    print(f"本机局域网 IP : {', '.join(ips)}")
    print(f"监听地址      : {host}:{port}")
    if host not in ("127.0.0.1", "localhost"):
        print("提示：默认监听所有网卡，仅建议在可信局域网使用。")
    print(f"连接 Token    : {AUTH_TOKEN}")
    print(f"配置文件      : {CONFIG_FILE}")
    print("=" * 56, flush=True)
    class GattaHTTPServer(ThreadingHTTPServer):
        request_queue_size = 64
        daemon_threads = True
        # Windows 下 allow_reuse_address (SO_REUSEADDR) 会允许新进程与旧进程同时 bind 同一端口形成影子监听。
        allow_reuse_address = os.name != "nt"

        def server_bind(self) -> None:
            if os.name == "nt":
                so_exclusive = getattr(socket, "SO_EXCLUSIVEADDRUSE", -5)
                try:
                    self.socket.setsockopt(socket.SOL_SOCKET, so_exclusive, 1)
                except OSError:
                    pass
            super().server_bind()

    try:
        server = GattaHTTPServer((host, port), AgentHandler)
    except OSError as exc:
        print(
            f"错误：端口 {port} 已被其他进程占用（可能是旧版 PC Agent 仍在后台运行）。"
            f"请先结束占用端口 {port} 的旧进程后再启动。详情：{exc}",
            flush=True,
        )
        raise SystemExit(1) from exc
    _show_endpoint_window()
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        pass
    finally:
        server.server_close()


if __name__ == "__main__":
    main()
