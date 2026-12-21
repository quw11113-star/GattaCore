"""M1 unit tests for Gatta Core PC Agent (pure stdlib unittest)."""

from __future__ import annotations

import os
import subprocess
import sys
import tempfile
import time
import unittest
from pathlib import Path
from unittest import mock

PC_AGENT_DIR = Path(__file__).resolve().parents[2] / "main" / "assets" / "pc-agent"
if str(PC_AGENT_DIR) not in sys.path:
    sys.path.insert(0, str(PC_AGENT_DIR))

# Isolate config/logs directory before importing pc_agent so assets/pc-agent/ stays clean.
_TEST_CFG_TMP = tempfile.TemporaryDirectory(prefix="gatta_pc_agent_test_")
os.environ["GB_PC_CONFIG_DIR"] = _TEST_CFG_TMP.name

import act_layer  # noqa: E402
import pc_agent  # noqa: E402


def tearDownModule() -> None:
    _TEST_CFG_TMP.cleanup()


class TestGlob(unittest.TestCase):
    def setUp(self) -> None:
        self._tmp = tempfile.TemporaryDirectory()
        self.root = Path(self._tmp.name)
        (self.root / "src" / "main").mkdir(parents=True)
        (self.root / "src" / "test").mkdir(parents=True)
        (self.root / "build").mkdir(parents=True)
        (self.root / ".hidden_dir").mkdir(parents=True)
        (self.root / "logs").mkdir(parents=True)

        (self.root / ".gitignore").write_text("logs/\n*.log\n!important.log\n", encoding="utf-8")
        (self.root / "src" / "main" / "App.kt").write_text("fun main() {}\n", encoding="utf-8")
        (self.root / "src" / "test" / "AppTest.kt").write_text("class AppTest\n", encoding="utf-8")
        (self.root / "src" / "main" / "helper.py").write_text("def f(): pass\n", encoding="utf-8")
        (self.root / "build" / "Gen.kt").write_text("// ignored build dir\n", encoding="utf-8")
        (self.root / ".hidden_dir" / "secret.kt").write_text("// hidden\n", encoding="utf-8")
        (self.root / "logs" / "run.txt").write_text("log\n", encoding="utf-8")
        (self.root / "debug.log").write_text("dbg\n", encoding="utf-8")
        (self.root / "important.log").write_text("keep\n", encoding="utf-8")

        # Set deterministic mtimes (AppTest.kt newest)
        now = time.time()
        os.utime(self.root / "src" / "main" / "App.kt", (now - 100, now - 100))
        os.utime(self.root / "src" / "test" / "AppTest.kt", (now - 10, now - 10))

    def tearDown(self) -> None:
        self._tmp.cleanup()

    def test_recursive_glob_and_mtime_order(self) -> None:
        with mock.patch.object(act_layer.shutil, "which", return_value=None):
            res = act_layer.act_glob(str(self.root), pattern="**/*.kt")
        self.assertTrue(res["ok"])
        self.assertEqual(res["engine"], "python_fallback")
        self.assertEqual(res["files"], ["src/test/AppTest.kt", "src/main/App.kt"])
        self.assertFalse(res["truncated"])

    def test_filename_only_pattern_matches_nested(self) -> None:
        with mock.patch.object(act_layer.shutil, "which", return_value=None):
            res = act_layer.act_glob(str(self.root), pattern="*.py")
        self.assertTrue(res["ok"])
        self.assertEqual(res["files"], ["src/main/helper.py"])

    def test_gitignore_and_respect_flag(self) -> None:
        with mock.patch.object(act_layer.shutil, "which", return_value=None):
            r_on = act_layer.act_glob(str(self.root), pattern="*.log", respect_gitignore=True)
            r_off = act_layer.act_glob(str(self.root), pattern="*.log", respect_gitignore=False)
        self.assertEqual(r_on["files"], ["important.log"])
        self.assertEqual(set(r_off["files"]), {"debug.log", "important.log"})

    def test_include_hidden_and_truncation(self) -> None:
        with mock.patch.object(act_layer.shutil, "which", return_value=None):
            r_hidden = act_layer.act_glob(str(self.root), pattern="**/*.kt", include_hidden=True)
            r_trunc = act_layer.act_glob(str(self.root), pattern="**/*.kt", max_results=1)
        self.assertIn(".hidden_dir/secret.kt", r_hidden["files"])
        self.assertEqual(r_trunc["count"], 1)
        self.assertEqual(r_trunc["total_matched"], 2)
        self.assertTrue(r_trunc["truncated"])

    def test_ripgrep_branch_command_and_parsing(self) -> None:
        fake_proc = subprocess.CompletedProcess(
            args=["rg"],
            returncode=0,
            stdout="src/main/App.kt\nsrc/test/AppTest.kt\n",
            stderr="",
        )
        with (
            mock.patch.object(act_layer.shutil, "which", return_value="/usr/bin/rg"),
            mock.patch.object(act_layer.subprocess, "run", return_value=fake_proc) as mock_run,
        ):
            res = act_layer.act_glob(
                str(self.root), pattern="**/*.kt", include_hidden=True, respect_gitignore=False
            )
        self.assertTrue(res["ok"])
        self.assertEqual(res["engine"], "ripgrep")
        self.assertEqual(res["files"], ["src/test/AppTest.kt", "src/main/App.kt"])
        cmd = mock_run.call_args[0][0]
        self.assertIn("--files", cmd)
        self.assertIn("--hidden", cmd)
        self.assertIn("--no-ignore", cmd)
        self.assertIn("*.kt" if "*.kt" in cmd else "**/*.kt", cmd)


class TestGrep(unittest.TestCase):
    def setUp(self) -> None:
        self._tmp = tempfile.TemporaryDirectory()
        self.root = Path(self._tmp.name)
        (self.root / "a.py").write_text(
            "line1\nHello World\nline3\nhello again\nline5\n", encoding="utf-8"
        )
        (self.root / "b.kt").write_text("val greeting = \"hello\"\n", encoding="utf-8")
        (self.root / ".gitignore").write_text("ignored.py\n", encoding="utf-8")
        (self.root / "ignored.py").write_text("hello secret\n", encoding="utf-8")

    def tearDown(self) -> None:
        self._tmp.cleanup()

    def test_content_with_context_and_ignore_case(self) -> None:
        with mock.patch.object(act_layer.shutil, "which", return_value=None):
            res = act_layer.act_grep(
                str(self.root),
                pattern="hello",
                file_type="py",
                ignore_case=True,
                context_lines=1,
            )
        self.assertTrue(res["ok"])
        self.assertEqual(res["mode"], "content")
        lines = [(m["line"], m.get("context", False)) for m in res["matches"]]
        self.assertEqual(lines, [(1, True), (2, False), (3, True), (4, False), (5, True)])

    def test_files_with_matches_and_count_modes(self) -> None:
        with mock.patch.object(act_layer.shutil, "which", return_value=None):
            fm = act_layer.act_grep(
                str(self.root), pattern="hello", ignore_case=True, mode="files_with_matches"
            )
            cnt = act_layer.act_grep(
                str(self.root), pattern="hello", ignore_case=True, mode="count"
            )
        self.assertTrue(fm["ok"])
        self.assertEqual(fm["count"], 2)
        self.assertTrue(all("ignored.py" not in f for f in fm["files"]))
        self.assertTrue(cnt["ok"])
        by_name = {Path(c["file"]).name: c["count"] for c in cnt["counts"]}
        self.assertEqual(by_name, {"a.py": 2, "b.kt": 1})

    def test_regex_and_invalid_mode(self) -> None:
        with mock.patch.object(act_layer.shutil, "which", return_value=None):
            res = act_layer.act_grep(str(self.root), pattern=r"line\d", regex=True)
            bad = act_layer.act_grep(str(self.root), pattern="x", mode="unknown")
        self.assertEqual(res["count"], 3)
        self.assertFalse(bad["ok"])

    def test_ripgrep_branch_modes(self) -> None:
        with (
            mock.patch.object(act_layer.shutil, "which", return_value="/usr/bin/rg"),
            mock.patch.object(
                act_layer.subprocess,
                "run",
                return_value=subprocess.CompletedProcess([], 0, stdout="a.py:1:ctx\na.py:2:hit\n", stderr=""),
            ) as mock_run,
        ):
            r_ctx = act_layer.act_grep(
                str(self.root),
                pattern="hit",
                context_lines=1,
                ignore_case=True,
                file_type="py",
            )
        self.assertEqual(r_ctx["engine"], "ripgrep")
        self.assertIn("-C", mock_run.call_args[0][0])
        self.assertIn("-i", mock_run.call_args[0][0])
        self.assertIn("--type", mock_run.call_args[0][0])

        with (
            mock.patch.object(act_layer.shutil, "which", return_value="/usr/bin/rg"),
            mock.patch.object(
                act_layer.subprocess,
                "run",
                return_value=subprocess.CompletedProcess([], 0, stdout="a.py\nb.kt\n", stderr=""),
            ),
        ):
            r_fm = act_layer.act_grep(str(self.root), pattern="x", mode="files_with_matches")
        self.assertEqual(r_fm["files"], ["a.py", "b.kt"])

        with (
            mock.patch.object(act_layer.shutil, "which", return_value="/usr/bin/rg"),
            mock.patch.object(
                act_layer.subprocess,
                "run",
                return_value=subprocess.CompletedProcess([], 0, stdout="a.py:3\nb.kt:1\n", stderr=""),
            ),
        ):
            r_cnt = act_layer.act_grep(str(self.root), pattern="x", mode="count")
        self.assertEqual(r_cnt["counts"], [{"file": "a.py", "count": 3}, {"file": "b.kt", "count": 1}])


class TestReadAndReadMany(unittest.TestCase):
    def setUp(self) -> None:
        self._tmp = tempfile.TemporaryDirectory()
        self.root = Path(self._tmp.name)

    def tearDown(self) -> None:
        self._tmp.cleanup()

    def test_streamed_large_file_matches_revision_and_slices(self) -> None:
        big = self.root / "big.txt"
        line = ("x" * 98) + "\r\n"  # 100 bytes per line
        content = (line * 22000).encode("utf-8")  # 2.2 MB > STREAM_READ_THRESHOLD
        big.write_bytes(content)
        expected_rev = act_layer.compute_file_revision(str(big))

        res = act_layer.act_read_text(str(big), start_line=100, max_lines=3)
        self.assertTrue(res["ok"])
        self.assertEqual(res["revision"], expected_rev)
        self.assertEqual(res["newline"], "CRLF")
        self.assertEqual(res["total_lines"], 22000)
        self.assertEqual(res["start_line"], 100)
        self.assertEqual(res["end_line"], 102)
        self.assertTrue(res["content"].startswith("100| "))
        self.assertEqual(len(res["content"].splitlines()), 3)

    def test_read_many_budget_and_path_guard(self) -> None:
        f1 = self.root / "f1.txt"
        f2 = self.root / "f2.txt"
        f3 = self.root / "secret.txt"
        f1.write_text("A" * 700 + "\n", encoding="utf-8")
        f2.write_text("B" * 700 + "\n", encoding="utf-8")
        f3.write_text("SECRET\n", encoding="utf-8")

        def guard(p: str, write: bool) -> str | None:
            return "blocked" if "secret" in p else None

        res = act_layer.act_read_many(
            items=[
                {"path": str(f1), "max_lines": 10},
                {"path": str(f3)},
                {"path": str(f2), "max_lines": 10},
            ],
            max_total_chars=1000,
            path_guard=guard,
        )
        self.assertTrue(res["ok"])
        self.assertEqual(res["results"][0]["ok"], True)
        self.assertEqual(res["results"][1]["ok"], False)
        self.assertEqual(res["results"][1]["error"], "blocked")
        # f2 truncated by remaining budget (~297 chars)
        self.assertEqual(res["results"][2]["ok"], True)
        self.assertLessEqual(len(res["results"][2]["content"]), 350)


class TestEditText(unittest.TestCase):
    def setUp(self) -> None:
        self._tmp = tempfile.TemporaryDirectory()
        self.root = Path(self._tmp.name)

    def tearDown(self) -> None:
        self._tmp.cleanup()

    def test_multi_edit_atomic_and_crlf_preserved(self) -> None:
        fp = self.root / "code.txt"
        fp.write_bytes(b"alpha\r\nbeta\r\ngamma\r\nbeta\r\n")
        rev = act_layer.compute_file_revision(str(fp))

        res = act_layer.act_edit_text(
            str(fp),
            expected_revision=rev,
            edits=[
                {"old_text": "alpha", "new_text": "ALPHA"},
                {"old_text": "beta", "new_text": "BETA", "replace_all": True},
            ],
        )
        self.assertTrue(res["ok"])
        self.assertEqual(res["edits_applied"], 2)
        self.assertEqual(res["replacements"], 3)
        self.assertEqual(res["newline"], "CRLF")
        self.assertEqual(fp.read_bytes(), b"ALPHA\r\nBETA\r\ngamma\r\nBETA\r\n")

    def test_multi_edit_failure_leaves_file_untouched(self) -> None:
        fp = self.root / "code.txt"
        original = b"one\ntwo\nthree\n"
        fp.write_bytes(original)

        res = act_layer.act_edit_text(
            str(fp),
            edits=[
                {"old_text": "one", "new_text": "ONE"},
                {"old_text": "missing_value", "new_text": "X"},
            ],
        )
        self.assertFalse(res["ok"])
        self.assertEqual(res["failed_edit_index"], 1)
        self.assertEqual(fp.read_bytes(), original)

    def test_closest_line_hint_and_revision_mismatch(self) -> None:
        fp = self.root / "hint.py"
        fp.write_text("a = 1\ndef compute_total_price(items):\n    return sum(items)\n", encoding="utf-8")

        miss = act_layer.act_edit_text(
            str(fp), old_text="def compute_total_pric(items):", new_text="pass"
        )
        self.assertFalse(miss["ok"])
        self.assertEqual(miss.get("closest_line"), 2)

        rev_err = act_layer.act_edit_text(
            str(fp), old_text="a = 1", new_text="a = 2", expected_revision="bad:0:0"
        )
        self.assertFalse(rev_err["ok"])
        self.assertIn("revision mismatch", rev_err["error"])


class TestApplyPatch(unittest.TestCase):
    def setUp(self) -> None:
        self._tmp = tempfile.TemporaryDirectory()
        self.root = Path(self._tmp.name)

    def tearDown(self) -> None:
        self._tmp.cleanup()

    def test_unified_diff_fuzzy_offset_add_delete_move(self) -> None:
        target = self.root / "main.py"
        lines = [f"line_{i}" for i in range(1, 21)]
        lines[10] = "target_value = 1"
        target.write_text("\n".join(lines) + "\n", encoding="utf-8")

        old_del = self.root / "old.txt"
        old_del.write_text("remove me\n", encoding="utf-8")

        old_move = self.root / "before.txt"
        old_move.write_text("keep\nchange_me\n", encoding="utf-8")

        # Line number intentionally shifted by -5 (claims line 5 instead of line 10)
        patch = "\n".join([
            "--- a/main.py",
            "+++ b/main.py",
            "@@ -5,3 +5,3 @@",
            " line_10",
            "-target_value = 1",
            "+target_value = 42",
            " line_12",
            "--- /dev/null",
            "+++ b/sub/created.txt",
            "@@ -0,0 +1,2 @@",
            "+hello",
            "+world",
            "--- a/old.txt",
            "+++ /dev/null",
            "@@ -1,1 +0,0 @@",
            "-remove me",
            "--- a/before.txt",
            "+++ b/after.txt",
            "@@ -1,2 +1,2 @@",
            " keep",
            "-change_me",
            "+changed",
        ])
        res = act_layer.act_apply_patch(patch, root=str(self.root))
        self.assertTrue(res["ok"], res)
        self.assertEqual(res["format"], "unified")
        self.assertIn("target_value = 42", target.read_text(encoding="utf-8"))
        self.assertEqual((self.root / "sub" / "created.txt").read_text(encoding="utf-8"), "hello\nworld\n")
        self.assertFalse(old_del.exists())
        self.assertFalse(old_move.exists())
        self.assertEqual((self.root / "after.txt").read_text(encoding="utf-8"), "keep\nchanged\n")
        self.assertEqual(res["total_added_lines"], 4)
        self.assertEqual(res["total_removed_lines"], 3)

    def test_unified_diff_multi_file_rollback_on_second_failure(self) -> None:
        f1 = self.root / "f1.txt"
        f2 = self.root / "f2.txt"
        f1.write_text("alpha\n", encoding="utf-8")
        f2.write_text("beta\n", encoding="utf-8")
        patch = "\n".join([
            "--- a/f1.txt",
            "+++ b/f1.txt",
            "@@ -1,1 +1,1 @@",
            "-alpha",
            "+ALPHA",
            "--- a/f2.txt",
            "+++ b/f2.txt",
            "@@ -1,1 +1,1 @@",
            "-nonexistent",
            "+BETA",
        ])
        res = act_layer.act_apply_patch(patch, root=str(self.root))
        self.assertFalse(res["ok"])
        self.assertEqual(f1.read_text(encoding="utf-8"), "alpha\n")
        self.assertEqual(f2.read_text(encoding="utf-8"), "beta\n")

    def test_codex_patch_add_update_move_delete_crlf(self) -> None:
        upd = self.root / "svc.py"
        upd.write_bytes(b"class Svc:\r\n    def run(self):\r\n        return 1\r\n")
        mv = self.root / "a.txt"
        mv.write_text("old_line\n", encoding="utf-8")
        dl = self.root / "del.txt"
        dl.write_text("bye\n", encoding="utf-8")

        patch = "\n".join([
            "*** Begin Patch",
            "*** Add File: newdir/new.txt",
            "+first",
            "+second",
            "*** Update File: svc.py",
            "@@ class Svc:",
            "     def run(self):",
            "-        return 1",
            "+        return 99",
            "*** Update File: a.txt",
            "*** Move to: b.txt",
            "@@",
            "-old_line",
            "+new_line",
            "*** Delete File: del.txt",
            "*** End Patch",
        ])
        res = act_layer.act_apply_patch(patch, root=str(self.root))
        self.assertTrue(res["ok"], res)
        self.assertEqual(res["format"], "codex")
        self.assertEqual(upd.read_bytes(), b"class Svc:\r\n    def run(self):\r\n        return 99\r\n")
        self.assertEqual((self.root / "newdir" / "new.txt").read_text(encoding="utf-8"), "first\nsecond\n")
        self.assertFalse(mv.exists())
        self.assertEqual((self.root / "b.txt").read_text(encoding="utf-8"), "new_line\n")
        self.assertFalse(dl.exists())

    def test_codex_patch_rollback_and_path_escape_and_guard(self) -> None:
        f1 = self.root / "ok.txt"
        f1.write_text("hello\n", encoding="utf-8")

        escape_patch = "\n".join([
            "*** Begin Patch",
            "*** Add File: ../escaped.txt",
            "+boom",
            "*** End Patch",
        ])
        r_esc = act_layer.act_apply_patch(escape_patch, root=str(self.root))
        self.assertFalse(r_esc["ok"])
        self.assertIn("escapes root", r_esc["error"])

        guard_patch = "\n".join([
            "*** Begin Patch",
            "*** Update File: ok.txt",
            "@@",
            "-hello",
            "+HELLO",
            "*** Add File: protected.cfg",
            "+nope",
            "*** End Patch",
        ])
        r_guard = act_layer.act_apply_patch(
            guard_patch,
            root=str(self.root),
            path_guard=lambda p, write: "protected!" if "protected.cfg" in p else None,
        )
        self.assertFalse(r_guard["ok"])
        self.assertEqual(r_guard["error"], "protected!")
        # First file must remain untouched
        self.assertEqual(f1.read_text(encoding="utf-8"), "hello\n")

    def test_expected_revisions_conflict(self) -> None:
        f1 = self.root / "r.txt"
        f1.write_text("v1\n", encoding="utf-8")
        patch = "\n".join([
            "*** Begin Patch",
            "*** Update File: r.txt",
            "@@",
            "-v1",
            "+v2",
            "*** End Patch",
        ])
        res = act_layer.act_apply_patch(
            patch, root=str(self.root), expected_revisions={"r.txt": "stale:0:0"}
        )
        self.assertFalse(res["ok"])
        self.assertIn("revision mismatch", res["error"])
        self.assertEqual(f1.read_text(encoding="utf-8"), "v1\n")

    def test_sequential_updates_same_file_and_disk_write_rollback(self) -> None:
        f1 = self.root / "seq.txt"
        f2 = self.root / "locked.txt"
        f1.write_text("line1\nline2\n", encoding="utf-8")
        f2.write_text("orig_locked\n", encoding="utf-8")

        seq_patch = "\n".join([
            "*** Begin Patch",
            "*** Update File: seq.txt",
            "@@",
            "-line1",
            "+LINE1",
            "*** Update File: seq.txt",
            "@@",
            "-line2",
            "+LINE2",
            "*** End Patch",
        ])
        r_seq = act_layer.act_apply_patch(seq_patch, root=str(self.root))
        self.assertTrue(r_seq["ok"], r_seq)
        self.assertEqual(f1.read_text(encoding="utf-8"), "LINE1\nLINE2\n")

        rb_patch = "\n".join([
            "*** Begin Patch",
            "*** Update File: seq.txt",
            "@@",
            "-LINE1",
            "+MODIFIED",
            "*** Add File: sub_new/created.txt",
            "+temp",
            "*** Update File: locked.txt",
            "@@",
            "-orig_locked",
            "+NEW_LOCKED",
            "*** End Patch",
        ])
        real_open = open

        def fail_on_locked(file, mode="r", *args, **kwargs):
            if "w" in mode and Path(file) == f2.resolve():
                raise PermissionError("file in use")
            return real_open(file, mode, *args, **kwargs)

        with mock.patch("builtins.open", side_effect=fail_on_locked):
            r_rb = act_layer.act_apply_patch(rb_patch, root=str(self.root))

        self.assertFalse(r_rb["ok"])
        self.assertTrue(r_rb.get("rolled_back"))
        self.assertEqual(f1.read_text(encoding="utf-8"), "LINE1\nLINE2\n")
        self.assertEqual(f2.read_text(encoding="utf-8"), "orig_locked\n")
        self.assertFalse((self.root / "sub_new").exists())


class TestWarmPowerShellPoolContract(unittest.TestCase):
    def test_no_double_exec_after_dispatch_and_true_lru_eviction(self) -> None:
        fake_sess = mock.MagicMock()
        fake_sess.run.side_effect = RuntimeError("stream broken after dispatch")
        fake_pool = mock.MagicMock()
        fake_pool.acquire.return_value = fake_sess

        with (
            mock.patch.object(act_layer.os, "name", "nt"),
            mock.patch.object(act_layer, "get_warm_ps_pool", return_value=fake_pool),
            mock.patch.object(act_layer, "_run_powershell") as mock_fallback,
        ):
            res = act_layer.act_exec("Remove-Item demo.txt")

        self.assertFalse(res["ok"])
        self.assertIn("stream broken after dispatch", res["error"])
        mock_fallback.assert_not_called()
        fake_pool.release.assert_called_once_with(fake_sess, None)

        created: list[mock.MagicMock] = []

        def make_sess(_exe: str):
            s = mock.MagicMock()
            s.in_use = 0
            s.last_used = time.time()
            created.append(s)
            return s

        with mock.patch.object(act_layer, "_WarmPsSession", side_effect=make_sess):
            pool = act_layer.WarmPowerShellPool(pool_size=2)
            pool.MAX_STICKY_SESSIONS = 2
            s1 = pool.acquire("s1")
            pool.release(s1, "s1")
            s2 = pool.acquire("s2")
            # Touch s1 while s2 is still in_use, then acquire s3 -> only idle LRU (s1) is evicted, s2 is untouched
            s1_again = pool.acquire("s1")
            pool.release(s1_again, "s1")
            s3 = pool.acquire("s3")
            pool.release(s3, "s3")
            pool.release(s2, "s2")

        s1.close.assert_called_once()
        s2.close.assert_not_called()


class TestDispatchAndVolume(unittest.TestCase):
    def test_dispatch_action_m1_integration(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            fp = root / "demo.py"
            fp.write_text("x = 1\ny = 2\n", encoding="utf-8")

            with mock.patch.object(act_layer.shutil, "which", return_value=None):
                g = pc_agent.dispatch_action({"action": "glob", "args": {"path": tmp, "pattern": "*.py"}})
                gr = pc_agent.dispatch_action({
                    "action": "grep",
                    "args": {"path": tmp, "pattern": "x = 1", "mode": "files_with_matches"},
                })
            rm = pc_agent.dispatch_action({"action": "read_many", "args": {"items": [{"path": str(fp)}]}})
            ed = pc_agent.dispatch_action({
                "action": "edit_text",
                "args": {"path": str(fp), "edits": [{"old_text": "x = 1", "new_text": "x = 10"}]},
            })
            ap = pc_agent.dispatch_action({
                "action": "apply_patch",
                "args": {
                    "root": tmp,
                    "patch": "*** Begin Patch\n*** Update File: demo.py\n@@\n-y = 2\n+y = 20\n*** End Patch",
                },
            })
            self.assertTrue(g["ok"])
            self.assertEqual(g["files"], ["demo.py"])
            self.assertTrue(gr["ok"])
            self.assertEqual(gr["count"], 1)
            self.assertTrue(rm["ok"])
            self.assertTrue(ed["ok"])
            self.assertTrue(ap["ok"])
            self.assertEqual(fp.read_text(encoding="utf-8"), "x = 10\ny = 20\n")

    def test_volume_mute_fix(self) -> None:
        with mock.patch.object(act_layer, "_run_powershell", return_value=(True, 0, "", "")) as mock_ps:
            res_mute = act_layer.act_volume(mute=True)
            cmd_mute = mock_ps.call_args[0][0]
            res_unmute = act_layer.act_volume(mute=False)
            cmd_unmute = mock_ps.call_args[0][0]

        self.assertTrue(res_mute["ok"])
        self.assertNotIn("1..50 | ForEach-Object { $wsh.SendKeys([char]173) }", cmd_mute)
        self.assertIn("[char]174", cmd_mute)
        self.assertIn("$wsh.SendKeys([char]173)", cmd_mute)
        self.assertTrue(res_unmute["ok"])
        self.assertNotIn("[char]173", cmd_unmute)
        self.assertIn("[char]175", cmd_unmute)
        self.assertIn("[char]174", cmd_unmute)


if __name__ == "__main__":
    unittest.main()
