"""
Gatta Core PC Agent · Windows ConPTY 伪终端层（纯 Python 标准库 + ctypes）
支持：pty_start / pty_write / pty_read / pty_resize / pty_list / pty_kill。
"""

from __future__ import annotations

import ctypes
import ctypes.wintypes as wintypes
import os
import re
import secrets
import shutil
import subprocess
import threading
import time
from pathlib import Path
from typing import Any

from act_layer import CREATE_NO_WINDOW, _default_cwd, smart_truncate_output

_ANSI_OSC_RE = re.compile(r"\x1b\][^\x07\x1b]*(?:\x07|\x1b\\)")
_ANSI_CSI_RE = re.compile(r"\x1b\[[0-?]*[ -/]*[@-~]")
_ANSI_ESC_RE = re.compile(r"\x1b[@-Z\\-_]")

MAX_PTY_SESSIONS = 8
MAX_BUFFER_BYTES = 2 * 1024 * 1024
IDLE_TIMEOUT_SEC = 1800

_PROC_THREAD_ATTRIBUTE_PSEUDOCONSOLE = 0x00020016
_EXTENDED_STARTUPINFO_PRESENT = 0x00080000
_CREATE_UNICODE_ENVIRONMENT = 0x00000400
_INFINITE = 0xFFFFFFFF
_INVALID_HANDLE_VALUE = ctypes.c_void_p(-1).value


def strip_ansi_codes(text: str) -> str:
    """移除终端 ANSI 转义序列并统一换行为 LF，降低模型上下文 Token 消耗。"""
    if not text:
        return ""
    cleaned = _ANSI_OSC_RE.sub("", text)
    cleaned = _ANSI_CSI_RE.sub("", cleaned)
    cleaned = _ANSI_ESC_RE.sub("", cleaned)
    return cleaned.replace("\r\n", "\n").replace("\r", "")


class _COORD(ctypes.Structure):
    _fields_ = [("X", ctypes.c_short), ("Y", ctypes.c_short)]


class _STARTUPINFOW(ctypes.Structure):
    _fields_ = [
        ("cb", wintypes.DWORD),
        ("lpReserved", wintypes.LPWSTR),
        ("lpDesktop", wintypes.LPWSTR),
        ("lpTitle", wintypes.LPWSTR),
        ("dwX", wintypes.DWORD),
        ("dwY", wintypes.DWORD),
        ("dwXSize", wintypes.DWORD),
        ("dwYSize", wintypes.DWORD),
        ("dwXCountChars", wintypes.DWORD),
        ("dwYCountChars", wintypes.DWORD),
        ("dwFillAttribute", wintypes.DWORD),
        ("dwFlags", wintypes.DWORD),
        ("wShowWindow", wintypes.WORD),
        ("cbReserved2", wintypes.WORD),
        ("lpReserved2", ctypes.POINTER(wintypes.BYTE)),
        ("hStdInput", wintypes.HANDLE),
        ("hStdOutput", wintypes.HANDLE),
        ("hStdError", wintypes.HANDLE),
    ]


class _STARTUPINFOEXW(ctypes.Structure):
    _fields_ = [
        ("StartupInfo", _STARTUPINFOW),
        ("lpAttributeList", ctypes.c_void_p),
    ]


class _PROCESS_INFORMATION(ctypes.Structure):
    _fields_ = [
        ("hProcess", wintypes.HANDLE),
        ("hThread", wintypes.HANDLE),
        ("dwProcessId", wintypes.DWORD),
        ("dwThreadId", wintypes.DWORD),
    ]


class _SECURITY_ATTRIBUTES(ctypes.Structure):
    _fields_ = [
        ("nLength", wintypes.DWORD),
        ("lpSecurityDescriptor", ctypes.c_void_p),
        ("bInheritHandle", wintypes.BOOL),
    ]


_kernel32 = ctypes.WinDLL("kernel32", use_last_error=True) if os.name == "nt" else None


def _pack_coord(cols: int, rows: int) -> wintypes.DWORD:
    """将 COORD{X=cols, Y=rows} 打包为 32 位值，规避 x64 ctypes 结构体按值传参差异。"""
    c = max(20, min(int(cols or 120), 400)) & 0xFFFF
    r = max(5, min(int(rows or 36), 200)) & 0xFFFF
    return wintypes.DWORD((r << 16) | c)


def is_conpty_available() -> bool:
    return (
        os.name == "nt"
        and _kernel32 is not None
        and hasattr(_kernel32, "CreatePseudoConsole")
        and hasattr(_kernel32, "ResizePseudoConsole")
        and hasattr(_kernel32, "ClosePseudoConsole")
    )


if _kernel32 is not None:
    _kernel32.CreatePipe.argtypes = [
        ctypes.POINTER(wintypes.HANDLE),
        ctypes.POINTER(wintypes.HANDLE),
        ctypes.POINTER(_SECURITY_ATTRIBUTES),
        wintypes.DWORD,
    ]
    _kernel32.CreatePipe.restype = wintypes.BOOL

    _kernel32.CloseHandle.argtypes = [wintypes.HANDLE]
    _kernel32.CloseHandle.restype = wintypes.BOOL

    _kernel32.ReadFile.argtypes = [
        wintypes.HANDLE,
        ctypes.c_void_p,
        wintypes.DWORD,
        ctypes.POINTER(wintypes.DWORD),
        ctypes.c_void_p,
    ]
    _kernel32.ReadFile.restype = wintypes.BOOL

    _kernel32.WriteFile.argtypes = [
        wintypes.HANDLE,
        ctypes.c_void_p,
        wintypes.DWORD,
        ctypes.POINTER(wintypes.DWORD),
        ctypes.c_void_p,
    ]
    _kernel32.WriteFile.restype = wintypes.BOOL

    _kernel32.WaitForSingleObject.argtypes = [wintypes.HANDLE, wintypes.DWORD]
    _kernel32.WaitForSingleObject.restype = wintypes.DWORD

    _kernel32.GetExitCodeProcess.argtypes = [wintypes.HANDLE, ctypes.POINTER(wintypes.DWORD)]
    _kernel32.GetExitCodeProcess.restype = wintypes.BOOL

    _kernel32.InitializeProcThreadAttributeList.argtypes = [
        ctypes.c_void_p,
        wintypes.DWORD,
        wintypes.DWORD,
        ctypes.POINTER(ctypes.c_size_t),
    ]
    _kernel32.InitializeProcThreadAttributeList.restype = wintypes.BOOL

    _kernel32.UpdateProcThreadAttribute.argtypes = [
        ctypes.c_void_p,
        wintypes.DWORD,
        ctypes.c_size_t,
        ctypes.c_void_p,
        ctypes.c_size_t,
        ctypes.c_void_p,
        ctypes.c_void_p,
    ]
    _kernel32.UpdateProcThreadAttribute.restype = wintypes.BOOL

    _kernel32.DeleteProcThreadAttributeList.argtypes = [ctypes.c_void_p]
    _kernel32.DeleteProcThreadAttributeList.restype = None

    _kernel32.CreateProcessW.argtypes = [
        wintypes.LPCWSTR,
        wintypes.LPWSTR,
        ctypes.c_void_p,
        ctypes.c_void_p,
        wintypes.BOOL,
        wintypes.DWORD,
        ctypes.c_void_p,
        wintypes.LPCWSTR,
        ctypes.POINTER(_STARTUPINFOEXW),
        ctypes.POINTER(_PROCESS_INFORMATION),
    ]
    _kernel32.CreateProcessW.restype = wintypes.BOOL

    if hasattr(_kernel32, "CreatePseudoConsole"):
        _kernel32.CreatePseudoConsole.argtypes = [
            wintypes.DWORD,
            wintypes.HANDLE,
            wintypes.HANDLE,
            wintypes.DWORD,
            ctypes.POINTER(wintypes.HANDLE),
        ]
        _kernel32.CreatePseudoConsole.restype = ctypes.c_long

        _kernel32.ResizePseudoConsole.argtypes = [wintypes.HANDLE, wintypes.DWORD]
        _kernel32.ResizePseudoConsole.restype = ctypes.c_long

        _kernel32.ClosePseudoConsole.argtypes = [wintypes.HANDLE]
        _kernel32.ClosePseudoConsole.restype = None


def _safe_close_handle(handle: int | None) -> None:
    if _kernel32 is None or not handle or handle == _INVALID_HANDLE_VALUE:
        return
    try:
        _kernel32.CloseHandle(wintypes.HANDLE(handle))
    except Exception:
        pass


def _build_command_line(cmd: str, shell: str) -> str:
    sh = (shell or "powershell").strip().lower()
    clean_cmd = (cmd or "").strip()
    if sh == "direct" and clean_cmd:
        return clean_cmd
    if sh == "cmd":
        cmd_exe = shutil.which("cmd.exe") or "cmd.exe"
        return f'"{cmd_exe}" /c {clean_cmd}' if clean_cmd else f'"{cmd_exe}"'
    ps_exe = shutil.which("pwsh") or shutil.which("powershell") or "powershell.exe"
    if not clean_cmd:
        return f'"{ps_exe}" -NoLogo -NoProfile'
    escaped = clean_cmd.replace('"', '\\"')
    return f'"{ps_exe}" -NoLogo -NoProfile -ExecutionPolicy Bypass -Command "{escaped}"'


class _ConPtySession:
    def __init__(self, session_id: str, cmd_line: str, cwd: str, cols: int, rows: int) -> None:
        assert _kernel32 is not None
        self.session_id = session_id
        self.cmd_line = cmd_line
        self.cwd = cwd
        self.cols = max(20, min(int(cols or 120), 400))
        self.rows = max(5, min(int(rows or 36), 200))
        self.started_at = time.time()
        self.last_used = self.started_at
        self.finished_at: float | None = None
        self.exit_code: int | None = None
        self.exited = False
        self.reader_eof = False
        self.pid = 0

        self._cond = threading.Condition()
        self._buf = bytearray()
        self._base_offset = 0
        self._total_offset = 0
        self._closed = False
        self._write_lock = threading.Lock()

        self._hpc: int | None = None
        self._h_in_write: int | None = None
        self._h_out_read: int | None = None
        self._h_process: int | None = None

        h_in_read = wintypes.HANDLE()
        h_in_write = wintypes.HANDLE()
        h_out_read = wintypes.HANDLE()
        h_out_write = wintypes.HANDLE()
        attr_buf = None
        attr_initialized = False

        try:
            sa = _SECURITY_ATTRIBUTES(ctypes.sizeof(_SECURITY_ATTRIBUTES), None, False)
            if not _kernel32.CreatePipe(ctypes.byref(h_in_read), ctypes.byref(h_in_write), ctypes.byref(sa), 0):
                raise OSError(f"CreatePipe(in) failed: {ctypes.get_last_error()}")
            self._h_in_write = h_in_write.value
            if not _kernel32.CreatePipe(ctypes.byref(h_out_read), ctypes.byref(h_out_write), ctypes.byref(sa), 0):
                raise OSError(f"CreatePipe(out) failed: {ctypes.get_last_error()}")
            self._h_out_read = h_out_read.value

            hpc = wintypes.HANDLE()
            hr = _kernel32.CreatePseudoConsole(
                _pack_coord(self.cols, self.rows),
                h_in_read,
                h_out_write,
                0,
                ctypes.byref(hpc),
            )
            if hr != 0:
                raise OSError(f"CreatePseudoConsole failed: HRESULT 0x{hr & 0xFFFFFFFF:08X}")
            self._hpc = hpc.value

            # Attribute list setup
            attr_size = ctypes.c_size_t(0)
            _kernel32.InitializeProcThreadAttributeList(None, 1, 0, ctypes.byref(attr_size))
            attr_buf = ctypes.create_string_buffer(attr_size.value)
            if not _kernel32.InitializeProcThreadAttributeList(attr_buf, 1, 0, ctypes.byref(attr_size)):
                raise OSError(f"InitializeProcThreadAttributeList failed: {ctypes.get_last_error()}")
            attr_initialized = True

            # CRITICAL Win32 contract: lpValue is the HPCON handle value itself, NOT pointer to it.
            if not _kernel32.UpdateProcThreadAttribute(
                attr_buf,
                0,
                _PROC_THREAD_ATTRIBUTE_PSEUDOCONSOLE,
                ctypes.c_void_p(self._hpc),
                ctypes.sizeof(ctypes.c_void_p),
                None,
                None,
            ):
                raise OSError(f"UpdateProcThreadAttribute failed: {ctypes.get_last_error()}")

            si_ex = _STARTUPINFOEXW()
            si_ex.StartupInfo.cb = ctypes.sizeof(_STARTUPINFOEXW)
            # 当父进程 stdout/stderr 本身是管道时，必须设置 STARTF_USESTDHANDLES（句柄保持空），
            # 否则 Windows 子进程会回退继承父进程管道，而不是走 ConPTY 伪终端输出。
            si_ex.StartupInfo.dwFlags = 0x00000100  # STARTF_USESTDHANDLES
            si_ex.lpAttributeList = ctypes.addressof(attr_buf)
            pi = _PROCESS_INFORMATION()

            cmd_buf = ctypes.create_unicode_buffer(cmd_line)
            ok = _kernel32.CreateProcessW(
                None,
                cmd_buf,
                None,
                None,
                False,
                _EXTENDED_STARTUPINFO_PRESENT | _CREATE_UNICODE_ENVIRONMENT,
                None,
                cwd,
                ctypes.byref(si_ex),
                ctypes.byref(pi),
            )
            if not ok:
                raise OSError(f"CreateProcessW failed: {ctypes.get_last_error()}")

            self.pid = int(pi.dwProcessId)
            self._h_process = pi.hProcess
            _safe_close_handle(pi.hThread)

            # Close child-side pipe ends in parent immediately so ReadFile observes EOF on exit.
            _safe_close_handle(h_in_read.value)
            h_in_read = wintypes.HANDLE()
            _safe_close_handle(h_out_write.value)
            h_out_write = wintypes.HANDLE()
        except Exception:
            _safe_close_handle(h_in_read.value)
            _safe_close_handle(h_out_write.value)
            self.kill()
            raise
        finally:
            if attr_initialized and attr_buf is not None:
                _kernel32.DeleteProcThreadAttributeList(attr_buf)

        self._reader_thread = threading.Thread(target=self._reader_loop, daemon=True)
        self._waiter_thread = threading.Thread(target=self._waiter_loop, daemon=True)
        self._reader_thread.start()
        self._waiter_thread.start()

    def _reader_loop(self) -> None:
        assert _kernel32 is not None
        buf = ctypes.create_string_buffer(4096)
        read_bytes = wintypes.DWORD(0)
        try:
            while True:
                h_out = self._h_out_read
                if not h_out:
                    break
                ok = _kernel32.ReadFile(
                    wintypes.HANDLE(h_out),
                    buf,
                    4096,
                    ctypes.byref(read_bytes),
                    None,
                )
                if not ok or read_bytes.value == 0:
                    break
                chunk = buf.raw[: read_bytes.value]
                with self._cond:
                    self._buf.extend(chunk)
                    self._total_offset += len(chunk)
                    if len(self._buf) > MAX_BUFFER_BYTES:
                        drop = len(self._buf) - MAX_BUFFER_BYTES
                        del self._buf[:drop]
                        self._base_offset += drop
                    self._cond.notify_all()
        finally:
            h_out_to_close = None
            with self._write_lock:
                if self._closed and self._h_out_read:
                    h_out_to_close = self._h_out_read
                    self._h_out_read = None
            _safe_close_handle(h_out_to_close)
            with self._cond:
                self.reader_eof = True
                self._cond.notify_all()

    def _waiter_loop(self) -> None:
        assert _kernel32 is not None
        h_proc = self._h_process
        code: int | None = None
        if h_proc:
            _kernel32.WaitForSingleObject(wintypes.HANDLE(h_proc), _INFINITE)
            exit_dw = wintypes.DWORD(0)
            if _kernel32.GetExitCodeProcess(wintypes.HANDLE(h_proc), ctypes.byref(exit_dw)):
                code = int(exit_dw.value)
        with self._cond:
            self.exit_code = code
            self.exited = True
            self.finished_at = time.time()
            self._cond.notify_all()
        self._close_conpty_and_proc()

    def _close_conpty_and_proc(self) -> None:
        if _kernel32 is None:
            return
        with self._write_lock:
            if self._closed:
                return
            self._closed = True
            hpc = self._hpc
            self._hpc = None
            h_in = self._h_in_write
            self._h_in_write = None
            reader_alive = self._reader_thread is not None and self._reader_thread.is_alive()
            h_out = None if reader_alive else self._h_out_read
            if not reader_alive:
                self._h_out_read = None
            h_proc = self._h_process
            self._h_process = None
        if hpc:
            try:
                _kernel32.ClosePseudoConsole(wintypes.HANDLE(hpc))
            except Exception:
                pass
        _safe_close_handle(h_in)
        _safe_close_handle(h_out)
        _safe_close_handle(h_proc)

    def write(self, data: str = "", enter: bool = False, ctrl_c: bool = False) -> dict[str, Any]:
        assert _kernel32 is not None
        self.last_used = time.time()
        payload = bytearray()
        if ctrl_c:
            payload.extend(b"\x03")
        if data:
            payload.extend(data.encode("utf-8"))
        if enter:
            payload.extend(b"\r")
        if not payload:
            return {"ok": True, "session_id": self.session_id, "bytes_written": 0}
        with self._write_lock:
            h_in = self._h_in_write
            if not h_in or self.exited:
                return {"ok": False, "error": "pty session is not running"}
            written = wintypes.DWORD(0)
            raw = bytes(payload)
            ok = _kernel32.WriteFile(
                wintypes.HANDLE(h_in),
                raw,
                len(raw),
                ctypes.byref(written),
                None,
            )
            if not ok:
                return {"ok": False, "error": f"WriteFile failed: {ctypes.get_last_error()}"}
            return {"ok": True, "session_id": self.session_id, "bytes_written": int(written.value)}

    def read(
        self,
        cursor: int = 0,
        wait_sec: float = 2.0,
        max_chars: int = 16000,
        strip_ansi: bool = True,
    ) -> dict[str, Any]:
        self.last_used = time.time()
        req_cursor = max(0, int(cursor or 0))
        timeout = max(0.0, min(float(wait_sec or 0.0), 30.0))
        deadline = time.monotonic() + timeout
        with self._cond:
            while self._total_offset <= req_cursor and not (self.exited and self.reader_eof):
                rem = deadline - time.monotonic()
                if rem <= 0:
                    break
                self._cond.wait(timeout=rem)
            actual_start = max(req_cursor, self._base_offset)
            rel_start = actual_start - self._base_offset
            chunk = bytes(self._buf[rel_start:])
            next_cur = self._total_offset
            exited = self.exited
            exit_code = self.exit_code
            eof = exited and self.reader_eof and next_cur >= self._total_offset

        text = chunk.decode("utf-8", errors="replace")
        if strip_ansi:
            text = strip_ansi_codes(text)
        out_text, truncated = smart_truncate_output(text, max_chars=max(500, min(int(max_chars or 16000), 64000)))
        return {
            "ok": True,
            "session_id": self.session_id,
            "pid": self.pid,
            "status": "exited" if exited else "running",
            "exit_code": exit_code,
            "cursor": actual_start,
            "next_cursor": next_cur,
            "content": out_text,
            "truncated": truncated,
            "eof": eof,
        }

    def resize(self, cols: int = 120, rows: int = 36) -> dict[str, Any]:
        assert _kernel32 is not None
        self.last_used = time.time()
        c = max(20, min(int(cols or 120), 400))
        r = max(5, min(int(rows or 36), 200))
        with self._write_lock:
            hpc = self._hpc
            if not hpc or self.exited:
                return {"ok": False, "error": "pty session is not running"}
            hr = _kernel32.ResizePseudoConsole(wintypes.HANDLE(hpc), _pack_coord(c, r))
            if hr != 0:
                return {"ok": False, "error": f"ResizePseudoConsole failed: 0x{hr & 0xFFFFFFFF:08X}"}
        self.cols = c
        self.rows = r
        return {"ok": True, "session_id": self.session_id, "cols": c, "rows": r}

    def kill(self) -> dict[str, Any]:
        pid = self.pid
        self._close_conpty_and_proc()
        if pid and pid > 0 and not self.exited:
            try:
                subprocess.run(
                    ["taskkill", "/F", "/T", "/PID", str(pid)],
                    stdin=subprocess.DEVNULL,
                    capture_output=True,
                    text=True,
                    encoding="utf-8",
                    errors="replace",
                    timeout=5,
                    creationflags=CREATE_NO_WINDOW,
                )
            except Exception:
                pass
        with self._cond:
            self.exited = True
            if self.finished_at is None:
                self.finished_at = time.time()
            self._cond.notify_all()
        return {"ok": True, "session_id": self.session_id, "pid": pid, "status": "exited"}

    def summary(self) -> dict[str, Any]:
        now = time.time()
        end_t = (self.finished_at or now) if self.exited else now
        return {
            "session_id": self.session_id,
            "pid": self.pid,
            "status": "exited" if self.exited else "running",
            "exit_code": self.exit_code,
            "cols": self.cols,
            "rows": self.rows,
            "cwd": self.cwd,
            "cmd": self.cmd_line[:160],
            "elapsed_sec": round(end_t - self.started_at, 1),
        }


_PTY_SESSIONS: dict[str, _ConPtySession] = {}
_PTY_LOCK = threading.Lock()


def _prune_pty_sessions_locked() -> None:
    now = time.time()
    stale = [
        sid
        for sid, sess in _PTY_SESSIONS.items()
        if (sess.exited and (now - (sess.finished_at or now)) > 300)
        or (not sess.exited and (now - sess.last_used) > IDLE_TIMEOUT_SEC)
    ]
    for sid in stale:
        sess = _PTY_SESSIONS.pop(sid, None)
        if sess is not None:
            try:
                sess.kill()
            except Exception:
                pass
    while len(_PTY_SESSIONS) >= MAX_PTY_SESSIONS:
        oldest_sid = min(_PTY_SESSIONS, key=lambda k: _PTY_SESSIONS[k].last_used)
        sess = _PTY_SESSIONS.pop(oldest_sid, None)
        if sess is not None:
            try:
                sess.kill()
            except Exception:
                pass


def pty_start(
    cmd: str = "",
    cwd: str | None = None,
    cols: int = 120,
    rows: int = 36,
    shell: str = "powershell",
) -> dict[str, Any]:
    if not is_conpty_available():
        return {"ok": False, "error": "Windows ConPTY is not available on this host"}
    work_dir = cwd if (cwd and Path(cwd).exists()) else _default_cwd()
    cmd_line = _build_command_line(cmd, shell)
    session_id = f"pty_{int(time.time() * 1000)}_{secrets.token_hex(3)}"
    try:
        sess = _ConPtySession(session_id, cmd_line, work_dir, cols=cols, rows=rows)
    except Exception as exc:
        return {"ok": False, "error": str(exc)}
    with _PTY_LOCK:
        _prune_pty_sessions_locked()
        _PTY_SESSIONS[session_id] = sess
    return {
        "ok": True,
        "session_id": session_id,
        "pid": sess.pid,
        "cols": sess.cols,
        "rows": sess.rows,
        "cwd": work_dir,
        "status": "running",
    }


def pty_write(session_id: str, data: str = "", enter: bool = False, ctrl_c: bool = False) -> dict[str, Any]:
    with _PTY_LOCK:
        sess = _PTY_SESSIONS.get(session_id)
    if not sess:
        return {"ok": False, "error": f"pty session not found: {session_id}"}
    return sess.write(data=data, enter=enter, ctrl_c=ctrl_c)


def pty_read(
    session_id: str,
    cursor: int = 0,
    wait_sec: float = 2.0,
    max_chars: int = 16000,
    strip_ansi: bool = True,
) -> dict[str, Any]:
    with _PTY_LOCK:
        sess = _PTY_SESSIONS.get(session_id)
    if not sess:
        return {"ok": False, "error": f"pty session not found: {session_id}"}
    return sess.read(cursor=cursor, wait_sec=wait_sec, max_chars=max_chars, strip_ansi=strip_ansi)


def pty_resize(session_id: str, cols: int = 120, rows: int = 36) -> dict[str, Any]:
    with _PTY_LOCK:
        sess = _PTY_SESSIONS.get(session_id)
    if not sess:
        return {"ok": False, "error": f"pty session not found: {session_id}"}
    return sess.resize(cols=cols, rows=rows)


def pty_list() -> dict[str, Any]:
    with _PTY_LOCK:
        items = [sess.summary() for sess in _PTY_SESSIONS.values()]
    return {"ok": True, "count": len(items), "sessions": items}


def pty_kill(session_id: str) -> dict[str, Any]:
    with _PTY_LOCK:
        sess = _PTY_SESSIONS.pop(session_id, None)
    if not sess:
        return {"ok": False, "error": f"pty session not found: {session_id}"}
    return sess.kill()
