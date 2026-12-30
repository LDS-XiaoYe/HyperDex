#!/system/bin/sh
[ "$KSU" = true ] || abort "KernelSU required"
[ "$API" -ge 35 ] || abort "Android 15 or newer required"
[ -f /data/adb/lspd/config/dex2oat_service.db ] || abort "LSPosed dex2oat index not found"
set_perm_recursive "$MODPATH" 0 0 0755 0644
for s in boot-completed.sh action.sh uninstall.sh repair.sh; do set_perm "$MODPATH/$s" 0 0 0755; done
set_perm "$MODPATH/index.jar" 0 0 0444
ui_print "- Allowlist: /data/adb/odex_index/packages.txt"
ui_print "- On confirmed wrapper denial: temporarily restart artd, retry, restore"
