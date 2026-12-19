"""M2 unit tests: allowed_roots isolation, full endpoint audit logging, and act_git."""

from __future__ import annotations

import base64
import http.client
import json
import os
import sys
import tempfile
import threading
import unittest
from http.server import ThreadingHTTPServer
from pathlib import Path
from unittest import mock

PC_AGENT_DIR = Path(__file__).resolve().parents[2] / "main" / "assets" / "pc-agent"
if str(PC_AGENT_DIR) not in sys.path:
    sys.path.insert(0, str(PC_AGENT_DIR))

_TEST_CFG_TMP = tempfile.TemporaryDirectory(prefix="gatta_pc_agent_m2_")
os.environ["GB_PC_CONFIG_DIR"] = _TEST_CFG_TMP.name

import act_layer  # noqa: E402
import pc_agent  # noqa: E402


def tearDownModule() -> None:
    _TEST_CFG_TMP.cleanup()


class TestAllowedRoots(unittest.TestCase):
    def setUp(self) -> None:
        self._tmp = tempfile.TemporaryDirectory()
        self.base = Path(self._tmp.name)
        self.allowed = self.base / "workspace"
        self.outside = self.base / "outside"
        self.allowed.mkdir()
        self.outside.mkdir()
        self._old_env = os.environ.get("GB_PC_ALLOWED_ROOTS")
        os.environ["GB_PC_ALLOWED_ROOTS"] = str(self.allowed)

    def tearDown(self) -> None:
        if self._old_env is None:
            os.environ.pop("GB_PC_ALLOWED_ROOTS", None)
        else:
            os.environ["GB_PC_ALLOWED_ROOTS"] = self._old_env
        self._tmp.cleanup()

    def test_write_and_patch_inside_and_outside_allowed_roots(self) -> None:
        inside_file = self.allowed / "ok.txt"
        outside_file = self.outside / "nope.txt"

        r_ok = pc_agent.dispatch_action({
            "action": "write_text",
            "args": {"path": str(inside_file), "text": "hello\n"},
        })
        self.assertTrue(r_ok["ok"], r_ok)

        r_out = pc_agent.dispatch_action({
            "action": "write_text",
            "args": {"path": str(outside_file), "text": "blocked\n"},
        })
        self.assertFalse(r_out["ok"])
        self.assertIn("allowed_roots", r_out["error"])
        self.assertFalse(outside_file.exists())

        # apply_patch attempting to Move outside allowed_roots must abort atomically
        patch_escape = "\n".join([
            "*** Begin Patch",
            "*** Update File: ok.txt",
            f"*** Move to: {outside_file}",
            "@@",
            "-hello",
            "+HACKED",
            "*** End Patch",
        ])
        r_patch = pc_agent.dispatch_action({
            "action": "apply_patch",
            "args": {"root": str(self.allowed), "patch": patch_escape},
        })
        self.assertFalse(r_patch["ok"])
        self.assertIn("allowed_roots", r_patch["error"])
        self.assertEqual(inside_file.read_text(encoding="utf-8"), "hello\n")
        self.assertFalse(outside_file.exists())

        # Empty allowed_roots keeps backward-compatible behavior
        os.environ["GB_PC_ALLOWED_ROOTS"] = ""
        r_compat = pc_agent.dispatch_action({
            "action": "write_text",
            "args": {"path": str(outside_file), "text": "ok\n"},
        })
        self.assertTrue(r_compat["ok"], r_compat)


class TestFullEndpointAudit(unittest.TestCase):
    def setUp(self) -> None:
        self._tmp = tempfile.TemporaryDirectory()
        self.work = Path(self._tmp.name)
        self.old_audit_log = pc_agent.AUDIT_LOG
        self.audit_file = self.work / "audit.log"
        pc_agent.AUDIT_LOG = self.audit_file
        self.token = "test-secret-token-m2"
        self.old_token = pc_agent.AUTH_TOKEN
        pc_agent.AUTH_TOKEN = self.token

        self.server = ThreadingHTTPServer(("127.0.0.1", 0), pc_agent.AgentHandler)
        self.port = self.server.server_address[1]
        self.thread = threading.Thread(target=self.server.serve_forever, daemon=True)
        self.thread.start()

    def tearDown(self) -> None:
        self.server.shutdown()
        self.server.server_close()
        self.thread.join(timeout=3)
        pc_agent.AUDIT_LOG = self.old_audit_log
        pc_agent.AUTH_TOKEN = self.old_token
        self._tmp.cleanup()

    def _req(self, method: str, path: str, body: bytes = b"", content_type: str = "application/json") -> tuple[int, str]:
        conn = http.client.HTTPConnection("127.0.0.1", self.port, timeout=5)
        try:
            headers = {
                "Authorization": f"Bearer {self.token}",
                "Connection": "close",
            }
            if method == "POST":
                headers["Content-Type"] = content_type
            conn.request(method, path, body=body, headers=headers)
            resp = conn.getresponse()
            data = resp.read().decode("utf-8", errors="replace")
            return resp.status, data
        finally:
            conn.close()

    def test_all_endpoints_logged_and_redacted(self) -> None:
        import urllib.parse

        sample = self.work / "hello.txt"
        sample.write_text("hi", encoding="utf-8")
        q_ok = urllib.parse.quote(str(sample))
        q_cfg = urllib.parse.quote(str(pc_agent.CONFIG_FILE))

        self.assertEqual(self._req("GET", f"/get?path={q_ok}")[0], 200)
        self.assertEqual(self._req("GET", f"/get?path={q_cfg}")[0], 403)

        put_target = self.work / "uploaded.bin"
        q_put = urllib.parse.quote(str(put_target))
        self.assertEqual(self._req("POST", f"/put?path={q_put}", body=b"abc", content_type="application/octet-stream")[0], 200)

        put_json = json.dumps({"path": str(put_target), "content_b64": base64.b64encode(b"xyz").decode("ascii")}).encode("utf-8")
        self.assertEqual(self._req("POST", "/put", body=put_json)[0], 200)

        self.assertEqual(self._req("POST", f"/put?path={q_cfg}", body=b"x", content_type="application/octet-stream")[0], 403)

        # /act must redact large/sensitive fields
        secret_text = "SUPER_SECRET_PASSWORD_12345"
        act_body = json.dumps({"action": "write_text", "args": {"path": str(sample), "text": secret_text}}).encode("utf-8")
        self.assertEqual(self._req("POST", "/act", body=act_body)[0], 200)

        with (
            mock.patch.object(pc_agent, "_start_bg_job", return_value={"ok": True, "job_id": "bg_1"}),
            mock.patch.object(pc_agent, "_kill_process", return_value={"ok": True}),
            mock.patch.object(pc_agent, "_take_screenshot", return_value={"ok": True}),
            mock.patch.object(pc_agent, "_send_keys", return_value={"ok": True}),
            mock.patch.object(pc_agent, "_mouse_op", return_value={"ok": True}),
        ):
            self.assertEqual(self._req("POST", "/exec_bg", body=json.dumps({"cmd": "echo hi"}).encode("utf-8"))[0], 200)
            self.assertEqual(self._req("POST", "/kill", body=json.dumps({"job_id": "bg_1"}).encode("utf-8"))[0], 200)
            self.assertEqual(self._req("POST", "/shot", body=b"{}")[0], 200)
            self.assertEqual(self._req("POST", "/keys", body=json.dumps({"text": secret_text, "keys": ["{ENTER}"]}).encode("utf-8"))[0], 200)
            self.assertEqual(self._req("POST", "/mouse", body=json.dumps({"action": "click", "x": 10, "y": 20}).encode("utf-8"))[0], 200)

        raw_log = self.audit_file.read_text(encoding="utf-8")
        self.assertNotIn(secret_text, raw_log)
        records = [json.loads(line) for line in raw_log.splitlines() if line.strip()]
        events = [r["event"] for r in records]
        for expected in ("get", "put", "act", "exec_bg", "kill", "shot", "keys", "mouse"):
            self.assertIn(expected, events)
        get_denied = [r for r in records if r["event"] == "get" and r.get("allowed") is False]
        self.assertEqual(len(get_denied), 1)
        put_denied = [r for r in records if r["event"] == "put" and r.get("allowed") is False]
        self.assertEqual(len(put_denied), 1)
        keys_rec = [r for r in records if r["event"] == "keys"][0]
        self.assertEqual(keys_rec["text_len"], len(secret_text))
        self.assertEqual(keys_rec["keys_count"], 1)


class TestActGit(unittest.TestCase):
    def setUp(self) -> None:
        self._tmp = tempfile.TemporaryDirectory()
        self.cwd = str(self._tmp.name)

    def tearDown(self) -> None:
        self._tmp.cleanup()

    def test_status_diff_log_parsing_and_invalid_ref(self) -> None:
        status_out = "## main...origin/main [ahead 2, behind 1]\n M a.kt\nR  old.kt -> new.kt\n?? tmp.txt\n"
        with mock.patch.object(act_layer, "_run_git", return_value=(True, 0, status_out, "")):
            res = act_layer.act_git(action="status", cwd=self.cwd)
        self.assertTrue(res["ok"])
        self.assertEqual(res["branch"], "main")
        self.assertEqual(res["ahead"], 2)
        self.assertEqual(res["behind"], 1)
        self.assertFalse(res["clean"])
        self.assertEqual(res["count"], 3)
        self.assertEqual(res["changes"][1], {"xy": "R ", "path": "new.kt", "orig_path": "old.kt"})

        with mock.patch.object(act_layer, "_run_git", return_value=(True, 0, "diff text", "")) as mg:
            d_ok = act_layer.act_git(action="diff", cwd=self.cwd, stat=True, staged=True, ref="HEAD~1", path="a.kt")
            d_bad = act_layer.act_git(action="diff", cwd=self.cwd, ref="--exec=evil")
        self.assertTrue(d_ok["ok"])
        self.assertEqual(mg.call_args[0][0], ["diff", "--stat", "--cached", "HEAD~1", "--", "a.kt"])
        self.assertFalse(d_bad["ok"])

        log_out = "abcdef1234567890\x1fabcdef1\x1f2026-12-19\x1fDev\x1ffeat: test\n"
        with mock.patch.object(act_layer, "_run_git", return_value=(True, 0, log_out, "")):
            lg = act_layer.act_git(action="log", cwd=self.cwd, limit=5)
        self.assertTrue(lg["ok"])
        self.assertEqual(lg["commits"][0]["short_hash"], "abcdef1")

    def test_checkpoint_and_rollback_safety(self) -> None:
        # Dirty tree -> stash_commit
        def dirty_side_effect(args, cwd, timeout=20):
            if args[:2] == ["status", "--porcelain=v1"]:
                return True, 0, "## main\n M a.kt\n?? untracked.txt\n", ""
            if args[:2] == ["stash", "create"]:
                return True, 0, "1234567890abcdef1234567890abcdef12345678\n", ""
            raise AssertionError(f"unexpected args: {args}")

        with mock.patch.object(act_layer, "_run_git", side_effect=dirty_side_effect):
            ckpt = act_layer.act_git(action="checkpoint", cwd=self.cwd, message="before refactor")
        self.assertTrue(ckpt["ok"])
        self.assertEqual(ckpt["kind"], "stash_commit")
        self.assertEqual(ckpt["untracked_files"], ["untracked.txt"])

        # Clean tree -> fallback to HEAD
        def clean_side_effect(args, cwd, timeout=20):
            if args[:2] == ["status", "--porcelain=v1"]:
                return True, 0, "## main\n", ""
            if args[:2] == ["stash", "create"]:
                return True, 0, "", ""
            if args[:2] == ["rev-parse", "HEAD"]:
                return True, 0, "deadbeef1234\n", ""
            raise AssertionError(f"unexpected args: {args}")

        with mock.patch.object(act_layer, "_run_git", side_effect=clean_side_effect):
            ckpt_clean = act_layer.act_git(action="checkpoint", cwd=self.cwd)
        self.assertEqual(ckpt_clean["kind"], "head")
        self.assertEqual(ckpt_clean["checkpoint"], "deadbeef1234")

        # checkpoint_diff & invalid hash
        self.assertFalse(act_layer.act_git(action="checkpoint_diff", cwd=self.cwd, checkpoint="not-a-hash")["ok"])
        with mock.patch.object(act_layer, "_run_git", return_value=(True, 0, "diff", "")):
            self.assertTrue(act_layer.act_git(action="checkpoint_diff", cwd=self.cwd, checkpoint="deadbeef1234")["ok"])

        # rollback guardrails
        self.assertFalse(act_layer.act_git(action="rollback", cwd=self.cwd, checkpoint="deadbeef1234")["ok"])
        self.assertFalse(
            act_layer.act_git(action="rollback", cwd=self.cwd, checkpoint="deadbeef1234", paths=["../escape.kt"])["ok"]
        )
        with mock.patch.object(act_layer, "_run_git", return_value=(True, 0, "", "")) as mg:
            r_paths = act_layer.act_git(action="rollback", cwd=self.cwd, checkpoint="deadbeef1234", paths=["a.kt"])
            self.assertTrue(r_paths["ok"])
            self.assertEqual(mg.call_args[0][0], ["checkout", "deadbeef1234", "--", "a.kt"])

            r_all = act_layer.act_git(action="rollback", cwd=self.cwd, checkpoint="deadbeef1234", confirm_all=True)
            self.assertTrue(r_all["ok"])
            self.assertEqual(mg.call_args[0][0], ["checkout", "deadbeef1234", "--", "."])

    def test_missing_git_binary_returns_friendly_error(self) -> None:
        with mock.patch.object(act_layer, "_find_git_exe", return_value=None):
            res = act_layer.act_git(action="status", cwd=self.cwd)
        self.assertFalse(res["ok"])
        self.assertIn("git not found", res["error"])


if __name__ == "__main__":
    unittest.main()
