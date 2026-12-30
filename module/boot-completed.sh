#!/system/bin/sh
MODDIR=${0%/*}
STATE=/data/adb/odex_index
umask 077
mkdir -p "$STATE" || exit 1
[ -f "$STATE/packages.txt" ] || echo com.ss.android.ugc.aweme > "$STATE/packages.txt"
[ ! -f "$MODDIR/disable" ] && [ ! -f "$MODDIR/remove" ] || exit 0
export CLASSPATH="$MODDIR/index.jar"
setsid /system/bin/app_process /system/bin --nice-name=hyperdex HyperDex watch "$MODDIR" </dev/null >>"$STATE/service.log" 2>&1 &
