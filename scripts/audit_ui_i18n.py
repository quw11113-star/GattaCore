#!/usr/bin/env python3
"""
Gatta Core UI 国际化查漏脚本 (v1.00)
功能：
  1. 扫描 app/src/main/kotlin 下 UI 文件中的硬编码中文字符串（自动跳过注释与日志行）；
  2. 校验 values / values-b+zh+Hans / values-b+zh+Hant 的 strings_gatta.xml key 对齐；
  3. 检查 values-b+zh+Hant 下的常见简体字泄漏。
"""

from __future__ import annotations

import argparse
import re
import xml.etree.ElementTree as ET
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
KT_ROOT = ROOT / "app" / "src" / "main" / "kotlin"
RES_ROOT = ROOT / "app" / "src" / "main" / "res"

V100_TARGETS = {
    "InstrumentPaperOnboardingScreen.kt",
    "NextSkeletonApp.kt",
    "InstrumentChatRedesign.kt",
    "InstrumentDotMatrixEngine.kt",
    "InstrumentSideTimeline.kt",
    "CapabilityHubScreen.kt",
    "AgentMemoryScreen.kt",
    "PcControlSettingsScreen.kt",
    "PermissionHealthScreen.kt",
}

STR_LITERAL_RE = re.compile(r'"([^"\\]*(?:\\.[^"\\]*)*)"')
CJK_RE = re.compile(r"[\u4e00-\u9fff]")
LOG_LINE_RE = re.compile(r"\b(Log\.[a-z]|AndroidAgentLogger|println|Timber\.)")
LANG_AUTONYM_RE = re.compile(r"^(简体中文|繁體中文|中文|English)$")
SIMPLIFIED_HINTS = re.compile(r"[异步后台预处设置连接文件权限终端览载启闭]")


def strip_block_comments(text: str) -> str:
    return re.sub(r"/\*.*?\*/", lambda m: "\n" * m.group(0).count("\n"), text, flags=re.S)


def scan_kotlin_file(path: Path) -> list[tuple[int, str]]:
    raw = strip_block_comments(path.read_text(encoding="utf-8", errors="replace"))
    hits: list[tuple[int, str]] = []
    for lineno, line in enumerate(raw.splitlines(), start=1):
        code = line.split("//", 1)[0]
        if not code.strip() or LOG_LINE_RE.search(code):
            continue
        for m in STR_LITERAL_RE.finditer(code):
            lit = m.group(1).strip()
            if not lit or not CJK_RE.search(lit):
                continue
            if LANG_AUTONYM_RE.match(lit):
                continue
            hits.append((lineno, lit))
    return hits


def check_xml_resources() -> int:
    errors = 0
    locales = {
        "en": RES_ROOT / "values" / "strings_gatta.xml",
        "zh-Hans": RES_ROOT / "values-b+zh+Hans" / "strings_gatta.xml",
        "zh-Hant": RES_ROOT / "values-b+zh+Hant" / "strings_gatta.xml",
    }
    key_sets: dict[str, set[str]] = {}
    for lang, xml_path in locales.items():
        if not xml_path.exists():
            print(f"[XML-ERR] missing: {xml_path.relative_to(ROOT)}")
            errors += 1
            key_sets[lang] = set()
            continue
        tree = ET.parse(xml_path)
        keys = {el.attrib["name"] for el in tree.getroot().findall("string") if "name" in el.attrib}
        key_sets[lang] = keys
        print(f"[XML] {lang:7s} strings_gatta.xml : {len(keys)} keys")

    all_keys = set().union(*key_sets.values())
    for lang, keys in key_sets.items():
        missing = sorted(all_keys - keys)
        if missing:
            errors += len(missing)
            print(f"[XML-ERR] {lang} missing {len(missing)} keys: {', '.join(missing[:10])}")

    for xml_name in ("strings.xml", "strings_gatta.xml"):
        hant = RES_ROOT / "values-b+zh+Hant" / xml_name
        if not hant.exists():
            continue
        tree = ET.parse(hant)
        leaks = []
        for el in tree.getroot().findall("string"):
            val = "".join(el.itertext())
            if SIMPLIFIED_HINTS.search(val):
                leaks.append((el.attrib.get("name", "?"), val[:40]))
        if leaks:
            print(f"[HANT-WARN] {xml_name} has {len(leaks)} potential simplified-char entries:")
            for k, v in leaks[:15]:
                print(f"  - {k}: {v}")
    return errors


def main() -> None:
    parser = argparse.ArgumentParser(description="Audit hardcoded Chinese strings in UI Kotlin files")
    parser.add_argument("--batch", choices=["all", "v1.00"], default="all")
    parser.add_argument("--check-xml", action="store_true")
    args = parser.parse_args()

    total_hits = 0
    file_hits: list[tuple[Path, list[tuple[int, str]]]] = []
    for fp in sorted(KT_ROOT.rglob("*.kt")):
        rel_str = str(fp.relative_to(KT_ROOT)).replace("\\", "/")
        if "/ui/" not in f"/{rel_str}":
            continue
        if args.batch == "v1.00":
            if fp.name not in V100_TARGETS and not fp.name.startswith("Instrument"):
                continue
        hits = scan_kotlin_file(fp)
        if hits:
            total_hits += len(hits)
            file_hits.append((fp, hits))

    print(f"=== UI Hardcoded Chinese Audit (batch={args.batch}) ===")
    print(f"Matched files: {len(file_hits)}, total string literals: {total_hits}")
    for fp, hits in file_hits:
        print(f"\n[{len(hits):3d}] {fp.relative_to(ROOT)}")
        for lineno, lit in hits[:20]:
            print(f"  L{lineno}: {lit[:60]}")
        if len(hits) > 20:
            print(f"  ... (+{len(hits) - 20} more)")

    if args.check_xml:
        print("\n=== XML Resource Alignment Check ===")
        check_xml_resources()


if __name__ == "__main__":
    main()
