#!/system/bin/sh
MODDIR=${0%/*}
STATE=/data/adb/odex_index
umask 077
mkdir -p "$STATE" || exit 1
[ ! -f "$MODDIR/disable" ] && [ ! -f "$MODDIR/remove" ] || exit 0
export CLASSPATH="$MODDIR/index.jar"
setsid "$MODDIR/hyperdex" "$MODDIR" </dev/null >>"$STATE/service.log" 2>&1 &
