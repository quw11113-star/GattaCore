"""
Gatta Core PC Agent · Windows 操作执行层 v1.06（标准库版）
支持：终端命令、目录列举、文件读写/精确编辑/搜索、Python 脚本、命令探测、窗口管理、剪贴板、音量与语音。
"""

from __future__ import annotations

import ast
import base64
import ctypes
import ctypes.wintypes as wintypes
import fnmatch
import json
import os
import re
import hashlib
import difflib
import shutil
import subprocess
import queue
import sys
import threading
import time
import uuid
from collections import OrderedDict
from pathlib import Path
from typing import Any

CREATE_NO_WINDOW = 0x08000000 if os.name == "nt" else 0


def terminate_process_tree(pid: int | None, timeout: float = 5.0) -> None:
    """终止目标进程及其子进程树（Windows 下使用 taskkill /F /T，避免留下孤儿进程）。"""
    if not pid or int(pid) <= 0:
        return
    if os.name == "nt":
        try:
            subprocess.run(
                ["taskkill", "/F", "/T", "/PID", str(int(pid))],
                stdin=subprocess.DEVNULL,
                stdout=subprocess.DEVNULL,
                stderr=subprocess.DEVNULL,
                timeout=timeout,
                creationflags=CREATE_NO_WINDOW,
            )
            return
        except Exception:
            pass
    try:
        os.kill(int(pid), 9)
    except Exception:
        pass


def smart_truncate_output(text: str, max_chars: int = 16000) -> tuple[str, bool]:
    """超长输出保留头 25% + 尾 75%，确保首条根因报错不被吞掉。"""
    if not text or len(text) <= max_chars:
        return text, False
    head = max(1, int(max_chars * 0.25))
    tail = max(1, max_chars - head)
    omitted = len(text) - head - tail
    marker = f"\n... [truncated {omitted} chars; head 25% + tail 75%] ...\n"
    return text[:head] + marker + text[-tail:], True


def compute_file_revision(path: str, raw_bytes: bytes | None = None) -> str:
    import hashlib
    st = os.stat(path)
    if raw_bytes is None:
        with open(path, "rb") as f:
            raw_bytes = f.read()
    digest = hashlib.sha256(raw_bytes).hexdigest()[:16]
    return f"{st.st_mtime_ns}:{st.st_size}:{digest}"


def detect_newline_style(raw_bytes: bytes) -> str:
    crlf = raw_bytes.count(b"\r\n")
    lf_only = raw_bytes.count(b"\n") - crlf
    return "\r\n" if crlf > lf_only else "\n"


def _default_cwd() -> str:
    """没指定 cwd 时用的默认工作目录：优先环境变量 GB_DEFAULT_CWD，其次用户主目录。"""
    override = os.environ.get("GB_DEFAULT_CWD", "").strip()
    if override and Path(override).exists():
        return override
    return os.path.expanduser("~")


def _run_powershell(script: str, timeout: int = 20, cwd: str | None = None) -> tuple[bool, int, str, str]:
    try:
        proc = subprocess.run(
            [
                "powershell",
                "-NoProfile",
                "-NonInteractive",
                "-ExecutionPolicy",
                "Bypass",
                "-Command",
                script,
            ],
            cwd=cwd,
            stdin=subprocess.DEVNULL,
            capture_output=True,
            text=True,
            encoding="utf-8",
            errors="replace",
            timeout=timeout,
            creationflags=CREATE_NO_WINDOW,
        )
        return proc.returncode == 0, proc.returncode, (proc.stdout or ""), (proc.stderr or "")
    except subprocess.TimeoutExpired as exc:
        out = exc.stdout.decode("utf-8", errors="replace") if isinstance(exc.stdout, bytes) else (exc.stdout or "")
        err = exc.stderr.decode("utf-8", errors="replace") if isinstance(exc.stderr, bytes) else (exc.stderr or "")
        return False, -1, out, f"timeout after {timeout}s: {err}"
    except Exception as exc:
        return False, -1, "", str(exc)



class _WarmPsSession:
    """常驻 PowerShell 进程：同一进程连续执行多条命令，省去每次启动开销。"""

    def __init__(self, shell_exe: str):
        self.shell_exe = shell_exe
        self.lock = threading.Lock()
        self.proc = None
        self.last_used = time.time()
        self.in_use = 0
        self._start()

    def _start(self):
        self.close()
        creationflags = getattr(subprocess, "CREATE_NO_WINDOW", 0)
        self.proc = subprocess.Popen(
            [self.shell_exe, "-NoLogo", "-NoProfile", "-NonInteractive", "-Command", "-"],
            stdin=subprocess.PIPE,
            stdout=subprocess.PIPE,
            stderr=subprocess.STDOUT,
            bufsize=0,
            creationflags=creationflags,
        )
        init_script = (
            "[Console]::InputEncoding = [System.Text.UTF8Encoding]::new($false); "
            "[Console]::OutputEncoding = [System.Text.UTF8Encoding]::new($false); "
            "$OutputEncoding = [System.Text.UTF8Encoding]::new($false); "
            "$ProgressPreference = 'SilentlyContinue'; "
            "$ConfirmPreference = 'None';\n"
        )
        try:
            self.proc.stdin.write(init_script.encode("utf-8"))
            self.proc.stdin.flush()
        except Exception:
            pass

    def is_alive(self) -> bool:
        return self.proc is not None and self.proc.poll() is None

    def close(self):
        proc = self.proc
        if proc is not None:
            if proc.poll() is None and getattr(proc, "pid", None):
                terminate_process_tree(proc.pid)
            try:
                if proc.poll() is None:
                    proc.kill()
            except Exception:
                pass
            try:
                proc.wait(timeout=2)
            except Exception:
                pass
            for stream in (getattr(proc, "stdin", None), getattr(proc, "stdout", None)):
                if stream is not None:
                    try:
                        stream.close()
                    except Exception:
                        pass
            self.proc = None

    def run(self, command: str, cwd: str | None = None, timeout_sec: float = 30.0):
        with self.lock:
            if not self.is_alive():
                self._start()
            self.last_used = time.time()
            sentinel = f"__GATTA_SENTINEL_{uuid.uuid4().hex}__"

            parts = []
            if cwd:
                safe_cwd = cwd.replace("'", "''")
                parts.append(f"Set-Location -LiteralPath '{safe_cwd}'")
            parts.append("$global:LASTEXITCODE = 0")
            parts.append(command)
            parts.append(
                "$_ec = if ($null -ne $LASTEXITCODE -and $LASTEXITCODE -ne 0) { $LASTEXITCODE } "
                "elseif (-not $?) { 1 } else { 0 }"
            )
            parts.append(f"Write-Output ('{sentinel}:' + $_ec)")
            payload = "\n".join(parts) + "\n"

            try:
                self.proc.stdin.write(payload.encode("utf-8"))
                self.proc.stdin.flush()
            except Exception:
                self._start()
                self.proc.stdin.write(payload.encode("utf-8"))
                self.proc.stdin.flush()

            output_lines: list[str] = []
            exit_code = 0
            exited_early = False
            done_event = threading.Event()
            error_holder: list[Exception] = []

            proc = self.proc

            def _reader():
                nonlocal exit_code, exited_early
                try:
                    prefix = f"{sentinel}:"
                    while True:
                        raw_line = proc.stdout.readline()
                        if not raw_line:
                            exited_early = True
                            done_event.set()
                            return
                        line = raw_line.decode("utf-8", errors="replace")
                        idx = line.find(prefix)
                        if idx >= 0:
                            if idx > 0:
                                output_lines.append(line[:idx])
                            tail = line[idx + len(prefix):].strip()
                            try:
                                exit_code = int(tail)
                            except ValueError:
                                exit_code = 1
                            done_event.set()
                            return
                        output_lines.append(line)
                except Exception as exc:
                    error_holder.append(exc)
                    done_event.set()

            t = threading.Thread(target=_reader, daemon=True)
            t.start()
            finished = done_event.wait(timeout=timeout_sec)

            if not finished:
                self.close()
                raise TimeoutError(f"PowerShell command timed out after {timeout_sec}s")
            if error_holder:
                self.close()
                raise error_holder[0]
            if exited_early:
                try:
                    rc = proc.wait(timeout=2)
                except Exception:
                    rc = proc.poll()
                exit_code = int(rc) if rc is not None else 1
                self.close()

            return exit_code, "".join(output_lines)


class WarmPowerShellPool:
    """温热 PowerShell 池：默认 2~4 个常驻进程 + 可选 session_id 粘性会话。"""

    def __init__(self, pool_size: int = 3):
        self.shell_exe = shutil.which("pwsh") or shutil.which("powershell") or "powershell.exe"
        self.pool_size = max(2, min(pool_size, 4))
        self._pool: queue.Queue = queue.Queue()
        self._sticky: OrderedDict[str, _WarmPsSession] = OrderedDict()
        self._sticky_lock = threading.Lock()
        for _ in range(self.pool_size):
            self._pool.put(_WarmPsSession(self.shell_exe))

    MAX_STICKY_SESSIONS = 8

    def _pop_idle_lru_locked(self, target_size: int) -> list[_WarmPsSession]:
        """按真 LRU 弹出空闲的旧粘性会话，永不中断正在执行的会话。"""
        evicted: list[_WarmPsSession] = []
        while len(self._sticky) > target_size:
            victim_id = next((sid for sid, s in self._sticky.items() if s.in_use == 0), None)
            if victim_id is None:
                break
            evicted.append(self._sticky.pop(victim_id))
        return evicted

    def acquire(self, session_id: str | None = None) -> _WarmPsSession:
        if not session_id:
            return self._pool.get()
        evicted: list[_WarmPsSession] = []
        with self._sticky_lock:
            sess = self._sticky.get(session_id)
            if sess is not None:
                self._sticky.move_to_end(session_id)
                sess.in_use += 1
                return sess
            sess = _WarmPsSession(self.shell_exe)
            sess.in_use = 1
            evicted = self._pop_idle_lru_locked(self.MAX_STICKY_SESSIONS - 1)
            self._sticky[session_id] = sess
        for old in evicted:
            old.close()
        return sess

    def release(self, sess: _WarmPsSession, session_id: str | None = None) -> None:
        if not session_id:
            self._pool.put(sess)
            return
        evicted: list[_WarmPsSession] = []
        with self._sticky_lock:
            sess.in_use = max(0, sess.in_use - 1)
            sess.last_used = time.time()
            if session_id in self._sticky:
                self._sticky.move_to_end(session_id)
            evicted = self._pop_idle_lru_locked(self.MAX_STICKY_SESSIONS)
        for old in evicted:
            old.close()

    def execute(
        self,
        command: str,
        cwd: str | None = None,
        timeout_sec: float = 30.0,
        session_id: str | None = None,
        max_chars: int = 16000,
    ) -> dict[str, Any]:
        sess = self.acquire(session_id)
        try:
            code, out = sess.run(command, cwd=cwd, timeout_sec=timeout_sec)
        finally:
            self.release(sess, session_id)
        truncated_out, was_truncated = smart_truncate_output(out, max_chars=max_chars)
        return {
            "ok": code == 0,
            "exit_code": code,
            "output": truncated_out,
            "truncated": was_truncated,
            "session_id": session_id,
        }


_WARM_PS_POOL: WarmPowerShellPool | None = None
_WARM_PS_INIT_LOCK = threading.Lock()


def get_warm_ps_pool() -> WarmPowerShellPool:
    global _WARM_PS_POOL
    with _WARM_PS_INIT_LOCK:
        if _WARM_PS_POOL is None:
            _WARM_PS_POOL = WarmPowerShellPool(pool_size=3)
        return _WARM_PS_POOL


def act_exec(
    cmd: str,
    cwd: str | None = None,
    timeout: int = 60,
    shell: str = "powershell",
    session_id: str | None = None,
) -> dict[str, Any]:
    if not cmd or not cmd.strip():
        return {"ok": False, "error": "empty cmd"}
    work_dir = cwd if (cwd and Path(cwd).exists()) else _default_cwd()
    safe_timeout = max(5, min(int(timeout or 60), 300))
    use_cmd = (shell or "powershell").strip().lower() == "cmd"
    if not use_cmd:
        # Windows 上优先走温热 PowerShell 池：仅获取/初始化会话失败时回退一次性进程，
        # 命令一旦派发给常驻会话就绝不静默重跑，避免非幂等命令被执行两遍。
        if os.name == "nt":
            sid = session_id or None
            pool = None
            sess = None
            try:
                pool = get_warm_ps_pool()
                sess = pool.acquire(sid)
            except Exception:
                pool = None
                sess = None
            if pool is not None and sess is not None:
                try:
                    code, out = sess.run(cmd, cwd=work_dir, timeout_sec=float(safe_timeout))
                    out_t, truncated = smart_truncate_output(out, max_chars=16000)
                    return {
                        "ok": code == 0,
                        "returncode": int(code),
                        "shell": "powershell",
                        "cwd": work_dir,
                        "stdout": out_t,
                        "stderr": "",
                        "truncated": truncated,
                    }
                except TimeoutError as exc:
                    return {
                        "ok": False,
                        "error": f"timeout after {safe_timeout}s (use exec_bg + bg_wait for long tasks): {exc}",
                        "shell": "powershell",
                        "cwd": work_dir,
                        "stdout": "",
                        "stderr": "",
                    }
                except Exception as exc:
                    return {
                        "ok": False,
                        "returncode": -1,
                        "error": str(exc),
                        "shell": "powershell",
                        "cwd": work_dir,
                        "stdout": "",
                        "stderr": "",
                    }
                finally:
                    pool.release(sess, sid)
        ok, code, out, err = _run_powershell(cmd, timeout=safe_timeout, cwd=work_dir)
        out_t, t1 = smart_truncate_output(out, 16000)
        err_t, t2 = smart_truncate_output(err, 8000)
        return {
            "ok": ok,
            "returncode": code,
            "shell": "powershell",
            "cwd": work_dir,
            "stdout": out_t,
            "stderr": err_t,
            "truncated": t1 or t2,
        }
    try:
        # cmd.exe /c 会剥掉命令首尾引号，配合 list 形式的二次加引号会把含空格
        # 的路径吃掉（报“文件名、目录名或卷标语法不正确”）。这里改成字符串直传。
        proc = subprocess.run(
            cmd,
            shell=True,
            cwd=work_dir,
            stdin=subprocess.DEVNULL,
            capture_output=True,
            text=True,
            encoding="utf-8",
            errors="replace",
            timeout=safe_timeout,
            creationflags=CREATE_NO_WINDOW,
        )
        out_t, t1 = smart_truncate_output(proc.stdout or "", 16000)
        err_t, t2 = smart_truncate_output(proc.stderr or "", 8000)
        return {
            "ok": proc.returncode == 0,
            "returncode": proc.returncode,
            "shell": "cmd",
            "cwd": work_dir,
            "stdout": out_t,
            "stderr": err_t,
            "truncated": t1 or t2,
        }
    except subprocess.TimeoutExpired as exc:
        out = exc.stdout.decode("utf-8", errors="replace") if isinstance(exc.stdout, bytes) else (exc.stdout or "")
        err = exc.stderr.decode("utf-8", errors="replace") if isinstance(exc.stderr, bytes) else (exc.stderr or "")
        out_t, _ = smart_truncate_output(out, 8000)
        err_t, _ = smart_truncate_output(err, 4000)
        return {
            "ok": False,
            "error": f"timeout after {safe_timeout}s (use exec_bg + bg_wait for long tasks)",
            "stdout": out_t,
            "stderr": err_t,
        }
    except Exception as exc:
        return {"ok": False, "error": str(exc)}


def act_ls(path: str = ".", pattern: str = "*", limit: int = 100) -> dict[str, Any]:
    p = Path(os.path.expanduser(path or "."))
    if not p.exists():
        return {"ok": False, "error": f"path not found: {path}"}
    if not p.is_dir():
        return {"ok": False, "error": f"not a directory: {path}"}
    try:
        max_items = max(1, min(int(limit or 100), 500))
        entries = []
        for item in sorted(p.iterdir(), key=lambda x: (not x.is_dir(), x.name.lower())):
            if pattern and pattern != "*" and not fnmatch.fnmatch(item.name, pattern):
                continue
            try:
                size = item.stat().st_size if item.is_file() else 0
            except Exception:
                size = 0
            entries.append({"name": item.name, "dir": item.is_dir(), "size": size})
            if len(entries) >= max_items:
                break
        return {"ok": True, "path": str(p.resolve()), "count": len(entries), "entries": entries}
    except Exception as exc:
        return {"ok": False, "error": str(exc)}


def _glob_to_regex(pattern: str) -> re.Pattern[str]:
    """将 glob 模式（支持 **、**/、*、?）编译为匹配 POSIX 相对路径的正则。"""
    norm = (pattern or "**/*").strip().replace("\\", "/")
    if norm.startswith("./"):
        norm = norm[2:]
    if not norm or norm == "*" or norm == "**/*":
        return re.compile(r".*", re.IGNORECASE if os.name == "nt" else 0)
    prefix = "" if "/" in norm else r"(?:^|.*/)"
    parts: list[str] = []
    i = 0
    n = len(norm)
    while i < n:
        ch = norm[i]
        if ch == "*":
            if i + 1 < n and norm[i + 1] == "*":
                if i + 2 < n and norm[i + 2] == "/":
                    parts.append(r"(?:.*/)?")
                    i += 3
                else:
                    parts.append(r".*")
                    i += 2
            else:
                parts.append(r"[^/]*")
                i += 1
        elif ch == "?":
            parts.append(r"[^/]")
            i += 1
        else:
            parts.append(re.escape(ch))
            i += 1
    flags = re.IGNORECASE if os.name == "nt" else 0
    return re.compile(r"^" + prefix + "".join(parts) + r"$", flags)


def _load_gitignore_rules(root: Path) -> list[tuple[bool, bool, bool, re.Pattern[str]]]:
    """读取 root/.gitignore 生成轻量规则列表：(negated, dir_only, anchored, regex)。"""
    gi = root / ".gitignore"
    if not gi.is_file():
        return []
    rules: list[tuple[bool, bool, bool, re.Pattern[str]]] = []
    flags = re.IGNORECASE if os.name == "nt" else 0
    try:
        lines = gi.read_text(encoding="utf-8", errors="ignore").splitlines()
    except Exception:
        return []
    for raw in lines:
        line = raw.strip()
        if not line or line.startswith("#"):
            continue
        negated = line.startswith("!")
        if negated:
            line = line[1:].strip()
        if not line:
            continue
        dir_only = line.endswith("/")
        if dir_only:
            line = line.rstrip("/")
        anchored = line.startswith("/")
        if anchored:
            line = line.lstrip("/")
        if not line:
            continue
        body_parts: list[str] = []
        i = 0
        while i < len(line):
            ch = line[i]
            if ch == "*":
                if i + 1 < len(line) and line[i + 1] == "*":
                    if i + 2 < len(line) and line[i + 2] == "/":
                        body_parts.append(r"(?:.*/)?")
                        i += 3
                    else:
                        body_parts.append(r".*")
                        i += 2
                else:
                    body_parts.append(r"[^/]*")
                    i += 1
            elif ch == "?":
                body_parts.append(r"[^/]")
                i += 1
            else:
                body_parts.append(re.escape(ch))
                i += 1
        body = "".join(body_parts)
        prefix = r"^" if (anchored or "/" in line) else r"(?:^|.*/)"
        suffix = r"(?:/.*)?$"
        try:
            rx = re.compile(prefix + body + suffix, flags)
            rules.append((negated, dir_only, anchored, rx))
        except re.error:
            continue
    return rules


def _is_gitignored(
    rel_posix: str,
    is_dir: bool,
    rules: list[tuple[bool, bool, bool, re.Pattern[str]]],
) -> bool:
    if not rules:
        return False
    norm = rel_posix.replace("\\", "/").lstrip("/")
    if not norm:
        return False
    ignored = False
    for negated, dir_only, _anchored, rx in rules:
        if dir_only and not is_dir and "/" not in norm:
            # 文件本身不匹配目录尾 / 规则
            continue
        if rx.search(norm):
            if dir_only and not is_dir:
                # 只有祖先目录命中时才忽略该文件
                parts = norm.split("/")[:-1]
                cur = ""
                dir_hit = False
                for part in parts:
                    cur = f"{cur}/{part}" if cur else part
                    if rx.search(cur):
                        dir_hit = True
                        break
                if not dir_hit:
                    continue
            ignored = not negated
    return ignored


_FILE_TYPE_EXTS: dict[str, tuple[str, ...]] = {
    "py": (".py", ".pyi"),
    "kt": (".kt", ".kts"),
    "kotlin": (".kt", ".kts"),
    "java": (".java",),
    "ts": (".ts", ".tsx", ".mts", ".cts"),
    "tsx": (".tsx",),
    "js": (".js", ".jsx", ".mjs", ".cjs"),
    "jsx": (".jsx",),
    "json": (".json",),
    "md": (".md", ".markdown"),
    "rs": (".rs",),
    "rust": (".rs",),
    "go": (".go",),
    "c": (".c", ".h"),
    "cpp": (".cpp", ".cc", ".cxx", ".hpp", ".hh", ".h"),
    "h": (".h", ".hpp"),
    "xml": (".xml",),
    "gradle": (".gradle", ".kts"),
    "kts": (".kts",),
    "ps1": (".ps1", ".psm1"),
    "sh": (".sh", ".bash", ".zsh"),
    "yaml": (".yaml", ".yml"),
    "yml": (".yml", ".yaml"),
    "toml": (".toml",),
}

STREAM_READ_THRESHOLD = 2 * 1024 * 1024
GLOB_MAX_SCAN_FILES = 50000


def _read_text_streamed(
    p: Path,
    st: os.stat_result,
    start_line: int,
    max_lines: int,
    max_chars: int,
) -> dict[str, Any]:
    """大文件（>2MB）流式读取：单遍计算 sha256 revision、换行符与目标行段。"""
    end_target = start_line + max_lines - 1
    hasher = hashlib.sha256()
    crlf_count = 0
    lf_total = 0
    prev_cr = False
    line_no = 1
    carry = b""
    collected: list[str] = []
    saw_any = False

    with open(p, "rb") as f:
        while True:
            chunk = f.read(65536)
            if not chunk:
                break
            saw_any = True
            hasher.update(chunk)
            # 精确统计跨块 CRLF
            lf_total += chunk.count(b"\n")
            crlf_count += chunk.count(b"\r\n")
            if prev_cr and chunk.startswith(b"\n"):
                crlf_count += 1
            prev_cr = chunk.endswith(b"\r")

            data = carry + chunk
            parts = data.split(b"\n")
            carry = parts.pop()
            for raw_line in parts:
                if start_line <= line_no <= end_target:
                    decoded = raw_line.rstrip(b"\r").decode("utf-8", errors="replace")
                    collected.append(f"{line_no}| {decoded}")
                line_no += 1

    if not saw_any:
        total = 0
    elif carry:
        if start_line <= line_no <= end_target:
            decoded = carry.rstrip(b"\r").decode("utf-8", errors="replace")
            collected.append(f"{line_no}| {decoded}")
        total = line_no
    else:
        total = line_no - 1

    lf_only = lf_total - crlf_count
    nl_label = "CRLF" if crlf_count > lf_only else "LF"
    revision = f"{st.st_mtime_ns}:{st.st_size}:{hasher.hexdigest()[:16]}"
    e_line = min(total, end_target) if (total and start_line <= total) else max(0, start_line - 1)
    content, truncated = smart_truncate_output("\n".join(collected), max_chars=max_chars)
    return {
        "ok": True,
        "path": str(p.resolve()),
        "revision": revision,
        "newline": nl_label,
        "start_line": start_line,
        "end_line": e_line if collected else max(0, start_line - 1),
        "total_lines": total,
        "lines": total,
        "size": st.st_size,
        "truncated": truncated or e_line < total,
        "content": content,
    }


def act_read_text(
    path: str,
    max_chars: int = 32000,
    start_line: int | None = None,
    max_lines: int | None = None,
) -> dict[str, Any]:
    p = Path(os.path.expanduser(path))
    if not p.exists() or not p.is_file():
        return {"ok": False, "error": f"file not found: {path}"}
    try:
        s_line = max(1, int(start_line or 1))
        n = max(1, min(int(max_lines or 200), 2000))
        st = os.stat(p)
        if st.st_size > STREAM_READ_THRESHOLD:
            return _read_text_streamed(p, st, s_line, n, int(max_chars or 32000))
        with open(p, "rb") as f:
            raw = f.read()
        revision = compute_file_revision(str(p), raw)
        newline_style = detect_newline_style(raw)
        text = raw.decode("utf-8", errors="replace").replace("\r\n", "\n")
        all_lines = text.splitlines()
        total = len(all_lines)
        e_line = min(total, s_line + n - 1)
        numbered = [f"{idx}| {all_lines[idx - 1]}" for idx in range(s_line, e_line + 1)] if total and s_line <= total else []
        content, truncated = smart_truncate_output("\n".join(numbered), max_chars=max_chars)
        return {
            "ok": True,
            "path": str(p.resolve()),
            "revision": revision,
            "newline": "CRLF" if newline_style == "\r\n" else "LF",
            "start_line": s_line,
            "end_line": e_line if numbered else max(0, s_line - 1),
            "total_lines": total,
            "lines": total,
            "size": len(raw),
            "truncated": truncated or e_line < total,
            "content": content,
        }
    except Exception as exc:
        return {"ok": False, "error": str(exc)}


def act_read_many(
    items: list[dict[str, Any]],
    max_total_chars: int = 48000,
    path_guard: Any = None,
) -> dict[str, Any]:
    """单次批量读取多个文件片段，共享总字符预算以控制返回体积与往返次数。"""
    if not isinstance(items, list) or not items:
        return {"ok": False, "error": "items must be a non-empty list"}
    if len(items) > 20:
        return {"ok": False, "error": "too many items (max 20)"}
    budget = max(1000, min(int(max_total_chars or 48000), 120000))
    remaining = budget
    results: list[dict[str, Any]] = []
    exhausted = False
    for entry in items:
        if not isinstance(entry, dict):
            results.append({"ok": False, "error": "invalid item entry"})
            continue
        item_path = str(entry.get("path") or "").strip()
        if not item_path:
            results.append({"ok": False, "error": "missing path"})
            continue
        if path_guard is not None:
            guard = path_guard(item_path, write=False)
            if guard:
                results.append({"ok": False, "path": item_path, "error": guard})
                continue
        if remaining <= 0:
            exhausted = True
            break
        item_max_chars = int(entry.get("max_chars") or 16000)
        effective_max = min(max(1, item_max_chars), remaining)
        res = act_read_text(
            path=item_path,
            max_chars=effective_max,
            start_line=entry.get("start_line"),
            max_lines=entry.get("max_lines"),
        )
        results.append(res)
        if res.get("ok"):
            remaining -= len(str(res.get("content") or ""))
    return {
        "ok": True,
        "count": len(results),
        "budget_exhausted": exhausted,
        "results": results,
    }


def act_write_text(
    path: str,
    text: str = "",
    text_b64: str = "",
    append: bool = False,
    crlf: bool = False,
) -> dict[str, Any]:
    p = Path(os.path.expanduser(path))
    try:
        p.parent.mkdir(parents=True, exist_ok=True)
        if text_b64:
            content = base64.b64decode(text_b64).decode("utf-8", errors="replace")
        else:
            content = text
        mode = "a" if append else "w"
        nl = "\r\n" if crlf else "\n"
        with open(p, mode, encoding="utf-8", newline=nl) as f:
            f.write(content)
        return {"ok": True, "path": str(p.resolve()), "bytes_written": len(content.encode("utf-8")), "append": append}
    except Exception as exc:
        return {"ok": False, "error": str(exc)}


def _find_closest_line_hint(text: str, needle: str) -> dict[str, Any] | None:
    """old_text 未命中时，使用 SequenceMatcher 查找最接近的行窗口提示。"""
    src_lines = text.splitlines()
    ndl_lines = needle.splitlines()
    if not src_lines or not ndl_lines:
        return None
    win = len(ndl_lines)
    if win > len(src_lines):
        return None
    needle_join = "\n".join(line.strip() for line in ndl_lines)
    if not needle_join:
        return None
    best_ratio = 0.0
    best_idx = -1
    # 限制扫描窗口数，避免超大文件耗时
    step = 1 if (len(src_lines) - win + 1) <= 2000 else max(1, (len(src_lines) - win + 1) // 2000)
    for i in range(0, len(src_lines) - win + 1, step):
        cand_join = "\n".join(line.strip() for line in src_lines[i : i + win])
        ratio = difflib.SequenceMatcher(None, needle_join, cand_join).ratio()
        if ratio > best_ratio:
            best_ratio = ratio
            best_idx = i
    if best_ratio < 0.45 or best_idx < 0:
        return None
    preview = "\n".join(src_lines[best_idx : best_idx + min(win, 3)])[:200]
    return {"closest_line": best_idx + 1, "similarity": round(best_ratio, 2), "preview": preview}


def act_edit_text(
    path: str,
    old_text: str = "",
    new_text: str = "",
    replace_all: bool = False,
    expected_revision: str | None = None,
    edits: list[dict[str, Any]] | None = None,
) -> dict[str, Any]:
    ops: list[tuple[str, str, bool]] = []
    if edits is not None:
        if not isinstance(edits, list) or not edits:
            return {"ok": False, "error": "edits must be a non-empty list"}
        for idx, item in enumerate(edits):
            if not isinstance(item, dict):
                return {"ok": False, "error": f"invalid edit entry at index {idx}", "failed_edit_index": idx}
            o = str(item.get("old_text") or "")
            n = str(item.get("new_text") or "")
            ra = bool(item.get("replace_all", False))
            if not o:
                return {"ok": False, "error": f"old_text cannot be empty at edit index {idx}", "failed_edit_index": idx}
            ops.append((o, n, ra))
    else:
        if not old_text:
            return {"ok": False, "error": "old_text cannot be empty"}
        ops.append((old_text, new_text, bool(replace_all)))

    p = Path(os.path.expanduser(path))
    if not p.exists() or not p.is_file():
        return {"ok": False, "error": f"file not found: {path}"}
    try:
        with open(p, "rb") as f:
            raw = f.read()
        current_rev = compute_file_revision(str(p), raw)
        if expected_revision and expected_revision != current_rev:
            return {
                "ok": False,
                "error": "revision mismatch (file was modified externally)",
                "expected_revision": expected_revision,
                "current_revision": current_rev,
            }
        nl = detect_newline_style(raw)
        original = raw.decode("utf-8", errors="replace").replace("\r\n", "\n")
        working = original
        total_replacements = 0
        for idx, (o_raw, n_raw, ra) in enumerate(ops):
            old_norm = o_raw.replace("\r\n", "\n")
            new_norm = n_raw.replace("\r\n", "\n")
            count = working.count(old_norm)
            if count == 0:
                err_payload: dict[str, Any] = {
                    "ok": False,
                    "error": f"old_text not found in file (edit index {idx})",
                    "failed_edit_index": idx,
                }
                hint = _find_closest_line_hint(working, old_norm)
                if hint:
                    err_payload["closest_line"] = hint["closest_line"]
                    err_payload["hint_preview"] = hint["preview"]
                    err_payload["error"] += f"; closest match near line {hint['closest_line']}"
                return err_payload
            if not ra and count > 1:
                return {
                    "ok": False,
                    "error": f"old_text matched {count} places (edit index {idx}); pass replace_all=true or provide more context",
                    "failed_edit_index": idx,
                }
            working = working.replace(old_norm, new_norm) if ra else working.replace(old_norm, new_norm, 1)
            total_replacements += count if ra else 1

        updated_bytes = working.replace("\n", nl).encode("utf-8")
        with open(p, "wb") as f:
            f.write(updated_bytes)
        diff_text = ""
        try:
            diff_lines = list(difflib.unified_diff(
                original.splitlines(keepends=True), working.splitlines(keepends=True),
                fromfile=f"a/{p.name}", tofile=f"b/{p.name}", n=2))
            diff_text, _ = smart_truncate_output("".join(diff_lines), max_chars=8000)
        except Exception:
            pass
        return {
            "ok": True,
            "path": str(p.resolve()),
            "previous_revision": current_rev,
            "revision": compute_file_revision(str(p), updated_bytes),
            "newline": "CRLF" if nl == "\r\n" else "LF",
            "replacements": total_replacements,
            "edits_applied": len(ops),
            "diff": diff_text,
        }
    except Exception as exc:
        return {"ok": False, "error": str(exc)}


_HUNK_HEADER_RE = re.compile(r"^@@ -(\d+)(?:,(\d+))? \+(\d+)(?:,(\d+))? @@")
_FUZZ_WINDOW = 50


def _resolve_patch_target(root_path: Path, rel: str, path_guard: Any) -> tuple[Path | None, str | None]:
    """解析并校验补丁目标路径，禁止相对路径通过 .. 逃逸出 root，并执行 path_guard。"""
    raw_rel = (rel or "").strip()
    if not raw_rel:
        return None, "empty patch target path"
    root_resolved = root_path.resolve()
    cand = Path(os.path.expanduser(raw_rel))
    if cand.is_absolute():
        full = cand.resolve()
    else:
        full = (root_resolved / raw_rel).resolve()
        try:
            is_inside = full.is_relative_to(root_resolved)
        except Exception:
            is_inside = False
        if not is_inside:
            return None, f"path escapes root: {raw_rel}"
    if path_guard is not None:
        guard = path_guard(str(full), write=True)
        if guard:
            return None, guard
    return full, None


def _match_block_at(result: list[str], start: int, expected: list[str], rstrip_only: bool = False, strip_both: bool = False) -> bool:
    if start < 0 or start + len(expected) > len(result):
        return False
    for j, exp in enumerate(expected):
        got = result[start + j]
        if strip_both:
            if got.strip() != exp.strip():
                return False
        elif rstrip_only:
            if got.rstrip() != exp.rstrip():
                return False
        else:
            if got != exp:
                return False
    return True


def _locate_block(
    result: list[str],
    expected: list[str],
    preferred_idx: int,
    max_window: int = _FUZZ_WINDOW,
    allow_strip_both: bool = False,
) -> int:
    """在 preferred_idx 精确位置或附近窗口唯一匹配 expected 行块，返回起始下标，失败抛 ValueError。"""
    if not expected:
        return max(0, min(preferred_idx, len(result)))
    if _match_block_at(result, preferred_idx, expected):
        return preferred_idx
    # 生成由近及远的偏移序列
    lo = max(0, preferred_idx - max_window)
    hi = min(max(0, len(result) - len(expected)), preferred_idx + max_window)
    candidates_range = list(range(lo, hi + 1))

    # 1. 精确行匹配（唯一）
    hits = [i for i in candidates_range if _match_block_at(result, i, expected, rstrip_only=False)]
    if len(hits) == 1:
        return hits[0]
    if len(hits) > 1:
        raise ValueError(f"ambiguous context match near line {preferred_idx + 1} ({len(hits)} matches)")

    # 2. 忽略行尾空白匹配（唯一）
    hits = [i for i in candidates_range if _match_block_at(result, i, expected, rstrip_only=True)]
    if len(hits) == 1:
        return hits[0]
    if len(hits) > 1:
        raise ValueError(f"ambiguous rstrip context match near line {preferred_idx + 1} ({len(hits)} matches)")

    # 3. 可选：忽略首尾空白匹配（唯一）
    if allow_strip_both:
        hits = [i for i in candidates_range if _match_block_at(result, i, expected, strip_both=True)]
        if len(hits) == 1:
            return hits[0]
        if len(hits) > 1:
            raise ValueError(f"ambiguous trimmed context match near line {preferred_idx + 1} ({len(hits)} matches)")

    raise ValueError(f"context mismatch near line {preferred_idx + 1}")


def _apply_hunks_to_lines(orig_lines: list[str], hunks: list[list[str]]) -> tuple[list[str], int, int]:
    result = list(orig_lines)
    offset = 0
    added_total = 0
    removed_total = 0
    for hunk in hunks:
        m = _HUNK_HEADER_RE.match(hunk[0])
        if not m:
            raise ValueError(f"invalid hunk header: {hunk[0]}")
        old_start = int(m.group(1))
        idx = max(0, old_start - 1 + offset)
        expected_lines: list[str] = []
        raw_ops: list[tuple[str, str]] = []
        for raw_line in hunk[1:]:
            if not raw_line:
                continue
            tag, content = raw_line[0], raw_line[1:]
            if tag == " ":
                expected_lines.append(content)
                raw_ops.append((" ", content))
            elif tag == "-":
                expected_lines.append(content)
                raw_ops.append(("-", content))
                removed_total += 1
            elif tag == "+":
                raw_ops.append(("+", content))
                added_total += 1
            elif tag == "\\":
                continue

        matched_start = _locate_block(result, expected_lines, idx, max_window=_FUZZ_WINDOW, allow_strip_both=False)
        new_block: list[str] = []
        scan = matched_start
        for tag, content in raw_ops:
            if tag == " ":
                new_block.append(result[scan])
                scan += 1
            elif tag == "-":
                scan += 1
            elif tag == "+":
                new_block.append(content)
        result[matched_start:scan] = new_block
        offset += len(new_block) - (scan - matched_start)
        if matched_start != idx:
            offset += (matched_start - idx)
    return result, added_total, removed_total


def _apply_codex_hunks_to_lines(
    orig_lines: list[str],
    hunks: list[tuple[str, list[str], bool]],
) -> tuple[list[str], int, int]:
    """将 Codex 无行号补丁 hunk 列表应用到行列表上。每项为 (anchor, lines, is_eof)。"""
    result = list(orig_lines)
    cursor = 0
    added_total = 0
    removed_total = 0
    for anchor, body, is_eof in hunks:
        expected: list[str] = []
        ops: list[tuple[str, str]] = []
        for raw_line in body:
            if raw_line == "":
                # 空行视作空上下文行
                expected.append("")
                ops.append((" ", ""))
                continue
            tag, content = raw_line[0], raw_line[1:]
            if tag == " ":
                expected.append(content)
                ops.append((" ", content))
            elif tag == "-":
                expected.append(content)
                ops.append(("-", content))
                removed_total += 1
            elif tag == "+":
                ops.append(("+", content))
                added_total += 1
            else:
                expected.append(raw_line)
                ops.append((" ", raw_line))

        search_start = cursor
        if anchor:
            anchor_found = -1
            for i in range(cursor, len(result)):
                if result[i].strip() == anchor.strip():
                    anchor_found = i + 1
                    break
            if anchor_found >= 0:
                search_start = anchor_found

        if not expected:
            matched_start = len(result) if is_eof else search_start
        elif is_eof and len(result) >= len(expected):
            tail_start = len(result) - len(expected)
            if _match_block_at(result, tail_start, expected, rstrip_only=True):
                matched_start = tail_start
            else:
                matched_start = _locate_block(
                    result, expected, tail_start, max_window=max(len(result), _FUZZ_WINDOW), allow_strip_both=True
                )
        else:
            # 在 search_start..len(result) 内全范围查找（先精确、再 rstrip、再 strip），优先靠后的首个唯一/最近匹配
            span = max(len(result), _FUZZ_WINDOW)
            full_candidates = list(range(search_start, max(search_start, len(result) - len(expected) + 1)))
            if not full_candidates and cursor > 0:
                full_candidates = list(range(0, max(0, len(result) - len(expected) + 1)))
            exact_hits = [i for i in full_candidates if _match_block_at(result, i, expected, rstrip_only=False)]
            if len(exact_hits) == 1:
                matched_start = exact_hits[0]
            elif len(exact_hits) > 1:
                raise ValueError(f"ambiguous hunk match ({len(exact_hits)} exact matches)")
            else:
                rs_hits = [i for i in full_candidates if _match_block_at(result, i, expected, rstrip_only=True)]
                if len(rs_hits) == 1:
                    matched_start = rs_hits[0]
                elif len(rs_hits) > 1:
                    raise ValueError(f"ambiguous hunk match ({len(rs_hits)} rstrip matches)")
                else:
                    matched_start = _locate_block(result, expected, search_start, max_window=span, allow_strip_both=True)

        new_block: list[str] = []
        scan = matched_start
        for tag, content in ops:
            if tag == " ":
                new_block.append(result[scan])
                scan += 1
            elif tag == "-":
                scan += 1
            elif tag == "+":
                new_block.append(content)
        result[matched_start:scan] = new_block
        cursor = matched_start + len(new_block)
    return result, added_total, removed_total


def _parse_codex_patch(lines: list[str]) -> list[dict[str, Any]]:
    ops: list[dict[str, Any]] = []
    i = 0
    started = False
    while i < len(lines):
        line = lines[i]
        if line == "*** Begin Patch":
            started = True
            i += 1
            continue
        if not started:
            i += 1
            continue
        if line == "*** End Patch":
            break
        if line.startswith("*** Add File: "):
            path = line[len("*** Add File: ") :].strip()
            i += 1
            add_lines: list[str] = []
            while i < len(lines) and not lines[i].startswith("*** "):
                if lines[i].startswith("+"):
                    add_lines.append(lines[i][1:])
                elif lines[i] == "":
                    add_lines.append("")
                else:
                    raise ValueError(f"invalid add line in {path}: {lines[i]}")
                i += 1
            ops.append({"action": "add", "path": path, "lines": add_lines})
        elif line.startswith("*** Delete File: "):
            path = line[len("*** Delete File: ") :].strip()
            ops.append({"action": "delete", "path": path})
            i += 1
        elif line.startswith("*** Update File: "):
            path = line[len("*** Update File: ") :].strip()
            move_to: str | None = None
            i += 1
            if i < len(lines) and lines[i].startswith("*** Move to: "):
                move_to = lines[i][len("*** Move to: ") :].strip()
                i += 1
            hunks: list[tuple[str, list[str], bool]] = []
            cur_anchor = ""
            cur_body: list[str] | None = None
            cur_eof = False
            while i < len(lines):
                cur = lines[i]
                if cur.startswith("*** End of File"):
                    cur_eof = True
                    i += 1
                    continue
                if cur.startswith("*** "):
                    break
                if cur == "@@" or cur.startswith("@@ "):
                    if cur_body is not None:
                        hunks.append((cur_anchor, cur_body, cur_eof))
                    cur_anchor = cur[3:].strip() if cur.startswith("@@ ") else ""
                    cur_body = []
                    cur_eof = False
                    i += 1
                    continue
                if cur_body is None:
                    cur_body = []
                cur_body.append(cur)
                i += 1
            if cur_body is not None:
                hunks.append((cur_anchor, cur_body, cur_eof))
            ops.append({"action": "update", "path": path, "move_to": move_to, "hunks": hunks})
        else:
            i += 1
    return ops


def _strip_diff_prefix(raw: str) -> str:
    target = raw.strip().split("\t")[0]
    if target == "/dev/null":
        return "/dev/null"
    if target.startswith("a/") or target.startswith("b/"):
        return target[2:]
    return target


def _parse_unified_patch(lines: list[str]) -> list[dict[str, Any]]:
    """将标准 Unified Diff 解析为与 Codex Patch 统一的操作列表。"""
    ops: list[dict[str, Any]] = []
    i = 0
    while i < len(lines):
        if lines[i].startswith("--- ") and i + 1 < len(lines) and lines[i + 1].startswith("+++ "):
            old_rel = _strip_diff_prefix(lines[i][4:])
            new_rel = _strip_diff_prefix(lines[i + 1][4:])
            i += 2
            hunks: list[list[str]] = []
            while i < len(lines) and not (
                lines[i].startswith("--- ") and i + 1 < len(lines) and lines[i + 1].startswith("+++ ")
            ):
                if lines[i].startswith("@@ "):
                    h = [lines[i]]
                    i += 1
                    while (
                        i < len(lines)
                        and not lines[i].startswith("@@ ")
                        and not (
                            lines[i].startswith("--- ") and i + 1 < len(lines) and lines[i + 1].startswith("+++ ")
                        )
                    ):
                        h.append(lines[i])
                        i += 1
                    hunks.append(h)
                else:
                    i += 1
            if old_rel == "/dev/null" and new_rel != "/dev/null":
                add_lines = [raw[1:] for h in hunks for raw in h[1:] if raw.startswith("+")]
                ops.append({"action": "add", "path": new_rel, "lines": add_lines})
            elif new_rel == "/dev/null" and old_rel != "/dev/null":
                ops.append({"action": "delete", "path": old_rel, "hunks": hunks})
            else:
                ops.append({
                    "action": "update",
                    "path": old_rel,
                    "move_to": new_rel if new_rel != old_rel else None,
                    "hunks": hunks,
                })
        else:
            i += 1
    return ops


def _stage_patch_ops(
    ops: list[dict[str, Any]],
    patch_format: str,
    root_path: Path,
    expected_revisions: dict[str, str],
    path_guard: Any,
) -> tuple[list[tuple[str, Path, Path, bytes | None, str, str | None, int, int]], dict[Path, bytes | None]] | dict[str, Any]:
    """统一内存预演阶段：校验路径与 revision、叠加同补丁内连续变更，并记录原始磁盘快照。"""
    staged: list[tuple[str, Path, Path, bytes | None, str, str | None, int, int]] = []
    virtual: dict[Path, bytes | None] = {}
    backups: dict[Path, bytes | None] = {}
    checked_revs: set[Path] = set()

    def backup(p: Path) -> bytes | None:
        if p not in backups:
            backups[p] = p.read_bytes() if p.is_file() else None
        return backups[p]

    def exists_now(p: Path) -> bool:
        return (virtual[p] is not None) if p in virtual else p.exists()

    def read_now(p: Path) -> bytes | None:
        if p in virtual:
            return virtual[p]
        return backup(p) if p.is_file() else None

    def check_rev(p: Path, raw: bytes, keys: tuple[str, ...]) -> dict[str, Any] | None:
        if p in checked_revs:
            return None
        checked_revs.add(p)
        exp = next((expected_revisions[k] for k in keys if k and expected_revisions.get(k)), None)
        if not exp:
            return None
        cur = compute_file_revision(str(p), raw)
        if exp != cur:
            return {"ok": False, "error": f"revision mismatch on {keys[0]}", "expected_revision": exp, "current_revision": cur}
        return None

    for op in ops:
        act = op["action"]
        rel = op["path"]
        src_full, err = _resolve_patch_target(root_path, rel, path_guard)
        if err or src_full is None:
            return {"ok": False, "error": err or f"invalid path: {rel}"}

        if act == "add":
            if exists_now(src_full):
                return {"ok": False, "error": f"add target already exists: {rel}"}
            backup(src_full)
            add_lines: list[str] = op["lines"]
            data = ("\n".join(add_lines) + ("\n" if add_lines else "")).encode("utf-8")
            staged.append(("add", src_full, src_full, data, rel, None, len(add_lines), 0))
            virtual[src_full] = data
            continue

        raw = read_now(src_full)
        if raw is None:
            msg = f"delete target not found: {rel}" if act == "delete" else f"patch target not found: {src_full}"
            return {"ok": False, "error": msg}

        if act == "delete":
            rev_err = check_rev(src_full, raw, (rel, str(src_full)))
            if rev_err is not None:
                return rev_err
            orig_lines = raw.decode("utf-8", errors="replace").replace("\r\n", "\n").splitlines()
            rm_count = len(orig_lines)
            if patch_format == "unified" and op.get("hunks"):
                try:
                    _, _, rm_count = _apply_hunks_to_lines(orig_lines, op["hunks"])
                except ValueError as ve:
                    return {"ok": False, "error": f"delete patch verification failed on {rel}: {ve}"}
            staged.append(("delete", src_full, src_full, None, rel, None, 0, rm_count))
            virtual[src_full] = None
            continue

        move_to = op.get("move_to")
        dst_rel = move_to or rel
        dst_full, dst_err = _resolve_patch_target(root_path, dst_rel, path_guard)
        if dst_err or dst_full is None:
            return {"ok": False, "error": dst_err or f"invalid move target: {dst_rel}"}
        is_move = dst_full != src_full
        if is_move and exists_now(dst_full):
            return {"ok": False, "error": f"move destination already exists: {dst_rel}"}
        rev_err = check_rev(src_full, raw, (rel, dst_rel, str(src_full)))
        if rev_err is not None:
            return rev_err
        backup(dst_full)

        nl = detect_newline_style(raw)
        orig_text = raw.decode("utf-8", errors="replace").replace("\r\n", "\n")
        ends_nl = orig_text.endswith("\n")
        orig_lines = orig_text.splitlines()
        try:
            if patch_format == "codex":
                new_lines, added, removed = _apply_codex_hunks_to_lines(orig_lines, op["hunks"])
            else:
                new_lines, added, removed = _apply_hunks_to_lines(orig_lines, op["hunks"])
        except ValueError as ve:
            return {"ok": False, "error": f"patch failed on {rel}: {ve}"}
        joined = "\n".join(new_lines) + ("\n" if (ends_nl and new_lines) else "")
        data = joined.replace("\n", nl).encode("utf-8")
        staged.append(("move" if is_move else "update", src_full, dst_full, data, dst_rel, rel if is_move else None, added, removed))
        if is_move:
            virtual[src_full] = None
        virtual[dst_full] = data

    return staged, backups


def _commit_staged_patch(
    staged: list[tuple[str, Path, Path, bytes | None, str, str | None, int, int]],
    backups: dict[Path, bytes | None],
) -> tuple[list[dict[str, Any]], int, int] | dict[str, Any]:
    """事务性落盘：任一步写盘或删文件失败时按原始快照逆序回滚。"""
    updated: list[dict[str, Any]] = []
    total_added = 0
    total_removed = 0
    touched: list[Path] = []
    created_dirs: list[Path] = []

    def ensure_parent(p: Path) -> None:
        missing: list[Path] = []
        cur = p.parent
        while not cur.exists() and cur != cur.parent:
            missing.append(cur)
            cur = cur.parent
        if missing:
            p.parent.mkdir(parents=True, exist_ok=True)
            for d in reversed(missing):
                if d not in created_dirs:
                    created_dirs.append(d)

    try:
        for act, src_full, dst_full, data, rel_display, moved_from, added, removed in staged:
            total_added += added
            total_removed += removed
            if act == "delete":
                if src_full not in touched:
                    touched.append(src_full)
                src_full.unlink()
                updated.append({"path": rel_display, "action": "delete", "added_lines": 0, "removed_lines": removed})
                continue

            assert data is not None
            if act in ("add", "move"):
                ensure_parent(dst_full)
            if dst_full not in touched:
                touched.append(dst_full)
            with open(dst_full, "wb") as f:
                f.write(data)
            if act == "move" and src_full != dst_full:
                if src_full not in touched:
                    touched.append(src_full)
                if src_full.exists():
                    src_full.unlink()
            rec: dict[str, Any] = {
                "path": rel_display,
                "action": act,
                "revision": compute_file_revision(str(dst_full), data),
                "added_lines": added,
                "removed_lines": removed,
            }
            if act == "move":
                rec["moved_from"] = moved_from
            updated.append(rec)
    except Exception as exc:
        rollback_errors: list[str] = []
        for p in reversed(touched):
            orig = backups.get(p)
            try:
                if orig is None:
                    if p.exists():
                        p.unlink()
                else:
                    p.parent.mkdir(parents=True, exist_ok=True)
                    with open(p, "wb") as f:
                        f.write(orig)
            except Exception as rb_exc:
                rollback_errors.append(f"{p}: {rb_exc}")
        for d in reversed(created_dirs):
            try:
                d.rmdir()
            except Exception:
                pass
        err_res: dict[str, Any] = {
            "ok": False,
            "error": f"patch write failed (rolled back): {exc}",
            "rolled_back": not rollback_errors,
        }
        if rollback_errors:
            err_res["rollback_errors"] = rollback_errors
        return err_res

    return updated, total_added, total_removed


def act_apply_patch(
    patch_text: str,
    root: str = ".",
    expected_revisions: dict[str, str] | None = None,
    path_guard: Any = None,
) -> dict[str, Any]:
    """多文件原子补丁引擎：自动识别 Codex Patch 与标准 Unified Diff，支持增删改移、偏移容错与写盘失败回滚。"""
    expected_revisions = expected_revisions or {}
    root_path = Path(os.path.expanduser(root or "."))
    lines = patch_text.replace("\r\n", "\n").splitlines()
    is_codex = any(l == "*** Begin Patch" for l in lines)

    if is_codex:
        try:
            ops = _parse_codex_patch(lines)
        except ValueError as ve:
            return {"ok": False, "error": f"invalid codex patch: {ve}"}
        if not ops:
            return {"ok": False, "error": "no valid codex patch operations found"}
        patch_format = "codex"
    else:
        ops = _parse_unified_patch(lines)
        if not ops:
            return {"ok": False, "error": "no valid unified diff file patches found"}
        patch_format = "unified"

    staged_res = _stage_patch_ops(ops, patch_format, root_path, expected_revisions, path_guard)
    if isinstance(staged_res, dict):
        return staged_res
    staged, backups = staged_res

    commit_res = _commit_staged_patch(staged, backups)
    if isinstance(commit_res, dict):
        return commit_res
    updated, total_added, total_removed = commit_res
    return {
        "ok": True,
        "format": patch_format,
        "updated_files": updated,
        "total_added_lines": total_added,
        "total_removed_lines": total_removed,
    }


DEFAULT_IGNORE_DIRS = {
    ".git",
    "node_modules",
    "build",
    ".gradle",
    "__pycache__",
    "dist",
    "target",
    ".idea",
    ".venv",
    "venv",
}


def act_glob(
    path: str = ".",
    pattern: str = "**/*",
    max_results: int = 200,
    include_hidden: bool = False,
    respect_gitignore: bool = True,
) -> dict[str, Any]:
    """递归文件发现：优先 rg --files（毫秒级且遵循 .gitignore），降级 Python 遍历。"""
    root = Path(os.path.expanduser(path or "."))
    if not root.exists():
        return {"ok": False, "error": f"path not found: {path}"}
    if not root.is_dir():
        return {"ok": False, "error": f"not a directory: {path}"}
    limit = max(1, min(int(max_results or 200), 2000))
    pat = (pattern or "**/*").strip()
    try:
        rg_bin = shutil.which("rg")
        if rg_bin:
            cmd = [rg_bin, "--files", "--color", "never"]
            if include_hidden:
                cmd.append("--hidden")
            cmd.extend(["--glob", "!.git/**"])
            if not respect_gitignore:
                cmd.append("--no-ignore")
                for d in DEFAULT_IGNORE_DIRS:
                    if d != ".git":
                        cmd.extend(["--glob", f"!{d}/**"])
            if pat and pat not in ("*", "**/*"):
                cmd.extend(["--glob", pat])
            proc = subprocess.run(
                cmd,
                cwd=str(root),
                stdin=subprocess.DEVNULL,
                capture_output=True,
                text=True,
                encoding="utf-8",
                errors="replace",
                timeout=20,
                creationflags=CREATE_NO_WINDOW,
            )
            items: list[tuple[float, str]] = []
            for line in (proc.stdout or "").splitlines():
                rel = line.strip().replace("\\", "/")
                if not rel:
                    continue
                if rel.startswith("./"):
                    rel = rel[2:]
                try:
                    mtime = (root / rel).stat().st_mtime
                except OSError:
                    mtime = 0.0
                items.append((mtime, rel))
            items.sort(key=lambda x: x[0], reverse=True)
            total = len(items)
            files = [rel for _, rel in items[:limit]]
            return {
                "ok": True,
                "engine": "ripgrep",
                "root": str(root.resolve()),
                "pattern": pat,
                "count": len(files),
                "total_matched": total,
                "truncated": total > limit,
                "files": files,
            }

        rx = _glob_to_regex(pat)
        gi_rules = _load_gitignore_rules(root) if respect_gitignore else []
        items = []
        scanned = 0
        scan_truncated = False
        for dirpath, dirnames, filenames in os.walk(root):
            rel_dir = Path(dirpath).relative_to(root).as_posix()
            if rel_dir == ".":
                rel_dir = ""
            kept_dirs: list[str] = []
            for d in dirnames:
                if d in DEFAULT_IGNORE_DIRS:
                    continue
                if not include_hidden and d.startswith("."):
                    continue
                sub_rel = f"{rel_dir}/{d}" if rel_dir else d
                if gi_rules and _is_gitignored(sub_rel, is_dir=True, rules=gi_rules):
                    continue
                kept_dirs.append(d)
            dirnames[:] = kept_dirs
            for fname in filenames:
                if not include_hidden and fname.startswith("."):
                    continue
                scanned += 1
                if scanned > GLOB_MAX_SCAN_FILES:
                    scan_truncated = True
                    break
                rel = f"{rel_dir}/{fname}" if rel_dir else fname
                if gi_rules and _is_gitignored(rel, is_dir=False, rules=gi_rules):
                    continue
                if not rx.match(rel):
                    continue
                try:
                    mtime = (Path(dirpath) / fname).stat().st_mtime
                except OSError:
                    mtime = 0.0
                items.append((mtime, rel))
            if scan_truncated:
                break
        items.sort(key=lambda x: x[0], reverse=True)
        total = len(items)
        files = [rel for _, rel in items[:limit]]
        return {
            "ok": True,
            "engine": "python_fallback",
            "root": str(root.resolve()),
            "pattern": pat,
            "count": len(files),
            "total_matched": total,
            "truncated": (total > limit) or scan_truncated,
            "files": files,
        }
    except Exception as exc:
        return {"ok": False, "error": str(exc)}


def act_grep(
    path: str,
    pattern: str,
    glob_filter: str = "*",
    regex: bool = False,
    max_matches: int = 80,
    mode: str = "content",
    context_lines: int = 0,
    ignore_case: bool = False,
    file_type: str = "",
    respect_gitignore: bool = True,
) -> dict[str, Any]:
    if not pattern:
        return {"ok": False, "error": "pattern cannot be empty"}
    mode_norm = (mode or "content").strip().lower()
    if mode_norm not in ("content", "files_with_matches", "count"):
        return {"ok": False, "error": f"invalid mode: {mode} (expected content|files_with_matches|count)"}
    root = Path(os.path.expanduser(path or "."))
    if not root.exists():
        return {"ok": False, "error": f"path not found: {path}"}
    limit = max(1, min(int(max_matches or 80), 2000))
    ctx = max(0, min(int(context_lines or 0), 10))
    ft = (file_type or "").strip().lower().lstrip(".")
    try:
        rg_bin = shutil.which("rg")
        if rg_bin:
            cmd = [rg_bin, "--color", "never"]
            if mode_norm == "files_with_matches":
                cmd.append("--files-with-matches")
            elif mode_norm == "count":
                cmd.append("--count")
            else:
                cmd.extend(["--line-number", "--no-heading", "--max-count", str(limit)])
                if ctx > 0:
                    cmd.extend(["-C", str(ctx)])
            if not regex:
                cmd.append("-F")
            if ignore_case:
                cmd.append("-i")
            if not respect_gitignore:
                cmd.append("--no-ignore")
            if ft:
                cmd.extend(["--type", ft])
            if glob_filter and glob_filter != "*":
                cmd.extend(["--glob", glob_filter])
            cmd.extend(["--glob", "!.git/**"])
            if not respect_gitignore:
                for d in DEFAULT_IGNORE_DIRS:
                    if d != ".git":
                        cmd.extend(["--glob", f"!{d}/**"])
            cmd.extend(["--", pattern, str(root)])
            proc = subprocess.run(
                cmd,
                stdin=subprocess.DEVNULL,
                capture_output=True,
                text=True,
                encoding="utf-8",
                errors="replace",
                timeout=20,
                creationflags=CREATE_NO_WINDOW,
            )
            raw_lines = (proc.stdout or "").splitlines()
            if mode_norm == "files_with_matches":
                files = raw_lines[:limit]
                return {
                    "ok": True,
                    "engine": "ripgrep",
                    "mode": "files_with_matches",
                    "truncated": len(raw_lines) > limit,
                    "count": len(files),
                    "files": files,
                }
            if mode_norm == "count":
                counts: list[dict[str, Any]] = []
                truncated = False
                for line in raw_lines:
                    m = re.match(r"^(.+):(\d+)$", line)
                    if not m:
                        continue
                    if len(counts) >= limit:
                        truncated = True
                        break
                    counts.append({"file": m.group(1), "count": int(m.group(2))})
                return {
                    "ok": True,
                    "engine": "ripgrep",
                    "mode": "count",
                    "truncated": truncated,
                    "count": len(counts),
                    "counts": counts,
                }
            matches: list[dict[str, Any]] = []
            truncated = False
            for line in raw_lines:
                if line == "--":
                    continue
                m = re.match(r"^(.+?):(\d+):(.*)$", line)
                is_ctx = False
                if not m and ctx > 0:
                    m = re.match(r"^(.+?)-(\d+)-(.*)$", line)
                    is_ctx = m is not None
                if not m:
                    continue
                if len(matches) >= limit and not is_ctx:
                    truncated = True
                    break
                if len(matches) >= limit * (1 + 2 * ctx) and ctx > 0:
                    truncated = True
                    break
                item: dict[str, Any] = {"file": m.group(1), "line": int(m.group(2)), "text": m.group(3)[:300]}
                if is_ctx:
                    item["context"] = True
                matches.append(item)
            return {
                "ok": True,
                "engine": "ripgrep",
                "mode": "content",
                "truncated": truncated,
                "count": len(matches),
                "matches": matches,
            }

        # 降级：Python 遍历（跳过构建目录 + 遵循 .gitignore + 按修改时间倒序）
        re_flags = re.IGNORECASE if ignore_case else 0
        compiled = re.compile(pattern, re_flags) if regex else None
        needle_lower = pattern.lower() if (ignore_case and not regex) else ""
        glob_rx = _glob_to_regex(glob_filter) if (glob_filter and glob_filter != "*") else None
        allowed_exts = _FILE_TYPE_EXTS.get(ft) if ft else None
        gi_rules = _load_gitignore_rules(root) if (respect_gitignore and root.is_dir()) else []

        candidates: list[tuple[float, Path]] = []
        if root.is_file():
            candidates.append((root.stat().st_mtime, root))
        else:
            for dirpath, dirnames, filenames in os.walk(root):
                rel_dir = Path(dirpath).relative_to(root).as_posix()
                if rel_dir == ".":
                    rel_dir = ""
                kept_dirs: list[str] = []
                for d in dirnames:
                    if d in DEFAULT_IGNORE_DIRS:
                        continue
                    sub_rel = f"{rel_dir}/{d}" if rel_dir else d
                    if gi_rules and _is_gitignored(sub_rel, is_dir=True, rules=gi_rules):
                        continue
                    kept_dirs.append(d)
                dirnames[:] = kept_dirs
                for fname in filenames:
                    if allowed_exts and not fname.lower().endswith(allowed_exts):
                        continue
                    if ft and not allowed_exts and not fname.lower().endswith(f".{ft}"):
                        continue
                    rel = f"{rel_dir}/{fname}" if rel_dir else fname
                    if gi_rules and _is_gitignored(rel, is_dir=False, rules=gi_rules):
                        continue
                    if glob_rx and not glob_rx.match(rel):
                        continue
                    fp = Path(dirpath) / fname
                    try:
                        candidates.append((fp.stat().st_mtime, fp))
                    except OSError:
                        continue
        candidates.sort(key=lambda x: x[0], reverse=True)

        def _line_hit(line_str: str) -> bool:
            if compiled is not None:
                return bool(compiled.search(line_str))
            if ignore_case:
                return needle_lower in line_str.lower()
            return pattern in line_str

        if mode_norm == "files_with_matches":
            files_out: list[str] = []
            truncated = False
            for _, fp in candidates:
                try:
                    if fp.stat().st_size > 2 * 1024 * 1024:
                        continue
                    text_lines = fp.read_text(encoding="utf-8", errors="ignore").splitlines()
                except Exception:
                    continue
                if any(_line_hit(l) for l in text_lines):
                    if len(files_out) >= limit:
                        truncated = True
                        break
                    files_out.append(str(fp))
            return {
                "ok": True,
                "engine": "python_fallback",
                "mode": "files_with_matches",
                "truncated": truncated,
                "count": len(files_out),
                "files": files_out,
            }

        if mode_norm == "count":
            counts_out: list[dict[str, Any]] = []
            truncated = False
            for _, fp in candidates:
                try:
                    if fp.stat().st_size > 2 * 1024 * 1024:
                        continue
                    text_lines = fp.read_text(encoding="utf-8", errors="ignore").splitlines()
                except Exception:
                    continue
                c = sum(1 for l in text_lines if _line_hit(l))
                if c > 0:
                    if len(counts_out) >= limit:
                        truncated = True
                        break
                    counts_out.append({"file": str(fp), "count": c})
            return {
                "ok": True,
                "engine": "python_fallback",
                "mode": "count",
                "truncated": truncated,
                "count": len(counts_out),
                "counts": counts_out,
            }

        matches_out: list[dict[str, Any]] = []
        hit_total = 0
        truncated = False
        for _, fp in candidates:
            if hit_total >= limit:
                truncated = True
                break
            try:
                if fp.stat().st_size > 2 * 1024 * 1024:
                    continue
                lines_f = fp.read_text(encoding="utf-8", errors="ignore").splitlines()
            except Exception:
                continue
            hit_indices: list[int] = []
            for idx, line in enumerate(lines_f):
                if _line_hit(line):
                    hit_indices.append(idx)
                    hit_total += 1
                    if hit_total >= limit:
                        truncated = True
                        break
            if not hit_indices:
                continue
            if ctx <= 0:
                for idx in hit_indices:
                    matches_out.append({"file": str(fp), "line": idx + 1, "text": lines_f[idx][:300]})
            else:
                hit_set = set(hit_indices)
                emitted: set[int] = set()
                for idx in hit_indices:
                    lo = max(0, idx - ctx)
                    hi = min(len(lines_f) - 1, idx + ctx)
                    for j in range(lo, hi + 1):
                        if j in emitted:
                            continue
                        emitted.add(j)
                        entry: dict[str, Any] = {"file": str(fp), "line": j + 1, "text": lines_f[j][:300]}
                        if j not in hit_set:
                            entry["context"] = True
                        matches_out.append(entry)
        return {
            "ok": True,
            "engine": "python_fallback",
            "mode": "content",
            "truncated": truncated,
            "count": len(matches_out),
            "matches": matches_out,
        }
    except Exception as exc:
        return {"ok": False, "error": str(exc)}


def act_run_python(file_path: str, args: list[str] | None = None, cwd: str | None = None, timeout: int = 60) -> dict[str, Any]:
    p = Path(os.path.expanduser(file_path or ""))
    if not p.exists() or not p.is_file():
        return {"ok": False, "error": f"python file not found: {file_path}"}
    work_dir = cwd if (cwd and Path(cwd).exists()) else str(p.parent)
    safe_timeout = max(5, min(int(timeout or 60), 300))
    py_exe = sys.executable
    if getattr(sys, "frozen", False):
        # 独立 exe 运行时 sys.executable 是服务自身，不能用来跑脚本；改找系统 Python。
        found = shutil.which("python") or shutil.which("python3") or ""
        if not found or "WindowsApps" in found:
            return {"ok": False, "error": "系统未安装 Python：独立 exe 模式下无法执行 Python 脚本"}
        py_exe = found
    cmd = [py_exe, str(p)] + [str(a) for a in (args or [])]
    try:
        proc = subprocess.run(
            cmd,
            cwd=work_dir,
            stdin=subprocess.DEVNULL,
            capture_output=True,
            text=True,
            encoding="utf-8",
            errors="replace",
            timeout=safe_timeout,
            creationflags=CREATE_NO_WINDOW,
        )
        return {
            "ok": proc.returncode == 0,
            "returncode": proc.returncode,
            "stdout": (proc.stdout or "")[-16000:],
            "stderr": (proc.stderr or "")[-8000:],
        }
    except Exception as exc:
        return {"ok": False, "error": str(exc)}


def act_which(names: list[str] | None = None) -> dict[str, Any]:
    found = {}
    for name in (names or []):
        n = str(name).strip()
        if n:
            found[n] = shutil.which(n) or ""
    return {"ok": True, "found": found}


def act_window(action: str = "list", title: str = "", hwnd: int = 0) -> dict[str, Any]:
    act = (action or "list").lower()
    if act == "list":
        script = (
            "Get-Process | Where-Object { $_.MainWindowHandle -ne 0 -and $_.MainWindowTitle -ne '' } | "
            "Select-Object Id, ProcessName, MainWindowTitle, @{Name='Hwnd';Expression={[int64]$_.MainWindowHandle}} | "
            "ConvertTo-Json -Depth 2"
        )
        ok, _, out, err = _run_powershell(script, timeout=10)
        if not ok:
            return {"ok": False, "error": err or out}
        try:
            data = json.loads(out) if out.strip() else []
            if isinstance(data, dict):
                data = [data]
            return {"ok": True, "windows": data[:40]}
        except Exception:
            return {"ok": True, "raw": out}

    user32 = ctypes.windll.user32
    target_hwnd = int(hwnd or 0)
    if target_hwnd == 0 and title:
        def _enum_cb(h, _lparam):
            nonlocal target_hwnd
            if not user32.IsWindowVisible(h):
                return True
            buf = ctypes.create_unicode_buffer(256)
            user32.GetWindowTextW(h, buf, 256)
            if title.lower() in buf.value.lower():
                target_hwnd = h
                return False
            return True

        EnumWindowsProc = ctypes.WINFUNCTYPE(ctypes.c_bool, wintypes.HWND, wintypes.LPARAM)
        user32.EnumWindows(EnumWindowsProc(_enum_cb), 0)

    if target_hwnd == 0:
        return {"ok": False, "error": f"window not found: {title or hwnd}"}

    if act in ("focus", "activate", "restore"):
        user32.ShowWindow(target_hwnd, 9)
        user32.SetForegroundWindow(target_hwnd)
        return {"ok": True, "action": "focus", "hwnd": target_hwnd}
    if act == "minimize":
        user32.ShowWindow(target_hwnd, 6)
        return {"ok": True, "action": "minimize", "hwnd": target_hwnd}
    if act == "maximize":
        user32.ShowWindow(target_hwnd, 3)
        return {"ok": True, "action": "maximize", "hwnd": target_hwnd}
    if act == "close":
        user32.PostMessageW(target_hwnd, 0x0010, 0, 0)
        return {"ok": True, "action": "close", "hwnd": target_hwnd}

    return {"ok": False, "error": f"unsupported window action: {action}"}


def act_clipboard(action: str = "get", text: str = "") -> dict[str, Any]:
    act = (action or "get").lower()
    if act == "get":
        ok, _, out, err = _run_powershell("Get-Clipboard -Raw", timeout=8)
        if not ok:
            return {"ok": False, "error": err or out}
        return {"ok": True, "text": (out or "")[:16000]}
    if act == "set":
        b64 = base64.b64encode((text or "").encode("utf-8")).decode("ascii")
        script = (
            f"$s = [System.Text.Encoding]::UTF8.GetString([System.Convert]::FromBase64String('{b64}')); "
            "Set-Clipboard -Value $s"
        )
        ok, _, out, err = _run_powershell(script, timeout=8)
        return {"ok": ok, "error": None if ok else (err or out)}
    return {"ok": False, "error": f"unsupported clipboard action: {action}"}


def act_volume(level: int | None = None, mute: bool | None = None) -> dict[str, Any]:
    parts = ["$wsh = New-Object -ComObject WScript.Shell"]
    if mute is True:
        # 先减到 0（同时强制解除静音态），再发 1 次静音键，确保结果确定为静音。
        parts.append("1..50 | ForEach-Object { $wsh.SendKeys([char]174) }")
        parts.append("$wsh.SendKeys([char]173)")
    elif mute is False and level is None:
        # 音量加 1 再减 1，确定解除静音且不改变原音量。
        parts.append("$wsh.SendKeys([char]175); $wsh.SendKeys([char]174)")
    if level is not None:
        clamped = max(0, min(100, int(level)))
        steps = max(0, min(50, round(clamped / 2)))
        parts.append("1..50 | ForEach-Object { $wsh.SendKeys([char]174) }")
        if steps > 0:
            parts.append(f"1..{steps} | ForEach-Object {{ $wsh.SendKeys([char]175) }}")
    ok, _, out, err = _run_powershell("; ".join(parts), timeout=10)
    return {"ok": ok, "level": level, "mute": mute, "error": None if ok else (err or out)}


_GIT_HASH_RE = re.compile(r"^[0-9a-fA-F]{7,40}$")
_GIT_REF_RE = re.compile(r"^[A-Za-z0-9._/@^~-]+$")


def _find_git_exe() -> str | None:
    found = shutil.which("git")
    if found:
        return found
    if os.name == "nt":
        for cand in (
            r"C:\Program Files\Git\cmd\git.exe",
            r"C:\Program Files (x86)\Git\cmd\git.exe",
        ):
            if os.path.isfile(cand):
                return cand
    return None


def _run_git(args: list[str], cwd: str, timeout: int = 20) -> tuple[bool, int, str, str]:
    git_exe = _find_git_exe()
    if not git_exe:
        return False, -1, "", "git not found on PC"
    try:
        proc = subprocess.run(
            [git_exe, *args],
            cwd=cwd,
            stdin=subprocess.DEVNULL,
            capture_output=True,
            text=True,
            encoding="utf-8",
            errors="replace",
            timeout=timeout,
            creationflags=CREATE_NO_WINDOW,
        )
        return proc.returncode == 0, proc.returncode, (proc.stdout or ""), (proc.stderr or "")
    except subprocess.TimeoutExpired:
        return False, -1, "", f"git timed out after {timeout}s"
    except Exception as exc:
        return False, -1, "", str(exc)


def _parse_git_status_porcelain(output: str) -> tuple[str, int, int, list[dict[str, Any]]]:
    branch = ""
    ahead = 0
    behind = 0
    changes: list[dict[str, Any]] = []
    for raw in (output or "").splitlines():
        if raw.startswith("## "):
            header = raw[3:].strip()
            branch = header.split("...", 1)[0].split(" ", 1)[0]
            m_ahead = re.search(r"\bahead\s+(\d+)", header)
            m_behind = re.search(r"\bbehind\s+(\d+)", header)
            if m_ahead:
                ahead = int(m_ahead.group(1))
            if m_behind:
                behind = int(m_behind.group(1))
            continue
        if len(raw) < 4:
            continue
        xy = raw[:2]
        rest = raw[3:]
        if " -> " in rest and ("R" in xy or "C" in xy):
            orig_path, new_path = rest.split(" -> ", 1)
            changes.append({"xy": xy, "path": new_path, "orig_path": orig_path})
        else:
            changes.append({"xy": xy, "path": rest})
    return branch, ahead, behind, changes


def act_git(
    action: str = "status",
    cwd: str | None = None,
    path: str = "",
    paths: list[str] | None = None,
    stat: bool = False,
    staged: bool = False,
    ref: str = "",
    limit: int = 15,
    checkpoint: str = "",
    message: str = "",
    confirm_all: bool = False,
    max_chars: int = 16000,
    path_guard: Any = None,
) -> dict[str, Any]:
    """Git 工程感知与匿名快照：status / diff / log / checkpoint / checkpoint_diff / rollback。"""
    work_dir = cwd if (cwd and Path(cwd).exists()) else _default_cwd()
    act = (action or "status").strip().lower()
    char_limit = max(1000, min(int(max_chars or 16000), 64000))

    if act == "status":
        ok, _, out, err = _run_git(["status", "--porcelain=v1", "-b"], cwd=work_dir)
        if not ok:
            return {"ok": False, "action": "status", "error": (err or out or "git status failed").strip()}
        branch, ahead, behind, changes = _parse_git_status_porcelain(out)
        return {
            "ok": True,
            "action": "status",
            "cwd": work_dir,
            "branch": branch,
            "ahead": ahead,
            "behind": behind,
            "clean": len(changes) == 0,
            "count": len(changes),
            "changes": changes[:200],
            "truncated": len(changes) > 200,
        }

    if act == "diff":
        cmd = ["diff"]
        if stat:
            cmd.append("--stat")
        if staged:
            cmd.append("--cached")
        ref_clean = (ref or "").strip()
        if ref_clean:
            if ref_clean.startswith("-") or not _GIT_REF_RE.match(ref_clean):
                return {"ok": False, "action": "diff", "error": f"invalid git ref: {ref_clean}"}
            cmd.append(ref_clean)
        path_clean = (path or "").strip()
        if path_clean:
            cmd.extend(["--", path_clean])
        ok, _, out, err = _run_git(cmd, cwd=work_dir)
        if not ok:
            return {"ok": False, "action": "diff", "error": (err or out or "git diff failed").strip()}
        text, truncated = smart_truncate_output(out, max_chars=char_limit)
        return {
            "ok": True,
            "action": "diff",
            "cwd": work_dir,
            "stat": bool(stat),
            "staged": bool(staged),
            "diff": text,
            "truncated": truncated,
        }

    if act == "log":
        n = max(1, min(int(limit or 15), 50))
        cmd = ["log", "-n", str(n), "--pretty=format:%H%x1f%h%x1f%ad%x1f%an%x1f%s", "--date=short"]
        path_clean = (path or "").strip()
        if path_clean:
            cmd.extend(["--", path_clean])
        ok, _, out, err = _run_git(cmd, cwd=work_dir)
        if not ok:
            return {"ok": False, "action": "log", "error": (err or out or "git log failed").strip()}
        commits: list[dict[str, str]] = []
        for line in (out or "").splitlines():
            parts = line.split("\x1f", 4)
            if len(parts) == 5:
                commits.append({
                    "hash": parts[0],
                    "short_hash": parts[1],
                    "date": parts[2],
                    "author": parts[3],
                    "subject": parts[4],
                })
        return {
            "ok": True,
            "action": "log",
            "cwd": work_dir,
            "count": len(commits),
            "commits": commits,
        }

    if act == "checkpoint":
        s_ok, _, s_out, s_err = _run_git(["status", "--porcelain=v1", "-b"], cwd=work_dir)
        if not s_ok:
            return {"ok": False, "action": "checkpoint", "error": (s_err or s_out or "git status failed").strip()}
        branch, _, _, changes = _parse_git_status_porcelain(s_out)
        untracked = [c["path"] for c in changes if c.get("xy") == "??"]
        msg = (message or "gatta-checkpoint").strip()[:120]
        ok, _, out, err = _run_git(["stash", "create", msg], cwd=work_dir)
        if not ok:
            return {"ok": False, "action": "checkpoint", "error": (err or out or "git stash create failed").strip()}
        commit_hash = (out or "").strip()
        if commit_hash:
            kind = "stash_commit"
        else:
            h_ok, _, h_out, h_err = _run_git(["rev-parse", "HEAD"], cwd=work_dir)
            if not h_ok:
                return {"ok": False, "action": "checkpoint", "error": (h_err or h_out or "git rev-parse HEAD failed").strip()}
            commit_hash = (h_out or "").strip()
            kind = "head"
        return {
            "ok": True,
            "action": "checkpoint",
            "cwd": work_dir,
            "checkpoint": commit_hash,
            "kind": kind,
            "branch": branch,
            "clean_working_tree": kind == "head",
            "untracked_files": untracked[:100],
        }

    if act == "checkpoint_diff":
        ckpt = (checkpoint or "").strip()
        if not _GIT_HASH_RE.match(ckpt):
            return {"ok": False, "action": "checkpoint_diff", "error": "invalid checkpoint hash"}
        cmd = ["diff"]
        if stat:
            cmd.append("--stat")
        cmd.append(ckpt)
        path_clean = (path or "").strip()
        if path_clean:
            cmd.extend(["--", path_clean])
        ok, _, out, err = _run_git(cmd, cwd=work_dir)
        if not ok:
            return {"ok": False, "action": "checkpoint_diff", "error": (err or out or "git diff checkpoint failed").strip()}
        text, truncated = smart_truncate_output(out, max_chars=char_limit)
        return {
            "ok": True,
            "action": "checkpoint_diff",
            "checkpoint": ckpt,
            "diff": text,
            "truncated": truncated,
        }

    if act in ("rollback", "restore"):
        ckpt = (checkpoint or "").strip()
        if not _GIT_HASH_RE.match(ckpt):
            return {"ok": False, "action": "rollback", "error": "invalid checkpoint hash"}
        if path_guard is not None:
            guard = path_guard(work_dir, write=True)
            if guard:
                return {"ok": False, "action": "rollback", "error": guard}
        clean_paths = [str(p).strip() for p in (paths or []) if str(p).strip()]
        root_path = Path(work_dir)
        if clean_paths:
            safe_rel_paths: list[str] = []
            for rel in clean_paths:
                resolved, r_err = _resolve_patch_target(root_path, rel, path_guard)
                if r_err or resolved is None:
                    return {"ok": False, "action": "rollback", "error": r_err or f"invalid path: {rel}"}
                safe_rel_paths.append(rel)
            cmd = ["checkout", ckpt, "--", *safe_rel_paths]
            restored: Any = safe_rel_paths
        else:
            if not confirm_all:
                return {
                    "ok": False,
                    "action": "rollback",
                    "error": "provide paths[] to restore specific files, or pass confirm_all=true to restore entire working tree",
                }
            cmd = ["checkout", ckpt, "--", "."]
            restored = ["."]
        ok, _, out, err = _run_git(cmd, cwd=work_dir)
        if not ok:
            return {"ok": False, "action": "rollback", "error": (err or out or "git checkout failed").strip()}
        return {
            "ok": True,
            "action": "rollback",
            "cwd": work_dir,
            "checkpoint": ckpt,
            "restored_paths": restored,
        }

    return {"ok": False, "error": f"unsupported git action: {action}"}


_OUTLINE_LANG_EXTS: dict[str, str] = {
    ".py": "python",
    ".pyi": "python",
    ".kt": "kotlin",
    ".kts": "kotlin",
    ".java": "java",
    ".ts": "typescript",
    ".tsx": "typescript",
    ".mts": "typescript",
    ".cts": "typescript",
    ".js": "javascript",
    ".jsx": "javascript",
    ".mjs": "javascript",
    ".cjs": "javascript",
    ".go": "go",
    ".rs": "rust",
    ".c": "c",
    ".h": "c",
    ".cpp": "cpp",
    ".cc": "cpp",
    ".cxx": "cpp",
    ".hpp": "cpp",
}

_BRACE_DECL_PATTERNS: dict[str, list[tuple[str, re.Pattern[str]]]] = {
    "kotlin": [
        ("class", re.compile(r"^\s*(?:(?:public|internal|private|protected|abstract|open|final|sealed|data|value|enum|annotation|inner|inline)\s+)*(class|interface|object)\s+([A-Za-z_][A-Za-z0-9_]*)")),
        ("function", re.compile(r"^\s*(?:(?:public|internal|private|protected|override|open|final|abstract|suspend|inline|operator|infix|tailrec|external)\s+)*fun\s+(?:<[^>]+>\s*)?(?:[A-Za-z0-9_.*<>?,\s]+\.)?([A-Za-z_][A-Za-z0-9_]*)\s*\(")),
    ],
    "java": [
        ("class", re.compile(r"^\s*(?:(?:public|private|protected|abstract|final|static|sealed|non-sealed)\s+)*(class|interface|enum|record)\s+([A-Za-z_][A-Za-z0-9_]*)")),
        ("method", re.compile(r"^\s*(?:public|private|protected|static|final|abstract|synchronized|native|default)\s+(?:<[^>]+>\s+)?[\w.<>\[\]?,\s]+\s+([A-Za-z_][A-Za-z0-9_]*)\s*\([^;]*$")),
    ],
    "typescript": [
        ("class", re.compile(r"^\s*(?:export\s+)?(?:default\s+)?(?:abstract\s+)?(class|interface|enum|type)\s+([A-Za-z_][A-Za-z0-9_]*)")),
        ("function", re.compile(r"^\s*(?:export\s+)?(?:default\s+)?(?:async\s+)?function\s*\*?\s*([A-Za-z_][A-Za-z0-9_]*)\s*(?:<[^>]+>)?\s*\(")),
        ("function", re.compile(r"^\s*(?:export\s+)?const\s+([A-Za-z_][A-Za-z0-9_]*)\s*=\s*(?:async\s+)?(?:\([^)]*\)|[A-Za-z_][A-Za-z0-9_]*)\s*=>")),
        ("method", re.compile(r"^\s*(?:(?:public|private|protected|static|readonly|async|override|get|set)\s+)+([A-Za-z_][A-Za-z0-9_]*)\s*\(")),
    ],
    "go": [
        ("type", re.compile(r"^\s*type\s+(?:([A-Za-z_][A-Za-z0-9_]*)\s+(?:struct|interface)\b)")),
        ("function", re.compile(r"^\s*func\s+(?:\([^)]*\)\s*)?([A-Za-z_][A-Za-z0-9_]*)\s*\(")),
    ],
    "rust": [
        ("type", re.compile(r"^\s*(?:pub(?:\([^)]*\))?\s+)?(struct|enum|trait|impl)\s+(?:<[^>]+>\s*)?([A-Za-z_][A-Za-z0-9_]*)")),
        ("function", re.compile(r"^\s*(?:pub(?:\([^)]*\))?\s+)?(?:async\s+)?(?:unsafe\s+)?fn\s+([A-Za-z_][A-Za-z0-9_]*)\s*(?:<[^>]+>)?\s*\(")),
    ],
    "c": [
        ("type", re.compile(r"^\s*(?:typedef\s+)?(struct|enum|union|class)\s+([A-Za-z_][A-Za-z0-9_]*)")),
        ("function", re.compile(r"^\s*(?:[A-Za-z_][\w:*&<>\s]*?)\s+([A-Za-z_][A-Za-z0-9_]*)\s*\([^;]*$")),
    ],
}
_BRACE_DECL_PATTERNS["javascript"] = _BRACE_DECL_PATTERNS["typescript"]
_BRACE_DECL_PATTERNS["cpp"] = _BRACE_DECL_PATTERNS["c"]


def _estimate_brace_end_line(lines: list[str], start_idx: int) -> int:
    depth = 0
    saw_brace = False
    for idx in range(start_idx, len(lines)):
        line = lines[idx]
        opens = line.count("{")
        closes = line.count("}")
        if opens > 0:
            saw_brace = True
        depth += opens - closes
        if saw_brace and depth <= 0:
            return idx + 1
        if not saw_brace and idx > start_idx + 2:
            # 单行表达式体（如 Kotlin `fun f() = 1` 或接口方法声明）
            return start_idx + 1
    return start_idx + 1


def _outline_python_ast(text: str, lines: list[str], limit: int) -> tuple[list[dict[str, Any]], bool]:
    tree = ast.parse(text)
    symbols: list[dict[str, Any]] = []
    truncated = False

    def _push(kind: str, node: ast.AST, parent: str = "") -> None:
        nonlocal truncated
        if len(symbols) >= limit:
            truncated = True
            return
        s_line = int(getattr(node, "lineno", 1))
        e_line = int(getattr(node, "end_lineno", s_line) or s_line)
        sig = lines[s_line - 1].strip()[:120] if 1 <= s_line <= len(lines) else ""
        symbols.append({
            "kind": kind,
            "name": str(getattr(node, "name", "")),
            "parent": parent,
            "start_line": s_line,
            "end_line": e_line,
            "signature": sig,
        })

    for node in tree.body:
        if isinstance(node, ast.ClassDef):
            _push("class", node)
            for child in node.body:
                if isinstance(child, (ast.FunctionDef, ast.AsyncFunctionDef)):
                    _push("method", child, parent=node.name)
        elif isinstance(node, (ast.FunctionDef, ast.AsyncFunctionDef)):
            _push("function", node)
    return symbols, truncated


def _outline_regex(lines: list[str], lang: str, limit: int) -> tuple[list[dict[str, Any]], bool]:
    symbols: list[dict[str, Any]] = []
    truncated = False
    if lang == "python":
        py_re = re.compile(r"^(\s*)(async\s+def|def|class)\s+([A-Za-z_][A-Za-z0-9_]*)")
        for i, raw in enumerate(lines):
            m = py_re.match(raw)
            if not m:
                continue
            if len(symbols) >= limit:
                truncated = True
                break
            indent = len(m.group(1))
            kw = m.group(2)
            name = m.group(3)
            kind = "class" if kw == "class" else ("method" if indent > 0 else "function")
            symbols.append({
                "kind": kind,
                "name": name,
                "parent": "",
                "start_line": i + 1,
                "end_line": i + 1,
                "signature": raw.strip()[:120],
            })
        return symbols, truncated

    patterns = _BRACE_DECL_PATTERNS.get(lang, _BRACE_DECL_PATTERNS["typescript"])
    skip_keywords = {"if", "for", "while", "switch", "catch", "when", "return", "new"}
    for i, raw in enumerate(lines):
        stripped = raw.strip()
        if not stripped or stripped.startswith("//") or stripped.startswith("/*") or stripped.startswith("*"):
            continue
        for kind, rx in patterns:
            m = rx.match(raw)
            if not m:
                continue
            if len(m.groups()) >= 2:
                name = m.group(2)
            else:
                name = m.group(1)
            if name in skip_keywords:
                break
            if len(symbols) >= limit:
                return symbols, True
            symbols.append({
                "kind": kind,
                "name": name,
                "parent": "",
                "start_line": i + 1,
                "end_line": _estimate_brace_end_line(lines, i),
                "signature": stripped[:120],
            })
            break
    return symbols, truncated


def act_outline(path: str, max_symbols: int = 200) -> dict[str, Any]:
    """轻量符号大纲：Python 走标准库 AST，其他主流语言走正则与花括号范围估算。"""
    p = Path(os.path.expanduser(path or ""))
    if not p.exists() or not p.is_file():
        return {"ok": False, "error": f"file not found: {path}"}
    try:
        size = p.stat().st_size
        if size > 4 * 1024 * 1024:
            return {"ok": False, "error": "file too large for outline (max 4 MB)"}
        text = p.read_text(encoding="utf-8", errors="replace")
        lines = text.splitlines()
        limit = max(1, min(int(max_symbols or 200), 1000))
        lang = _OUTLINE_LANG_EXTS.get(p.suffix.lower(), "unknown")
        fallback: str | None = None
        if lang == "python":
            try:
                symbols, truncated = _outline_python_ast(text, lines, limit)
            except SyntaxError:
                symbols, truncated = _outline_regex(lines, "python", limit)
                fallback = "regex"
        else:
            symbols, truncated = _outline_regex(lines, lang, limit)
        res: dict[str, Any] = {
            "ok": True,
            "path": str(p.resolve()),
            "language": lang,
            "total_lines": len(lines),
            "count": len(symbols),
            "truncated": truncated,
            "symbols": symbols,
        }
        if fallback:
            res["fallback"] = fallback
        return res
    except Exception as exc:
        return {"ok": False, "error": str(exc)}


_DIAG_PATTERNS: list[tuple[str, re.Pattern[str]]] = [
    ("kotlin_error", re.compile(r"^e:\s+(?:file:///)?(.+?):(\d+):(\d+)\s+(.+)$")),
    ("kotlin_error_paren", re.compile(r"^e:\s+(.+?):\s*\((\d+),\s*(\d+)\):\s*(.+)$")),
    ("ts_error", re.compile(r"^(.+?)\((\d+),(\d+)\):\s*error\s+(TS\d+):\s*(.+)$", re.IGNORECASE)),
    ("ts_error_colon", re.compile(r"^(.+?):(\d+):(\d+)\s*-\s*error\s+(TS\d+):\s*(.+)$", re.IGNORECASE)),
    ("compiler_error", re.compile(r"^(.+?):(\d+):(\d+)?:\s*(error|fatal error):\s*(.+)$", re.IGNORECASE)),
    ("python_frame", re.compile(r'^\s*File "([^"]+)", line (\d+)(?:, in .*)?$')),
    ("junit_failed", re.compile(r"^(.+?)\s+>\s+(.+?)\s+FAILED\s*$")),
    ("pytest_failed", re.compile(r"^FAILED\s+(.+)$")),
]


def _extract_diagnostics(output: str, max_diagnostics: int = 30) -> list[dict[str, Any]]:
    limit = max(1, min(int(max_diagnostics or 30), 100))
    lines = (output or "").splitlines()
    diags: list[dict[str, Any]] = []
    seen: set[str] = set()
    for i, raw in enumerate(lines):
        line = raw.strip()
        if not line:
            continue
        for kind, rx in _DIAG_PATTERNS:
            m = rx.match(raw) or rx.match(line)
            if not m:
                continue
            item: dict[str, Any]
            if kind in ("kotlin_error", "kotlin_error_paren"):
                item = {"kind": "error", "file": m.group(1), "line": int(m.group(2)), "col": int(m.group(3)), "message": m.group(4)[:260]}
            elif kind in ("ts_error", "ts_error_colon"):
                item = {"kind": "error", "file": m.group(1), "line": int(m.group(2)), "col": int(m.group(3)), "code": m.group(4), "message": m.group(5)[:260]}
            elif kind == "compiler_error":
                item = {"kind": "error", "file": m.group(1), "line": int(m.group(2)), "message": m.group(5)[:260]}
            elif kind == "python_frame":
                msg = ""
                for j in range(i + 1, min(i + 4, len(lines))):
                    cand = lines[j].strip()
                    if not cand:
                        continue
                    if cand.startswith("File "):
                        break
                    msg = cand[:260]
                    if "Error:" in cand or "Exception:" in cand:
                        break
                item = {"kind": "python", "file": m.group(1), "line": int(m.group(2)), "message": msg}
            else:
                item = {"kind": "test_failure", "message": line[:260]}
            key = json.dumps(item, sort_keys=True, ensure_ascii=False)
            if key not in seen:
                seen.add(key)
                diags.append(item)
                if len(diags) >= limit:
                    return diags
            break
    return diags


def act_verify(
    cmd: str,
    cwd: str | None = None,
    timeout: int = 120,
    shell: str = "powershell",
    max_diagnostics: int = 30,
) -> dict[str, Any]:
    """复合验证动作：执行构建或单测命令并结构化提取前 N 条报错/失败用例摘要。"""
    res = act_exec(cmd=cmd, cwd=cwd, timeout=timeout, shell=shell)
    combined = (str(res.get("stdout") or "") + "\n" + str(res.get("stderr") or "")).strip()
    diags = _extract_diagnostics(combined, max_diagnostics=max_diagnostics) if not res.get("ok") else []
    out: dict[str, Any] = {
        "ok": bool(res.get("ok")),
        "returncode": res.get("returncode", -1),
        "shell": res.get("shell", shell),
        "cwd": res.get("cwd", cwd or ""),
        "diagnostic_count": len(diags),
        "diagnostics": diags,
        "stdout": res.get("stdout", ""),
        "stderr": res.get("stderr", ""),
        "truncated": bool(res.get("truncated", False)),
    }
    if res.get("error"):
        out["error"] = res["error"]
    return out


def act_say(text: str, voice_wav: str = "") -> dict[str, Any]:
    if not text or not text.strip():
        return {"ok": False, "error": "empty text"}
    b64 = base64.b64encode(text.strip().encode("utf-8")).decode("ascii")
    script = (
        "Add-Type -AssemblyName System.Speech; "
        "$sp = New-Object System.Speech.Synthesis.SpeechSynthesizer; "
        f"$t = [System.Text.Encoding]::UTF8.GetString([System.Convert]::FromBase64String('{b64}')); "
        "$sp.Speak($t)"
    )
    try:
        subprocess.Popen(
            ["powershell", "-NoProfile", "-NonInteractive", "-WindowStyle", "Hidden", "-Command", script],
            stdin=subprocess.DEVNULL,
            stdout=subprocess.DEVNULL,
            stderr=subprocess.DEVNULL,
            creationflags=CREATE_NO_WINDOW,
        )
        return {"ok": True, "text": text.strip()}
    except Exception as exc:
        return {"ok": False, "error": str(exc)}
