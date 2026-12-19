"""Unit tests for installer_wizard auto-detection and in-place upgrade."""

from __future__ import annotations

import json
import sys
import tempfile
import unittest
from pathlib import Path
from unittest import mock

PC_AGENT_DIR = Path(__file__).resolve().parents[2] / "main" / "assets" / "pc-agent"
if str(PC_AGENT_DIR) not in sys.path:
    sys.path.insert(0, str(PC_AGENT_DIR))

import installer_wizard as iw  # noqa: E402


def _make_bundle(root: Path, version: str = "v1.05", with_exe: bool = True) -> Path:
    root.mkdir(parents=True, exist_ok=True)
    (root / "pc_agent.py").write_text(f'VERSION = "{version}"\nprint("hello")\n', encoding="utf-8")
    (root / "act_layer.py").write_text(f"# act {version}\n", encoding="utf-8")
    (root / "pty_layer.py").write_text(f"# pty {version}\n", encoding="utf-8")
    if with_exe:
        (root / "pc_agent.exe").write_bytes(f"EXE-{version}".encode("utf-8"))
    return root


class TestInstallerWizard(unittest.TestCase):
    def setUp(self) -> None:
        self._tmp = tempfile.TemporaryDirectory(prefix="gatta_installer_test_")
        self.base = Path(self._tmp.name)
        self.state_file = self.base / "state" / "install_state.json"
        self.desktop_dir = self.base / "desktop"
        self.desktop_dir.mkdir(parents=True, exist_ok=True)

    def tearDown(self) -> None:
        self._tmp.cleanup()

    def test_detect_priority_exe_cwd_state_shortcut_default(self) -> None:
        d_exe = self.base / "exe_dir"
        d_cwd = self.base / "cwd_dir"
        d_state = self.base / "state_dir"
        d_desk = self.base / "desk_dir"
        d_default = self.base / "default_dir"
        for d in (d_exe, d_cwd, d_state, d_desk, d_default):
            d.mkdir(parents=True, exist_ok=True)
            (d / "pc_agent_config.json").write_text('{"token":"t"}', encoding="utf-8")

        # state & desktop pointers
        iw.save_install_state(d_state, "v1.01", state_file=self.state_file)
        (self.desktop_dir / iw.DESKTOP_SHORTCUT_NAME).write_text(
            f'@echo off\r\ncd /d "{d_desk}"\r\n', encoding="utf-8"
        )

        # 1. exe_dir wins
        self.assertEqual(
            iw.detect_existing_install_dir(d_exe, d_cwd, self.state_file, self.desktop_dir, d_default),
            d_exe.resolve(),
        )
        # 2. cwd wins when exe_dir empty
        empty_dir = self.base / "empty"
        empty_dir.mkdir()
        self.assertEqual(
            iw.detect_existing_install_dir(empty_dir, d_cwd, self.state_file, self.desktop_dir, d_default),
            d_cwd.resolve(),
        )
        # 3. state_file wins when exe_dir & cwd empty
        self.assertEqual(
            iw.detect_existing_install_dir(empty_dir, empty_dir, self.state_file, self.desktop_dir, d_default),
            d_state.resolve(),
        )
        # 4. desktop shortcut wins when state missing
        self.state_file.unlink()
        self.assertEqual(
            iw.detect_existing_install_dir(empty_dir, empty_dir, self.state_file, self.desktop_dir, d_default),
            d_desk.resolve(),
        )
        # 5. default dir wins when shortcut missing
        (self.desktop_dir / iw.DESKTOP_SHORTCUT_NAME).unlink()
        self.assertEqual(
            iw.detect_existing_install_dir(empty_dir, empty_dir, self.state_file, self.desktop_dir, d_default),
            d_default.resolve(),
        )

    def test_source_assets_dir_not_mistaken_for_install(self) -> None:
        src_only = self.base / "assets"
        _make_bundle(src_only, version="v1.05", with_exe=False)
        self.assertIsNone(iw.inspect_install_dir(src_only))

    def test_fresh_install_and_inplace_upgrade_preserves_config_and_token(self) -> None:
        target = self.base / "installed"
        bundle_v1 = _make_bundle(self.base / "bundle_v1", version="v1.01", with_exe=True)
        r1 = iw.perform_install(
            target=target,
            port=8765,
            token="KEEP-THIS-TOKEN-123",
            bundle_dir=bundle_v1,
            create_shortcut=True,
            open_firewall=False,
            start_after=False,
            stop_existing=False,
            state_file=self.state_file,
            desktop_dir=self.desktop_dir,
        )
        self.assertEqual(r1["mode"], "install")
        self.assertFalse(r1["preserved_token"])
        self.assertEqual(r1["version"], "v1.01")

        # Simulate user customization in pc_agent_config.json
        cfg_path = target / "pc_agent_config.json"
        cfg = json.loads(cfg_path.read_text(encoding="utf-8"))
        cfg["default_cwd"] = r"E:\projects"
        cfg["allowed_roots"] = [r"E:\projects"]
        cfg["created_at"] = 1700000000
        cfg["custom_note"] = "keep-me"
        cfg_path.write_text(json.dumps(cfg, indent=2), encoding="utf-8")

        # Now upgrade with v1.05
        bundle_v2 = _make_bundle(self.base / "bundle_v2", version="v1.05", with_exe=True)
        r2 = iw.perform_install(
            target=target,
            port=8765,
            token="KEEP-THIS-TOKEN-123",
            bundle_dir=bundle_v2,
            create_shortcut=True,
            open_firewall=False,
            start_after=False,
            stop_existing=False,
            state_file=self.state_file,
            desktop_dir=self.desktop_dir,
        )
        self.assertEqual(r2["mode"], "upgrade")
        self.assertTrue(r2["preserved_token"])
        self.assertEqual(r2["previous_version"], "v1.01")
        self.assertEqual(r2["version"], "v1.05")

        # Verify files overwritten
        self.assertIn('VERSION = "v1.05"', (target / "pc_agent.py").read_text(encoding="utf-8"))
        self.assertEqual((target / "act_layer.py").read_text(encoding="utf-8"), "# act v1.05\n")
        self.assertEqual((target / "pty_layer.py").read_text(encoding="utf-8"), "# pty v1.05\n")
        self.assertEqual((target / "pc_agent.exe").read_bytes(), b"EXE-v1.05")

        # Verify config preserved
        new_cfg = json.loads(cfg_path.read_text(encoding="utf-8"))
        self.assertEqual(new_cfg["token"], "KEEP-THIS-TOKEN-123")
        self.assertEqual(new_cfg["port"], 8765)
        self.assertEqual(new_cfg["default_cwd"], r"E:\projects")
        self.assertEqual(new_cfg["allowed_roots"], [r"E:\projects"])
        self.assertEqual(new_cfg["created_at"], 1700000000)
        self.assertEqual(new_cfg["custom_note"], "keep-me")

        # Verify launcher bat does NOT hardcode GB_PC_TOKEN
        bat_text = (target / "start_pc_agent.bat").read_text(encoding="utf-8")
        self.assertNotIn("GB_PC_TOKEN", bat_text)
        self.assertNotIn("KEEP-THIS-TOKEN-123", bat_text)
        desk_bat = (self.desktop_dir / iw.DESKTOP_SHORTCUT_NAME).read_text(encoding="utf-8")
        self.assertNotIn("GB_PC_TOKEN", desk_bat)
        self.assertEqual(iw.parse_desktop_shortcut_dir(self.desktop_dir), target)

    def test_safe_replace_file_fallback_on_permission_error(self) -> None:
        src = self.base / "src.bin"
        dst = self.base / "dst.bin"
        src.write_bytes(b"NEW-DATA")
        dst.write_bytes(b"OLD-DATA")

        real_replace = iw.os.replace
        calls = {"count": 0}

        def flaky_replace(a, b):
            calls["count"] += 1
            if calls["count"] <= 2 and Path(a).name.endswith(".new") and Path(b) == dst:
                raise PermissionError("locked")
            return real_replace(a, b)

        with mock.patch.object(iw.os, "replace", side_effect=flaky_replace):
            iw.safe_replace_file(src, dst, retries=2, delay=0.01)

        self.assertEqual(dst.read_bytes(), b"NEW-DATA")
        self.assertFalse((self.base / "dst.bin.new").exists())


if __name__ == "__main__":
    unittest.main()
