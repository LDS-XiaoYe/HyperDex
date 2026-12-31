#!/system/bin/sh
# Called serially by the watcher. Keep the recovery marker until injection is verified.
set -eu
state=/data/adb/odex_index
zn=/data/adb/ksu/bin/znctl
marker=$state/restore-artd
wrapper=/data/adb/modules/zygisk_lsposed/bin/dex2oat64
unset CLASSPATH
restart_artd() {
    prev=$(pidof artd || true)
    setprop ctl.restart artd || return 1
    for n in $(seq 1 25); do
        sleep 0.2
        pid=$(pidof artd || true)
        [ -n "$pid" ] && [ "$pid" != "$prev" ] || continue
        if [ "$1" = native ]; then
            sleep 1
            [ -r "/proc/$pid/maps" ] || return 1
            if grep -q zygisk_lsposed "/proc/$pid/maps"; then return 1; fi
            return 0
        fi
        if grep -q zygisk_lsposed "/proc/$pid/maps"; then return 0; fi
    done
    return 1
}
restore() {
    if "$zn" znmod enable zygisk_lsposed artd && restart_artd hooked; then
        rm -f "$marker"
        echo "artd restored"
    else
        echo "ERROR: artd restore pending, use module action"
        exit 2
    fi
}
if [ -f "$marker" ]; then restore; fi
[ "$1" = recover ] && exit 0
pkg=$1
apk=$2
fd=$3
[ -x "$zn" ] && [ -f "$wrapper" ] || { echo "skip: precondition failed line $LINENO"; exit 3; }
pid=$(pidof artd)
[ "$(readlink "/proc/$pid/fd/$fd")" = "$wrapper" ] || { echo "skip: precondition failed line $LINENO"; exit 3; }
actual=$(pm path "$pkg" | head -1)
[ "$actual" = "package:$apk" ] || { echo "skip: cannot confirm installed APK"; exit 3; }
# Re-read the current scope after confirming the APK, before changing artd.
CLASSPATH="${0%/*}/index.jar" /system/bin/app_process /system/bin HyperDex eligible "$pkg" ||
    { echo "skip: package no longer eligible"; exit 3; }
[ ! -f /data/adb/modules/odex_index/disable ] && [ ! -f /data/adb/modules/odex_index/remove ] || { echo "skip: precondition failed line $LINENO"; exit 3; }
now=$(date +%s)
last=$(cat "$state/$pkg.attempt" 2>/dev/null || echo 0)
[ $((now-last)) -ge 21600 ] || { echo "$pkg cooldown"; exit 4; }
echo "$now" > "$state/$pkg.attempt"
echo "$pkg retrying speed-profile"
touch "$marker"
trap restore EXIT
trap 'exit 1' HUP INT TERM
"$zn" znmod disable zygisk_lsposed artd
restart_artd native
timeout 120 pm compile -m speed-profile -f --primary-dex "$pkg"
