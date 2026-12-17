#!/system/bin/sh
MODDIR=${0%/*}
STATE=/data/adb/gatta-core
mkdir -p "$STATE/log" "$STATE/run"
chmod 0700 "$STATE" "$STATE/log" "$STATE/run"
LOG="$STATE/log/boot.log"
[ ! -f "$LOG" ] || [ "$(wc -c < "$LOG" 2>/dev/null)" -lt 262144 ] || mv -f "$LOG" "$LOG.1"
if [ -x "$MODDIR/bootstrap.sh" ]; then
  "$MODDIR/bootstrap.sh" >>"$LOG" 2>&1 &
elif [ -x "$MODDIR/watchdog.sh" ]; then
  "$MODDIR/watchdog.sh" >>"$LOG" 2>&1 &
fi
exit 0