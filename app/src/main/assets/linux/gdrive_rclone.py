#!/usr/bin/env python3
"""Thin rclone adapter. It does not choose files, remotes, or folders."""
import argparse
import subprocess
import sys

ACTIONS = ("list", "copy", "sync", "delete", "mkdir", "check", "about", "listremotes")

def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("action", choices=ACTIONS)
    parser.add_argument("paths", nargs="*")
    parser.add_argument("--recursive", action="store_true")
    parser.add_argument("--size-only", action="store_true")
    args = parser.parse_args()
    needed = {"list": 1, "copy": 2, "sync": 2, "delete": 1, "mkdir": 1, "check": 2, "about": 1, "listremotes": 0}[args.action]
    if len(args.paths) != needed:
        parser.error(f"{args.action} requires exactly {needed} path argument(s)")
    sub = {"list":"lsf", "copy":"copy", "sync":"sync", "delete":"delete", "mkdir":"mkdir", "check":"check", "about":"about", "listremotes":"listremotes"}[args.action]
    cmd = ["rclone", sub]
    if args.action == "list": cmd += ["--recursive"] if args.recursive else ["--max-depth", "1"]
    if args.action in {"copy", "sync"}: cmd += ["--transfers", "4", "--checkers", "4"]
    cmd += args.paths
    if args.action == "check" and args.size_only: cmd += ["--size-only"]
    try:
        p = subprocess.Popen(cmd, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, bufsize=1)
        assert p.stdout is not None
        for line in p.stdout: print(line, end="", flush=True)
        return p.wait()
    except FileNotFoundError:
        print("rclone is not installed", file=sys.stderr); return 127

if __name__ == "__main__": raise SystemExit(main())
