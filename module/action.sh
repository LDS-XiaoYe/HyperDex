#!/system/bin/sh
STATE=/data/adb/odex_index
sh "${0%/*}/boot-completed.sh"
sleep 1
echo scan > "$STATE/request"
sleep 2
tail -n 12 "$STATE/service.log"
