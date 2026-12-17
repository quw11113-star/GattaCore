#!/system/bin/sh
# Gatta Core 看门狗
# 修复：旧实现遇到残留锁目录无条件 exit 0，导致重启后不再巡检。
# 新增：写 state.json 供 App 管理界面读取。

MODDIR=${0%/*}
STATE=/data/adb/gatta-core
LOCK="$STATE/run/watchdog.lock"
OWNER="$LOCK/owner"
PACKAGE=io.gatta.core
SERVICE=io.gatta.core/.core.boot.GattaCoreAnchorService
HEARTBEAT=/data/user/0/io.gatta.core/files/gatta-core/boot/heartbeat
STATEFILE="$STATE/state.json"
START_TIMEOUT=400
MAX_RETRIES=3

mkdir -p "$STATE/run" "$STATE/log"
chmod 0700 "$STATE" "$STATE/log" "$STATE/run"

log() { echo "$(date '+%Y-%m-%d %H:%M:%S') watchdog: $*"; }
now() { date +%s; }
mtime() { stat -c %Y "$1" 2>/dev/null || echo 0; }
package_pid() { pidof "$PACKAGE" 2>/dev/null | awk '{print $1}'; }

release_lock() {
    if [ -f "$OWNER" ] && [ "$(cat "$OWNER" 2>/dev/null)" = "$$" ]; then
        rm -f "$OWNER" 2>/dev/null
        rmdir "$LOCK" 2>/dev/null
    fi
}

acquire_lock() {
    if mkdir "$LOCK" 2>/dev/null; then
        echo "$$" > "$OWNER"
        return 0
    fi
    held=$(cat "$OWNER" 2>/dev/null)
    if [ -z "$held" ]; then
        log "stale lock without owner; reclaiming"
        rm -rf "$LOCK" 2>/dev/null
    elif kill -0 "$held" 2>/dev/null; then
        log "lock held by live pid=$held; skipping"
        return 1
    else
        log "stale lock held by dead pid=$held; reclaiming"
        rm -rf "$LOCK" 2>/dev/null
    fi
    mkdir "$LOCK" 2>/dev/null || return 1
    echo "$$" > "$OWNER"
    return 0
}

# 写状态文件：原子替换，避免 App 读到半截 JSON。
write_state() {
    status="$1"
    detail="$2"
    pid=$(package_pid)
    hb=$(mtime "$HEARTBEAT")
    hb_age=0
    [ "$hb" -gt 0 ] && hb_age=$(( $(now) - hb ))
    tmp="$STATEFILE.tmp.$$"
    {
        echo "{"
        echo "  \"schemaVersion\": 1,"
        echo "  \"status\": \"$status\","
        echo "  \"detail\": \"$detail\","
        echo "  \"pid\": \"${pid:-}\","
        echo "  \"heartbeatAgeSeconds\": $hb_age,"
        echo "  \"watchdogPid\": $$,"
        echo "  \"updatedAt\": $(now),"
        echo "  \"updatedAtText\": \"$(date '+%Y-%m-%d %H:%M:%S')\","
        echo "  \"moduleVersion\": \"$(cat "$MODDIR/module.version" 2>/dev/null)\""
        echo "}"
    } > "$tmp" 2>/dev/null && mv -f "$tmp" "$STATEFILE" 2>/dev/null
    chmod 0644 "$STATEFILE" 2>/dev/null
}

cleanup_runtime() {
    rm -f "$STATE/run"/*.sock "$STATE/run/gatta-core.pid" 2>/dev/null
}

terminate_stale() {
    pid=$(package_pid)
    if [ -n "$pid" ]; then
        log "terminating unresponsive process pid=$pid"
        am force-stop --user 0 "$PACKAGE" >/dev/null 2>&1 || kill -TERM "$pid" 2>/dev/null
        sleep 3
        pid=$(package_pid)
        [ -z "$pid" ] || kill -KILL "$pid" 2>/dev/null
    fi
    cleanup_runtime
}

launch_and_wait() {
    rm -f "$HEARTBEAT" 2>/dev/null
    started=$(now)
    log "starting Gatta Core anchor"
    am start-foreground-service --user 0 -n "$SERVICE" -a io.gatta.core.action.GATTA_CORE_WAKE --es reason magisk_watchdog >/dev/null 2>&1 || return 1
    waited=0
    while [ "$waited" -lt "$START_TIMEOUT" ]; do
        stamp=$(mtime "$HEARTBEAT")
        pid=$(package_pid)
        if [ -n "$pid" ] && [ "$stamp" -ge "$started" ]; then
            log "handshake accepted pid=$pid in ${waited}s"
            return 0
        fi
        sleep 5
        waited=$((waited + 5))
    done
    log "no heartbeat after ${START_TIMEOUT}s"
    return 1
}

acquire_lock || exit 0

write_state "boot_wait" "waiting for sys.boot_completed"

# Android boot readiness has the same hard upper bound.
waited=0
while [ "$(getprop sys.boot_completed)" != "1" ] && [ "$waited" -lt "$START_TIMEOUT" ]; do
    sleep 5
    waited=$((waited + 5))
done
if [ "$(getprop sys.boot_completed)" != "1" ]; then
    log "system boot incomplete after ${START_TIMEOUT}s; exiting"
    write_state "failed" "boot not completed within ${START_TIMEOUT}s"
    release_lock
    exit 1
fi

attempt=1
while [ "$attempt" -le "$MAX_RETRIES" ]; do
    if launch_and_wait; then
        write_state "running" "anchor started (attempt $attempt)"
        break
    fi
    terminate_stale
    if [ "$attempt" -ge "$MAX_RETRIES" ]; then
        log "retry limit reached; exiting"
        write_state "failed" "retry limit reached"
        release_lock
        exit 1
    fi
    write_state "retrying" "attempt $attempt failed, backing off"
    sleep $((attempt * 10))
    attempt=$((attempt + 1))
done

while [ ! -f "$MODDIR/disable" ] && [ ! -f "$MODDIR/remove" ]; do
    sleep 60
    pid=$(package_pid)
    stamp=$(mtime "$HEARTBEAT")
    age=$(( $(now) - stamp ))
    if [ -z "$pid" ] || [ "$stamp" -le 0 ] || [ "$age" -gt "$START_TIMEOUT" ]; then
        log "health check failed pid=${pid:-none} heartbeat_age=${age}s"
        write_state "recovering" "health check failed pid=${pid:-none} age=${age}s"
        terminate_stale
        if ! launch_and_wait; then
            terminate_stale
            log "recovery failed; exiting for bounded failure"
            write_state "failed" "recovery failed"
            release_lock
            exit 1
        fi
        write_state "running" "recovered"
    else
        write_state "running" "healthy"
    fi
done
log "module disabled or scheduled for removal; exiting"
write_state "stopped" "module disabled or scheduled for removal"
release_lock
