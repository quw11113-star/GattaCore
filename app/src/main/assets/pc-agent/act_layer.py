"""
Gatta Core PC Agent · Windows 操作执行层 v1.00（标准库版）
支持：终端命令、目录列举、文件读写/精确编辑/搜索、Python 脚本、命令探测、窗口管理、剪贴板、音量与语音。
"""

from __future__ import annotations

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
from pathlib import Path
from typing import Any

CREATE_NO_WINDOW = 0x08000000 if os.name == "nt" else 0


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
        if self.proc is not None:
            try:
                self.proc.kill()
            except Exception:
                pass
            try:
                self.proc.wait(timeout=2)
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
            done_event = threading.Event()
            error_holder: list[Exception] = []

            def _reader():
                nonlocal exit_code
                try:
                    prefix = f"{sentinel}:"
                    while True:
                        raw_line = self.proc.stdout.readline()
                        if not raw_line:
                            raise EOFError("PowerShell process exited unexpectedly")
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
                self._start()
                raise TimeoutError(f"PowerShell command timed out after {timeout_sec}s")
            if error_holder:
                self._start()
                raise error_holder[0]

            return exit_code, "".join(output_lines)


class WarmPowerShellPool:
    """温热 PowerShell 池：默认 2~4 个常驻进程 + 可选 session_id 粘性会话。"""

    def __init__(self, pool_size: int = 3):
        self.shell_exe = shutil.which("pwsh") or shutil.which("powershell") or "powershell.exe"
        self.pool_size = max(2, min(pool_size, 4))
        self._pool: queue.Queue = queue.Queue()
        self._sticky: dict[str, _WarmPsSession] = {}
        self._sticky_lock = threading.Lock()
        for _ in range(self.pool_size):
            self._pool.put(_WarmPsSession(self.shell_exe))

    MAX_STICKY_SESSIONS = 8

    def _evict_sticky_locked(self) -> None:
        """超过上限时按最久未使用顺序关闭旧会话，防止常驻 PowerShell 无限增长。"""
        while len(self._sticky) >= self.MAX_STICKY_SESSIONS:
            oldest_id = next(iter(self._sticky))
            old = self._sticky.pop(oldest_id)
            try:
                old.close()
            except Exception:
                pass

    def execute(
        self,
        command: str,
        cwd: str | None = None,
        timeout_sec: float = 30.0,
        session_id: str | None = None,
        max_chars: int = 16000,
    ) -> dict[str, Any]:
        if session_id:
            with self._sticky_lock:
                sess = self._sticky.get(session_id)
                if sess is None:
                    self._evict_sticky_locked()
                    sess = _WarmPsSession(self.shell_exe)
                    self._sticky[session_id] = sess
            code, out = sess.run(command, cwd=cwd, timeout_sec=timeout_sec)
        else:
            sess = self._pool.get()
            try:
                code, out = sess.run(command, cwd=cwd, timeout_sec=timeout_sec)
            finally:
                self._pool.put(sess)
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
        # Windows 上优先走温热 PowerShell 池；池不可用/异常时回退一次性进程。
        if os.name == "nt":
            try:
                pooled = get_warm_ps_pool().execute(
                    command=cmd,
                    cwd=work_dir,
                    timeout_sec=float(safe_timeout),
                    session_id=(session_id or None),
                    max_chars=16000,
                )
                return {
                    "ok": bool(pooled.get("ok")),
                    "returncode": int(pooled.get("exit_code", 1)),
                    "shell": "powershell",
                    "cwd": work_dir,
                    "stdout": pooled.get("output", ""),
                    "stderr": "",
                    "truncated": bool(pooled.get("truncated", False)),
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
            except Exception:
                pass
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
        with open(p, "rb") as f:
            raw = f.read()
        revision = compute_file_revision(str(p), raw)
        newline_style = detect_newline_style(raw)
        text = raw.decode("utf-8", errors="replace").replace("\r\n", "\n")
        all_lines = text.splitlines()
        total = len(all_lines)
        s_line = max(1, int(start_line or 1))
        n = max(1, min(int(max_lines or 200), 2000))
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


def act_edit_text(
    path: str,
    old_text: str,
    new_text: str,
    replace_all: bool = False,
    expected_revision: str | None = None,
) -> dict[str, Any]:
    if not old_text:
        return {"ok": False, "error": "old_text cannot be empty"}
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
        old_norm = old_text.replace("\r\n", "\n")
        new_norm = new_text.replace("\r\n", "\n")
        count = original.count(old_norm)
        if count == 0:
            return {"ok": False, "error": "old_text not found in file"}
        if not replace_all and count > 1:
            return {"ok": False, "error": f"old_text matched {count} places; pass replace_all=true or provide more context"}
        updated = original.replace(old_norm, new_norm) if replace_all else original.replace(old_norm, new_norm, 1)
        updated_bytes = updated.replace("\n", nl).encode("utf-8")
        with open(p, "wb") as f:
            f.write(updated_bytes)
        diff_text = ""
        try:
            import difflib
            diff_lines = list(difflib.unified_diff(
                original.splitlines(keepends=True), updated.splitlines(keepends=True),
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
            "replacements": count if replace_all else 1,
            "diff": diff_text,
        }
    except Exception as exc:
        return {"ok": False, "error": str(exc)}


_HUNK_HEADER_RE = re.compile(r"^@@ -(\d+)(?:,(\d+))? \+(\d+)(?:,(\d+))? @@")


def _apply_hunks_to_lines(orig_lines: list[str], hunks: list[list[str]]) -> list[str]:
    result = list(orig_lines)
    offset = 0
    for hunk in hunks:
        m = _HUNK_HEADER_RE.match(hunk[0])
        if not m:
            raise ValueError(f"invalid hunk header: {hunk[0]}")
        old_start = int(m.group(1))
        idx = max(0, old_start - 1 + offset)
        new_block: list[str] = []
        scan = idx
        for raw_line in hunk[1:]:
            if not raw_line:
                continue
            tag, content = raw_line[0], raw_line[1:]
            if tag == " ":
                if scan >= len(result) or result[scan] != content:
                    raise ValueError(f"context mismatch at line {scan + 1}")
                new_block.append(result[scan]); scan += 1
            elif tag == "-":
                if scan >= len(result) or result[scan] != content:
                    raise ValueError(f"deletion mismatch at line {scan + 1}")
                scan += 1
            elif tag == "+":
                new_block.append(content)
            elif tag == "\\":
                continue
        result[idx:scan] = new_block
        offset += len(new_block) - (scan - idx)
    return result


def act_apply_patch(
    patch_text: str,
    root: str = ".",
    expected_revisions: dict[str, str] | None = None,
) -> dict[str, Any]:
    """标准 Unified Diff 批量多处/多文件修改：先全量内存校验，全部通过后再统一落盘。"""
    expected_revisions = expected_revisions or {}
    lines = patch_text.replace("\r\n", "\n").splitlines()
    file_patches: list[tuple[str, list[list[str]]]] = []
    i = 0
    while i < len(lines):
        if lines[i].startswith("--- ") and i + 1 < len(lines) and lines[i + 1].startswith("+++ "):
            target = lines[i + 1][4:].strip().split("\t")[0]
            rel = target[2:] if target.startswith("b/") else target
            i += 2
            hunks: list[list[str]] = []
            while i < len(lines) and not lines[i].startswith("--- "):
                if lines[i].startswith("@@ "):
                    h = [lines[i]]; i += 1
                    while i < len(lines) and not lines[i].startswith("@@ ") and not lines[i].startswith("--- "):
                        h.append(lines[i]); i += 1
                    hunks.append(h)
                else:
                    i += 1
            file_patches.append((rel, hunks))
        else:
            i += 1
    if not file_patches:
        return {"ok": False, "error": "no valid unified diff file patches found"}

    staged: list[tuple[str, bytes, str]] = []
    for rel, hunks in file_patches:
        full = os.path.normpath(os.path.join(root, rel))
        if not os.path.isfile(full):
            return {"ok": False, "error": f"patch target not found: {full}"}
        with open(full, "rb") as f:
            raw = f.read()
        cur_rev = compute_file_revision(full, raw)
        exp = expected_revisions.get(rel) or expected_revisions.get(full)
        if exp and exp != cur_rev:
            return {"ok": False, "error": f"revision mismatch on {rel}", "expected_revision": exp, "current_revision": cur_rev}
        nl = detect_newline_style(raw)
        orig_text = raw.decode("utf-8", errors="replace").replace("\r\n", "\n")
        ends_nl = orig_text.endswith("\n")
        orig_lines = orig_text.splitlines()
        try:
            new_lines = _apply_hunks_to_lines(orig_lines, hunks)
        except ValueError as ve:
            return {"ok": False, "error": f"patch failed on {rel}: {ve}"}
        joined = "\n".join(new_lines) + ("\n" if ends_nl else "")
        staged.append((full, joined.replace("\n", nl).encode("utf-8"), rel))

    updated = []
    for full, data, rel in staged:
        with open(full, "wb") as f:
            f.write(data)
        updated.append({"path": rel, "revision": compute_file_revision(full, data)})
    return {"ok": True, "updated_files": updated}


DEFAULT_IGNORE_DIRS = {
    ".git",
    "node_modules",
    "build",
    ".gradle",
    "__pycache__",
    "dist",
    "target",
}


def act_grep(
    path: str,
    pattern: str,
    glob_filter: str = "*",
    regex: bool = False,
    max_matches: int = 80,
) -> dict[str, Any]:
    if not pattern:
        return {"ok": False, "error": "pattern cannot be empty"}
    root = Path(os.path.expanduser(path or "."))
    if not root.exists():
        return {"ok": False, "error": f"path not found: {path}"}
    limit = max(1, min(int(max_matches or 80), 2000))
    try:
        rg_bin = shutil.which("rg")
        if rg_bin:
            cmd = [rg_bin, "--line-number", "--no-heading", "--color", "never", "--max-count", str(limit)]
            if not regex:
                cmd.append("-F")  # 与原来的子串语义一致（regex=False 时不是正则）
            if glob_filter and glob_filter != "*":
                cmd.extend(["--glob", glob_filter])
            for d in DEFAULT_IGNORE_DIRS:
                cmd.extend(["--glob", f"!{d}/**"])
            cmd.extend(["--", pattern, str(root)])
            proc = subprocess.run(cmd, capture_output=True, text=True, encoding="utf-8", errors="replace", timeout=20)
            matches: list[dict[str, Any]] = []
            truncated = False
            for line in (proc.stdout or "").splitlines():
                m = re.match(r"^(.+?):(\d+):(.*)$", line)
                if not m:
                    continue
                if len(matches) >= limit:
                    truncated = True
                    break
                matches.append({"file": m.group(1), "line": int(m.group(2)), "text": m.group(3)[:300]})
            return {"ok": True, "engine": "ripgrep", "truncated": truncated, "count": len(matches), "matches": matches}

        # 降级：Python 遍历（跳过构建目录 + 按修改时间倒序）
        compiled = re.compile(pattern) if regex else None
        matches = []
        candidates: list[tuple[float, Path]] = []
        if root.is_file():
            candidates.append((root.stat().st_mtime, root))
        else:
            for dirpath, dirnames, filenames in os.walk(root):
                dirnames[:] = [d for d in dirnames if d not in DEFAULT_IGNORE_DIRS]
                for fname in filenames:
                    if glob_filter and glob_filter != "*" and not fnmatch.fnmatch(fname, glob_filter):
                        continue
                    fp = Path(dirpath) / fname
                    try:
                        candidates.append((fp.stat().st_mtime, fp))
                    except OSError:
                        continue
        candidates.sort(key=lambda x: x[0], reverse=True)
        for _, fp in candidates:
            if len(matches) >= limit:
                break
            try:
                if fp.stat().st_size > 2 * 1024 * 1024:
                    continue
                lines = fp.read_text(encoding="utf-8", errors="ignore").splitlines()
            except Exception:
                continue
            for idx, line in enumerate(lines, start=1):
                hit = bool(compiled.search(line)) if compiled else (pattern in line)
                if hit:
                    matches.append({"file": str(fp), "line": idx, "text": line[:300]})
                    if len(matches) >= limit:
                        break
        return {"ok": True, "engine": "python_fallback", "truncated": len(matches) >= limit, "count": len(matches), "matches": matches}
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
        parts.append("1..50 | ForEach-Object { $wsh.SendKeys([char]173) }")
    elif mute is False:
        parts.append("$wsh.SendKeys([char]173)")
    if level is not None:
        clamped = max(0, min(100, int(level)))
        steps = max(0, min(50, round(clamped / 2)))
        parts.append("1..50 | ForEach-Object { $wsh.SendKeys([char]174) }")
        if steps > 0:
            parts.append(f"1..{steps} | ForEach-Object {{ $wsh.SendKeys([char]175) }}")
    ok, _, out, err = _run_powershell("; ".join(parts), timeout=10)
    return {"ok": ok, "level": level, "mute": mute, "error": None if ok else (err or out)}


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
