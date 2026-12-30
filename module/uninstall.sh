#!/system/bin/sh
STATE=/data/adb/odex_index
[ -d "$STATE" ] || exit 0
echo stop > "$STATE/request"
CLASSPATH="${0%/*}/index.jar" /system/bin/app_process /system/bin HyperDex rollback >>"$STATE/service.log" 2>&1
