#!/usr/bin/env python3
"""Pack GattaCore Kotlin source into searchable text shards and sync to Google Drive."""
from __future__ import annotations
import argparse
import os
import subprocess
import sys
from collections import defaultdict
from pathlib import Path

DEFAULT_ROOT = Path("/storage/emulated/0/GattaCore/src")
DEFAULT_OUT = Path.home() / ".cache/gatta/gdrive-pack"
REMOTE = "gdrive:GattaCore源码"
EXCLUDE_DIRS = {".git", ".gradle", ".idea", "build", "test", "androidTest", "_archive-20261201"}
MAX_SHARD_BYTES = 180 * 1024

def bucket_name(rel_path: str) -> str:
    p = rel_path.replace("\\", "/")
    marker = "io/gatta/core/"
    sub = p.split(marker, 1)[1] if marker in p else p
    parts = sub.split("/")
    if len(parts) == 1: return "core_root"
    if parts[0] == "ui" and len(parts) >= 3: return f"ui_{parts[1]}"
    if parts[0] == "agent" and len(parts) >= 3: return f"agent_{parts[1]}"
    if parts[0] == "data" and len(parts) >= 3: return f"data_{parts[1]}"
    return parts[0]

def run(cmd: list[str]) -> subprocess.CompletedProcess[str]:
    return subprocess.run(cmd, text=True, stdout=subprocess.PIPE, stderr=subprocess.STDOUT)

def create_pack(root: Path, out_dir: Path) -> tuple[int, int]:
    src = root / "app/src/main/kotlin"
    if not src.is_dir():
        raise FileNotFoundError(f"Kotlin source directory not found: {src}")
    out_dir.mkdir(parents=True, exist_ok=True)
    for old in out_dir.glob("*.txt"):
        old.unlink()
    buckets: dict[str, list[tuple[str, Path]]] = defaultdict(list)
    for dp, dns, fns in os.walk(src):
        dns[:] = [d for d in dns if d not in EXCLUDE_DIRS]
        for fn in sorted(fns):
            if fn.endswith(".kt"):
                fp = Path(dp) / fn
                buckets[bucket_name(fp.relative_to(root).as_posix())].append((fp.relative_to(root).as_posix(), fp))
    index = ["# GATTA CORE SOURCE INDEX (FOR GOOGLE DRIVE)\n",
             f"# SOURCE: {src}\n", f"# KT FILES: {sum(map(len, buckets.values()))}\n\n"]
    total_bytes = 0
    for bname in sorted(buckets):
        entries = sorted(buckets[bname], key=lambda x: x[0])
        part = 1
        blocks: list[str] = []
        size = 0
        rels: list[str] = []
        def flush() -> None:
            nonlocal part, blocks, size, rels, total_bytes
            if not blocks: return
            filename = f"{bname}_p{part:02d}.txt"
            body = f"# SHARD: {filename} | FILES: {len(rels)}\n\n" + "".join(blocks)
            target = out_dir / filename
            target.write_text(body, encoding="utf-8")
            total_bytes += target.stat().st_size
            index.extend(f"{rel}  -->  {filename}\n" for rel in rels)
            part += 1; blocks = []; size = 0; rels = []
        for rel, fp in entries:
            block = f"\n==================== FILE: {rel} ====================\n{fp.read_text(encoding='utf-8', errors='replace')}\n"
            block_size = len(block.encode("utf-8"))
            if blocks and size + block_size > MAX_SHARD_BYTES: flush()
            blocks.append(block); size += block_size; rels.append(rel)
        flush()
    (out_dir / "00_FILE_INDEX.txt").write_text("".join(index), encoding="utf-8")
    return sum(map(len, buckets.values())), total_bytes

def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("action", choices=("status", "sync"), nargs="?", default="sync")
    parser.add_argument("--source", type=Path, default=DEFAULT_ROOT)
    parser.add_argument("--output", type=Path, default=DEFAULT_OUT)
    args = parser.parse_args()
    if args.action == "status":
        for cmd in (("rclone", "version"), ("rclone", "lsd", "gdrive:")):
            result = run(list(cmd)); print(result.stdout, end="")
            if result.returncode: return result.returncode
        return 0
    try:
        count, byte_count = create_pack(args.source, args.output)
    except Exception as exc:
        print(f"PACK_FAILED: {exc}", file=sys.stderr); return 2
    print(f"Packed {count} Kotlin files into {len(list(args.output.glob('*.txt')))} text files ({byte_count / 1024:.1f} KiB)")
    result = run(["rclone", "sync", str(args.output), REMOTE, "--transfers", "4", "--checkers", "4", "--drive-chunk-size", "2M", "--stats-one-line", "-v"])
    print(result.stdout, end="")
    if result.returncode:
        print(f"SYNC_FAILED: exit={result.returncode}", file=sys.stderr); return result.returncode
    check = run(["rclone", "check", str(args.output), REMOTE, "--size-only"])
    print(check.stdout, end="")
    return check.returncode

if __name__ == "__main__":
    raise SystemExit(main())
