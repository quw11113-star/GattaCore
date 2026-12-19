#!/system/bin/sh
set -eu
BASE='/storage/emulated/0/AI-Bus/应用源码/ClaudeCore框架源码'
BACKUP='/storage/emulated/0/AI-Bus/应用源码/ClaudeCore框架源码-backup-ui-chat-20261117-223420'
STAMP=$(date +%Y%m%d-%H%M%S)
[ -d "$BACKUP" ] || { echo "backup not found: $BACKUP" >&2; exit 1; }
mv "$BASE" "${BASE}-before-restore-${STAMP}"
cp -a "$BACKUP" "$BASE"
echo "restored: $BASE"
echo "previous source kept at: ${BASE}-before-restore-${STAMP}"
