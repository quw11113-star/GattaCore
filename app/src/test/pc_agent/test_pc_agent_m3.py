"""M3 tests: Windows ConPTY integration, /bg_wait cursor streaming, DPI screenshot, clipboard restore, and audit."""

from __future__ import annotations

import http.client
import json
import os
import subprocess
import sys
import tempfile
import threading
import time
import unittest
from http.server import ThreadingHTTPServer
from pathlib import Path
from unittest import mock

PC_AGENT_DIR = Path(__file__).resolve().parents[2] / "main" / "assets" / "pc-agent"
if str(PC_AGENT_DIR) not in sys.path:
    sys.path.insert(0, str(PC_AGENT_DIR))

_TEST_CFG_TMP = tempfile.TemporaryDirectory(prefix="gatta_pc_agent_m3_")
os.environ["GB_PC_CONFIG_DIR"] = _TEST_CFG_TMP.name

import pc_agent  # noqa: E402
import pty_layer  # noqa: E402


def tearDownModule() -> None:
    _TEST_CFG_TMP.cleanup()


class TestAnsiStrip(unittest.TestCase):
    def test_strip_ansi_codes(self) -> None:
        raw = "\x1b]0;Window Title\x07\x1b[32mPASS\x1b[0m\r\nline2\x1b[2K\r"
        self.assertEqual(pty_layer.strip_ansi_codes(raw), "PASS\nline2")


@unittest.skipUnless(pty_layer.is_conpty_available(), "ConPTY not available on this host")
class TestRealConPty(unittest.TestCase):
    def setUp(self) -> None:
        self._created: list[str] = []

    def tearDown(self) -> None:
        for sid in self._created:
            pty_layer.pty_kill(sid)

    def test_interactive_python_input_and_exit_eof(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            script_path = Path(tmp) / "echo_pty.py"
            script_path.write_text(
                "print('PROMPT>', flush=True)\n"
                "s = input()\n"
                "print('ECHO:' + s, flush=True)\n",
                encoding="utf-8",
            )
            cmd = f'"{sys.executable}" -u "{script_path}"'
            res = pty_layer.pty_start(cmd=cmd, shell="direct", cols=100, rows=30)
            self.assertTrue(res["ok"], res)
            sid = res["session_id"]
            self._created.append(sid)

            # Wait for PROMPT>
            cursor = 0
            collected = ""
            deadline = time.monotonic() + 8.0
            while time.monotonic() < deadline and "PROMPT>" not in collected:
                r = pty_layer.pty_read(sid, cursor=cursor, wait_sec=1.5)
                self.assertTrue(r["ok"], r)
                collected += r["content"]
                cursor = r["next_cursor"]
            self.assertIn("PROMPT>", collected)

            # Write interactive input
            w = pty_layer.pty_write(sid, data="hello_pty", enter=True)
            self.assertTrue(w["ok"], w)

            # Wait for ECHO and clean EOF exit
            eof = False
            exit_code = None
            deadline = time.monotonic() + 8.0
            while time.monotonic() < deadline and not eof:
                r = pty_layer.pty_read(sid, cursor=cursor, wait_sec=1.5)
                self.assertTrue(r["ok"], r)
                collected += r["content"]
                cursor = r["next_cursor"]
                eof = r["eof"]
                exit_code = r["exit_code"]
            self.assertIn("ECHO:hello_pty", collected)
            self.assertTrue(eof)
            self.assertEqual(exit_code, 0)

    def test_resize_list_ctrl_c_and_kill(self) -> None:
        py = sys.executable
        script = "import time; print('READY', flush=True); time.sleep(30)"
        cmd = f'"{py}" -u -c "{script}"'
        res = pty_layer.pty_start(cmd=cmd, shell="direct", cols=80, rows=24)
        self.assertTrue(res["ok"], res)
        sid = res["session_id"]
        self._created.append(sid)

        rz = pty_layer.pty_resize(sid, cols=132, rows=40)
        self.assertTrue(rz["ok"], rz)
        self.assertEqual(rz["cols"], 132)
        self.assertEqual(rz["rows"], 40)

        lst = pty_layer.pty_list()
        self.assertTrue(lst["ok"])
        self.assertTrue(any(s["session_id"] == sid for s in lst["sessions"]))

        # Send Ctrl+C then kill to guarantee cleanup
        pty_layer.pty_write(sid, ctrl_c=True)
        k = pty_layer.pty_kill(sid)
        self.assertTrue(k["ok"], k)
        self._created.remove(sid)


class TestBgWaitCursorAndGuiHelpers(unittest.TestCase):
    def test_bg_wait_byte_offset_incremental_no_duplicates(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            old_log_dir = pc_agent.LOG_DIR
            pc_agent.LOG_DIR = Path(tmp)
            try:
                py = sys.executable
                cmd = f'& "{py}" -u -c "import time; print(\'FIRST\', flush=True); time.sleep(0.3); print(\'SECOND\', flush=True)"'
                job = pc_agent._start_bg_job(cmd=cmd, shell="powershell")
                self.assertTrue(job["ok"], job)
                jid = job["job_id"]

                w1 = pc_agent._bg_wait(jid, timeout_sec=5, byte_offset=0)
                self.assertTrue(w1["ok"], w1)
                self.assertIn("FIRST", w1["content"])
                self.assertIn("SECOND", w1["content"])
                self.assertTrue(w1["eof"])

                # Reading again from next_offset returns empty string with no duplicate lines
                w2 = pc_agent._bg_wait(jid, timeout_sec=1, byte_offset=w1["next_offset"])
                self.assertTrue(w2["ok"])
                self.assertEqual(w2["content"], "")
                self.assertTrue(w2["eof"])
            finally:
                pc_agent.LOG_DIR = old_log_dir

    def test_screenshot_dpi_jpeg_and_clipboard_restore_and_mouse_scale(self) -> None:
        def fake_ps_run(cmd, **kwargs):
            ps_text = cmd[-1]
            self.assertIn("SetProcessDpiAwarenessContext", ps_text)
            self.assertIn("image/jpeg", ps_text)
            # Create a dummy shot file matching LOG_DIR pattern
            for f in pc_agent.LOG_DIR.glob("shot_*.jpg"):
                pass
            return subprocess.CompletedProcess(cmd, 0, stdout="DIM:1600,900,3200,1800\n", stderr="")

        with (
            mock.patch.object(pc_agent.subprocess, "run", side_effect=fake_ps_run),
            mock.patch.object(Path, "exists", return_value=True),
            mock.patch.object(Path, "read_bytes", return_value=b"\xff\xd8\xff\xe0dummy"),
        ):
            shot = pc_agent._take_screenshot(max_edge=1600, quality=80, fmt="jpeg")
        self.assertTrue(shot["ok"], shot)
        self.assertEqual(shot["format"], "jpeg")
        self.assertEqual(shot["width"], 1600)
        self.assertEqual(shot["height"], 900)
        self.assertEqual(shot["phys_width"], 3200)
        self.assertEqual(shot["phys_height"], 1800)

        with mock.patch.object(
            pc_agent.subprocess, "run", return_value=subprocess.CompletedProcess([], 0, stdout="", stderr="")
        ) as mock_run:
            kr = pc_agent._send_keys(text="hello")
        self.assertTrue(kr["ok"])
        ps_keys = mock_run.call_args[0][0][-1]
        self.assertIn("$oldClip = Get-Clipboard", ps_keys)
        self.assertIn("Set-Clipboard -Value $oldClip", ps_keys)

        # Mouse coordinate scaling from 1600x900 to 3200x1800
        fake_user32 = mock.MagicMock()
        fake_user32.GetSystemMetrics.side_effect = lambda idx: 3200 if idx == 0 else 1800
        with (
            mock.patch.object(pc_agent, "_ensure_dpi_aware"),
            mock.patch.object(pc_agent.ctypes, "windll") as mock_windll,
        ):
            mock_windll.user32 = fake_user32
            mr = pc_agent._mouse_op(action="move", x=800, y=450, from_width=1600, from_height=900)
        self.assertTrue(mr["ok"])
        self.assertEqual(mr["x"], 1600)
        self.assertEqual(mr["y"], 900)
        fake_user32.SetCursorPos.assert_called_once_with(1600, 900)


class TestPtyHttpAndAudit(unittest.TestCase):
    def setUp(self) -> None:
        self._tmp = tempfile.TemporaryDirectory()
        self.old_audit = pc_agent.AUDIT_LOG
        self.audit_file = Path(self._tmp.name) / "audit.log"
        pc_agent.AUDIT_LOG = self.audit_file
        self.old_token = pc_agent.AUTH_TOKEN
        self.token = "tok-m3"
        pc_agent.AUTH_TOKEN = self.token
        self.server = ThreadingHTTPServer(("127.0.0.1", 0), pc_agent.AgentHandler)
        self.port = self.server.server_address[1]
        self.thread = threading.Thread(target=self.server.serve_forever, daemon=True)
        self.thread.start()

    def tearDown(self) -> None:
        self.server.shutdown()
        self.server.server_close()
        self.thread.join(timeout=3)
        pc_agent.AUDIT_LOG = self.old_audit
        pc_agent.AUTH_TOKEN = self.old_token
        self._tmp.cleanup()

    def _req(self, method: str, path: str, body: bytes = b"") -> tuple[int, dict]:
        conn = http.client.HTTPConnection("127.0.0.1", self.port, timeout=5)
        try:
            headers = {"Authorization": f"Bearer {self.token}", "Connection": "close"}
            if method == "POST":
                headers["Content-Type"] = "application/json"
            conn.request(method, path, body=body, headers=headers)
            resp = conn.getresponse()
            return resp.status, json.loads(resp.read().decode("utf-8"))
        finally:
            conn.close()

    def test_pty_http_routes_and_write_redaction(self) -> None:
        secret = "MY_PTY_PASSWORD_98765"
        with (
            mock.patch.object(pc_agent, "pty_start", return_value={"ok": True, "session_id": "pty_1"}),
            mock.patch.object(pc_agent, "pty_write", return_value={"ok": True, "bytes_written": len(secret)}),
            mock.patch.object(pc_agent, "pty_read", return_value={"ok": True, "content": "hi", "next_cursor": 2, "eof": False}),
            mock.patch.object(pc_agent, "pty_resize", return_value={"ok": True}),
            mock.patch.object(pc_agent, "pty_list", return_value={"ok": True, "sessions": []}),
            mock.patch.object(pc_agent, "pty_kill", return_value={"ok": True}),
        ):
            self.assertEqual(self._req("POST", "/pty_start", json.dumps({"cmd": "python"}).encode())[0], 200)
            self.assertEqual(self._req("POST", "/pty_write", json.dumps({"session_id": "pty_1", "data": secret, "enter": True}).encode())[0], 200)
            self.assertEqual(self._req("GET", "/pty_read?session_id=pty_1&cursor=0")[0], 200)
            self.assertEqual(self._req("POST", "/pty_resize", json.dumps({"session_id": "pty_1", "cols": 100, "rows": 30}).encode())[0], 200)
            self.assertEqual(self._req("GET", "/pty_list")[0], 200)
            self.assertEqual(self._req("POST", "/pty_kill", json.dumps({"session_id": "pty_1"}).encode())[0], 200)

        raw = self.audit_file.read_text(encoding="utf-8")
        self.assertNotIn(secret, raw)
        recs = [json.loads(line) for line in raw.splitlines() if line.strip()]
        events = [r["event"] for r in recs]
        self.assertIn("pty_start", events)
        self.assertIn("pty_write", events)
        self.assertIn("pty_kill", events)
        wr = [r for r in recs if r["event"] == "pty_write"][0]
        self.assertEqual(wr["data_len"], len(secret))


if __name__ == "__main__":
    unittest.main()
