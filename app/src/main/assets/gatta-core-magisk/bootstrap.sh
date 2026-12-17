#!/system/bin/sh
# Gatta Core 开机锚点
# 修复：旧实现遇到残留锁目录会无条件 exit 0，导致重启后 watchdog 永远不再拉起。
# 现在先验证锁持有者是否存活，死者清锁，只有真正持有者才跳过。

MODDIR=${0%/*}
STATE=/data/adb/gatta-core
LOCK="$STATE/run/bootstrap.lock"
OWNER="$LOCK/owner"
PACKAGE=io.gatta.core

mkdir -p "$STATE/run" "$STATE/log"
chmod 0700 "$STATE" "$STATE/log" "$STATE/run"

log() { echo "$(date '+%Y-%m-%d %H:%M:%S') bootstrap: $*"; }

# 清理解锁：只有自己持有时才删，避免误删别人的。
release_lock() {
    if [ -f "$OWNER" ] && [ "$(cat "$OWNER" 2>/dev/null)" = "$$" ]; then
        rm -f "$OWNER" 2>/dev/null
        rmdir "$LOCK" 2>/dev/null
    fi
}

# 获取锁：残留且持有者已死则清理后重试。
acquire_lock() {
    if mkdir "$LOCK" 2>/dev/null; then
        echo "$$" > "$OWNER"
        return 0
    fi
    # 锁已存在：判断持有者是否还活着
    held=$(cat "$OWNER" 2>/dev/null)
    if [ -z "$held" ]; then
        log "stale lock without owner; reclaiming"
        rm -rf "$LOCK" 2>/dev/null
    elif kill -0 "$held" 2>/dev/null; then
        log "lock held by live pid=$held; skipping this run"
        return 1
    else
        log "stale lock held by dead pid=$held; reclaiming"
        rm -rf "$LOCK" 2>/dev/null
    fi
    mkdir "$LOCK" 2>/dev/null || return 1
    echo "$$" > "$OWNER"
    return 0
}

acquire_lock || exit 0

# 不在这里用 trap 清理：脚本末尾 exec 会替换进程，trap 永远不会执行。
# 改为在退出路径上显式调用 release_lock。

# Package manager readiness is bounded to 400 seconds; never wait forever during boot.
APK=
i=0
while [ "$i" -lt 80 ]; do
    APK=$(pm path "$PACKAGE" 2>/dev/null | sed -n 's/^package://p' | head -n 1)
    [ -n "$APK" ] && break
    sleep 5
    i=$((i + 1))
done
if [ -z "$APK" ]; then
    log "package unavailable after 400 seconds; exiting"
    release_lock
    exit 1
fi

# Refresh from assets inside the installed APK. No Git repository or network is contacted.
TMP="$STATE/run/payload.$$"
rm -rf "$TMP"
mkdir -p "$TMP"
if unzip -oq "$APK" 'assets/gatta-core-magisk/*' -d "$TMP" 2>/dev/null; then
    SRC="$TMP/assets/gatta-core-magisk"
    if [ -f "$SRC/payload.sha256" ] && (cd "$SRC" && sha256sum -c payload.sha256 >/dev/null 2>&1); then
        NEW=$(cat "$SRC/module.version" 2>/dev/null)
        OLD=$(cat "$MODDIR/module.version" 2>/dev/null)
        if [ -n "$NEW" ] && [ "$NEW" != "$OLD" ]; then
            log "upgrading bundled module $OLD -> $NEW"
            cp -af "$SRC"/. "$MODDIR"/
            chmod 0755 "$MODDIR/service.sh" "$MODDIR/bootstrap.sh" "$MODDIR/watchdog.sh"
            chmod 0644 "$MODDIR/module.prop" "$MODDIR/module.version" "$MODDIR/payload.sha256"
        fi
    else
        log "bundled payload verification failed; keeping installed copy"
    fi
else
    log "unzip unavailable or extraction failed; keeping installed copy"
fi
rm -rf "$TMP"

# 先释放自己的锁再 exec，否则 exec 会带走进程号，锁永远清不掉。
release_lock
exec "$MODDIR/watchdog.sh"
