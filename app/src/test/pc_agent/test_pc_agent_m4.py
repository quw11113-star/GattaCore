"""M4 unit tests: act_outline, act_verify, and dispatch_action routing."""

from __future__ import annotations

import os
import sys
import tempfile
import unittest
from pathlib import Path
from unittest import mock

PC_AGENT_DIR = Path(__file__).resolve().parents[2] / "main" / "assets" / "pc-agent"
if str(PC_AGENT_DIR) not in sys.path:
    sys.path.insert(0, str(PC_AGENT_DIR))

_TEST_CFG_TMP = tempfile.TemporaryDirectory(prefix="gatta_pc_agent_m4_")
os.environ["GB_PC_CONFIG_DIR"] = _TEST_CFG_TMP.name

import act_layer  # noqa: E402
import pc_agent  # noqa: E402


def tearDownModule() -> None:
    _TEST_CFG_TMP.cleanup()


class TestOutline(unittest.TestCase):
    def setUp(self) -> None:
        self._tmp = tempfile.TemporaryDirectory()
        self.root = Path(self._tmp.name)

    def tearDown(self) -> None:
        self._tmp.cleanup()

    def test_python_ast_and_syntax_error_fallback(self) -> None:
        py = self.root / "sample.py"
        py.write_text(
            "def top_fn(x):\n"
            "    return x + 1\n\n"
            "class Service:\n"
            "    async def fetch(self):\n"
            "        return 42\n",
            encoding="utf-8",
        )
        res = act_layer.act_outline(str(py))
        self.assertTrue(res["ok"], res)
        self.assertEqual(res["language"], "python")
        self.assertNotIn("fallback", res)
        names = [(s["kind"], s["name"], s["parent"], s["start_line"]) for s in res["symbols"]]
        self.assertEqual(
            names,
            [
                ("function", "top_fn", "", 1),
                ("class", "Service", "", 4),
                ("method", "fetch", "Service", 5),
            ],
        )
        self.assertEqual(res["symbols"][1]["end_line"], 6)

        bad_py = self.root / "broken.py"
        bad_py.write_text("class Broken:\n    def oops(:\n        pass\n", encoding="utf-8")
        r_bad = act_layer.act_outline(str(bad_py))
        self.assertTrue(r_bad["ok"], r_bad)
        self.assertEqual(r_bad.get("fallback"), "regex")
        self.assertEqual([s["name"] for s in r_bad["symbols"]], ["Broken", "oops"])

    def test_kotlin_and_typescript_and_missing(self) -> None:
        kt = self.root / "Demo.kt"
        kt.write_text(
            "package demo\n"
            "internal class Demo {\n"
            "    suspend fun runTask(): Boolean {\n"
            "        return true\n"
            "    }\n"
            "}\n",
            encoding="utf-8",
        )
        r_kt = act_layer.act_outline(str(kt))
        self.assertTrue(r_kt["ok"])
        self.assertEqual(r_kt["language"], "kotlin")
        self.assertEqual([(s["kind"], s["name"], s["end_line"]) for s in r_kt["symbols"]], [("class", "Demo", 6), ("function", "runTask", 5)])

        ts = self.root / "api.ts"
        ts.write_text(
            "export interface User {\n  id: string\n}\n"
            "export const loadUser = async (id: string) => {\n  return { id }\n}\n",
            encoding="utf-8",
        )
        r_ts = act_layer.act_outline(str(ts))
        self.assertTrue(r_ts["ok"])
        self.assertEqual([s["name"] for s in r_ts["symbols"]], ["User", "loadUser"])

        r_miss = act_layer.act_outline(str(self.root / "missing.py"))
        self.assertFalse(r_miss["ok"])


class TestVerify(unittest.TestCase):
    def test_extracts_kotlin_ts_python_and_test_failures(self) -> None:
        sample_out = "\n".join([
            "e: file:///E:/proj/Main.kt:12:5 Unresolved reference: foo",
            "src/app.ts(42,10): error TS2322: Type 'string' is not assignable to type 'number'.",
            '  File "E:\\proj\\run.py", line 8, in main',
            "ValueError: bad input",
            "MySuite > testSomething FAILED",
            "FAILED tests/test_demo.py::test_x",
        ])
        with mock.patch.object(
            act_layer,
            "act_exec",
            return_value={"ok": False, "returncode": 1, "shell": "powershell", "cwd": ".", "stdout": sample_out, "stderr": "", "truncated": False},
        ):
            res = act_layer.act_verify("gradlew test")
        self.assertFalse(res["ok"])
        self.assertEqual(res["diagnostic_count"], 5)
        kinds = [d["kind"] for d in res["diagnostics"]]
        self.assertEqual(kinds, ["error", "error", "python", "test_failure", "test_failure"])
        self.assertIn("ValueError", res["diagnostics"][2]["message"])

        with mock.patch.object(
            act_layer,
            "act_exec",
            return_value={"ok": True, "returncode": 0, "shell": "powershell", "cwd": ".", "stdout": "BUILD SUCCESSFUL", "stderr": "", "truncated": False},
        ):
            ok_res = act_layer.act_verify("gradlew test")
        self.assertTrue(ok_res["ok"])
        self.assertEqual(ok_res["diagnostic_count"], 0)

    def test_python_multiframe_traceback_stops_at_next_frame(self) -> None:
        tb = "\n".join([
            "Traceback (most recent call last):",
            '  File "E:\\proj\\test.py", line 25, in test_div',
            "    self.calc.divide(5, 0)",
            '  File "E:\\proj\\calc.py", line 8, in divide',
            "    return a / b",
            "ZeroDivisionError: division by zero",
        ])
        diags = act_layer._extract_diagnostics(tb)
        self.assertEqual(len(diags), 2)
        self.assertEqual(diags[0]["file"], r"E:\proj\test.py")
        self.assertEqual(diags[0]["line"], 25)
        self.assertEqual(diags[0]["message"], "self.calc.divide(5, 0)")
        self.assertEqual(diags[1]["file"], r"E:\proj\calc.py")
        self.assertEqual(diags[1]["line"], 8)
        self.assertEqual(diags[1]["message"], "ZeroDivisionError: division by zero")


class TestDispatchM4(unittest.TestCase):
    def test_outline_guard_and_verify_dispatch(self) -> None:
        r_guard = pc_agent.dispatch_action({"action": "outline", "args": {"path": str(pc_agent.CONFIG_FILE)}})
        self.assertFalse(r_guard["ok"])

        with tempfile.TemporaryDirectory() as tmp:
            fp = Path(tmp) / "a.py"
            fp.write_text("def hello():\n    pass\n", encoding="utf-8")
            r_out = pc_agent.dispatch_action({"action": "outline", "args": {"path": str(fp)}})
            self.assertTrue(r_out["ok"])
            self.assertEqual(r_out["symbols"][0]["name"], "hello")

        with mock.patch.object(pc_agent, "act_verify", return_value={"ok": True, "diagnostic_count": 0, "diagnostics": []}) as mv:
            r_ver = pc_agent.dispatch_action({"action": "verify", "args": {"cmd": "pytest"}})
        self.assertTrue(r_ver["ok"])
        mv.assert_called_once()


if __name__ == "__main__":
    unittest.main()
