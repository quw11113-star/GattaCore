#!/usr/bin/env python3
"""
Gatta Core 全仓库多语言体检脚本：
1. 扫描 app/src/main/res/values/*.xml 里是否还有漏翻的中文
2. 扫描 app/src/main/kotlin/io/gatta/core/ui/ 下所有 .kt 文件里写死的中文 UI 文案
   （自动跳过注释、日志、搜索 keywords）

用法（在项目根目录运行）：
  python3 scripts/scan_i18n_issues.py
  python3 scripts/scan_i18n_issues.py --top 50 --details
"""
import argparse
import re
import xml.etree.ElementTree as ET
from collections import defaultdict
from pathlib import Path

CJK_RE = re.compile(r"[\u4e00-\u9fff]")
STRING_LITERAL_RE = re.compile(r'"((?:[^"\\]|\\.)*)"')

IGNORE_LINE_PATTERNS = [
    re.compile(r"\bkeywords\s*="),
    re.compile(r"AndroidAgentLogger\."),
    re.compile(r"\bLog\.[diwev]\("),
    re.compile(r"^\s*(//|\*|/\*)"),
]


def strip_block_comments(code: str) -> str:
    return re.sub(r"/\*.*?\*/", lambda m: "\n" * m.group(0).count("\n"), code, flags=re.DOTALL)


def scan_default_xml(res_values_dir: Path):
    leaks = []
    if not res_values_dir.is_dir():
        return leaks
    for xml_file in sorted(res_values_dir.glob("*.xml")):
        try:
            tree = ET.parse(xml_file)
        except Exception as e:
            leaks.append((xml_file.name, "<XML_PARSE_ERROR>", str(e)))
            continue
        root = tree.getroot()
        for el in root.findall("string"):
            if el.attrib.get("translatable") == "false":
                continue
            txt = "".join(el.itertext())
            if CJK_RE.search(txt):
                leaks.append((xml_file.name, el.attrib.get("name", "?"), txt.strip()))
        for pl in root.findall("plurals"):
            for item in pl.findall("item"):
                txt = "".join(item.itertext())
                if CJK_RE.search(txt):
                    leaks.append((xml_file.name, f"{pl.attrib.get('name', '?')}[{item.attrib.get('quantity', '')}]", txt.strip()))
    return leaks


def scan_ui_kotlin(ui_root: Path):
    findings = defaultdict(list)
    if not ui_root.is_dir():
        return findings
    for kt_file in sorted(ui_root.rglob("*.kt")):
        raw = kt_file.read_text(encoding="utf-8", errors="replace")
        cleaned = strip_block_comments(raw)
        for lineno, line in enumerate(cleaned.splitlines(), start=1):
            code_part = line.split("//")[0] if "//" in line and "://" not in line else line
            if any(p.search(code_part) for p in IGNORE_LINE_PATTERNS):
                continue
            for m in STRING_LITERAL_RE.finditer(code_part):
                val = m.group(1)
                if CJK_RE.search(val):
                    findings[kt_file].append((lineno, val))
    return findings


def main():
    parser = argparse.ArgumentParser(description="Scan Gatta Core for remaining i18n issues")
    parser.add_argument("--repo", default=".", help="Project root directory")
    parser.add_argument("--top", type=int, default=40, help="Show top N Kotlin files with hardcoded Chinese")
    parser.add_argument("--details", action="store_true", help="Print every matched string literal")
    args = parser.parse_args()

    root = Path(args.repo).resolve()
    values_dir = root / "app/src/main/res/values"
    ui_dir = root / "app/src/main/kotlin/io/gatta/core/ui"

    print("============================================================")
    print(" 1. 默认英文翻译表 (res/values/*.xml) 漏翻检查")
    print("============================================================")
    xml_leaks = scan_default_xml(values_dir)
    if not xml_leaks:
        print("  [OK] 默认英文表已彻底清零中文！")
    else:
        print(f"  [WARN] 发现 {len(xml_leaks)} 条默认英文表里混入中文：")
        for fname, key, txt in xml_leaks[:50]:
            print(f"    - {fname} :: {key} = {txt[:50]!r}")
        if len(xml_leaks) > 50:
            print(f"    ... 还有 {len(xml_leaks) - 50} 条未展开")

    print("\n============================================================")
    print(" 2. UI 界面 Kotlin 代码硬编码中文统计")
    print("============================================================")
    kt_findings = scan_ui_kotlin(ui_dir)
    total_files = len(kt_findings)
    total_hits = sum(len(v) for v in kt_findings.values())
    if total_hits == 0:
        print("  [OK] UI 代码里已无硬编码中文！")
    else:
        print(f"  [WARN] 共 {total_files} 个文件、{total_hits} 处疑似硬编码中文（按数量降序）：\n")
        ranked = sorted(kt_findings.items(), key=lambda kv: len(kv[1]), reverse=True)
        for kt_file, items in ranked[:args.top]:
            rel = kt_file.relative_to(root)
            print(f"  [{len(items):3d} 处] {rel}")
            if args.details:
                for lineno, val in items:
                    print(f"         L{lineno}: {val!r}")
        if len(ranked) > args.top:
            print(f"\n  ... 其余 {len(ranked) - args.top} 个文件已省略，可加 --top 999 --details 查看全部")


if __name__ == "__main__":
    main()
