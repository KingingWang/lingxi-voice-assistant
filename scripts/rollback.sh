#!/usr/bin/env bash
set -euo pipefail

if [ "$#" -ne 1 ]; then
  printf 'Usage: %s BUILD_BACKUP_DIRECTORY\n' "$0" >&2
  exit 2
fi
BACKUP="$1"
if [ -z "${TVBOX_ADB:-}" ]; then
  printf 'Set TVBOX_ADB to the explicit ADB serial, for example 192.168.1.100:5555.\n' >&2
  exit 2
fi
SERIAL="$TVBOX_ADB"
OLD_PACKAGE="com.kingingwang.sharjeckwake"
NEW_PACKAGE="app.lingxi.assistant"
OLD_SERVICE="com.kingingwang.sharjeckwake/.WakeService"
test -d "$BACKUP"
test -f "$BACKUP/accessibility-services.old"

adb connect "$SERIAL" >/dev/null
adb -s "$SERIAL" shell setprop ctl.stop sharjeck_wake_watchdog || true
adb -s "$SERIAL" shell setprop ctl.stop lingxi_network_guard || true
adb -s "$SERIAL" shell setprop ctl.stop lingxi_screen_bridge || true
adb -s "$SERIAL" shell 'ps -ef | grep -F "/vendor/bin/lingxi-network-guard" | grep -v grep | while read -r user pid rest; do kill "$pid"; done' || true
adb -s "$SERIAL" shell 'ps -ef | grep -F "/vendor/bin/lingxi-screen-bridge" | grep -v grep | while read -r user pid rest; do kill "$pid"; done' || true
adb -s "$SERIAL" shell am force-stop "$NEW_PACKAGE"
adb -s "$SERIAL" uninstall "$NEW_PACKAGE" || true
adb -s "$SERIAL" push "$BACKUP/sharjeck-wake-watchdog.old" /data/local/tmp/lingxi-watchdog-old >/dev/null
adb -s "$SERIAL" push "$BACKUP/tvbox-background-whitelist.conf.old" /data/local/tmp/lingxi-whitelist-old >/dev/null
adb -s "$SERIAL" push "$BACKUP/sharjeck_wake_watchdog.rc.old" /data/local/tmp/lingxi-watchdog-old.rc >/dev/null
adb -s "$SERIAL" push "$BACKUP/lingxi-network-guard.old" /data/local/tmp/lingxi-network-guard-old >/dev/null 2>&1 || true
adb -s "$SERIAL" push "$BACKUP/lingxi_network_guard.rc.old" /data/local/tmp/lingxi_network_guard.rc-old >/dev/null 2>&1 || true
adb -s "$SERIAL" push "$BACKUP/lingxi-screen-bridge.old" /data/local/tmp/lingxi-screen-bridge-old >/dev/null 2>&1 || true
adb -s "$SERIAL" push "$BACKUP/lingxi_screen_bridge.rc.old" /data/local/tmp/lingxi_screen_bridge.rc-old >/dev/null 2>&1 || true
adb -s "$SERIAL" shell 'echo 1 > /sys/class/remount/need_remount 2>/dev/null; mount -o remount,rw /vendor'
adb -s "$SERIAL" shell 'cp /data/local/tmp/lingxi-watchdog-old /vendor/bin/sharjeck-wake-watchdog; cp /data/local/tmp/lingxi-whitelist-old /vendor/etc/tvbox-background-whitelist.conf; cp /data/local/tmp/lingxi-watchdog-old.rc /vendor/etc/init/sharjeck_wake_watchdog.rc; if [ -s /data/local/tmp/lingxi-network-guard-old ]; then cp /data/local/tmp/lingxi-network-guard-old /vendor/bin/lingxi-network-guard; else rm -f /vendor/bin/lingxi-network-guard; fi; if [ -s /data/local/tmp/lingxi_network_guard.rc-old ]; then cp /data/local/tmp/lingxi_network_guard.rc-old /vendor/etc/init/lingxi_network_guard.rc; else rm -f /vendor/etc/init/lingxi_network_guard.rc; fi; if [ -s /data/local/tmp/lingxi-screen-bridge-old ]; then cp /data/local/tmp/lingxi-screen-bridge-old /vendor/bin/lingxi-screen-bridge; else rm -f /vendor/bin/lingxi-screen-bridge; fi; if [ -s /data/local/tmp/lingxi_screen_bridge.rc-old ]; then cp /data/local/tmp/lingxi_screen_bridge.rc-old /vendor/etc/init/lingxi_screen_bridge.rc; else rm -f /vendor/etc/init/lingxi_screen_bridge.rc; fi; chown root:root /vendor/bin/sharjeck-wake-watchdog /vendor/etc/tvbox-background-whitelist.conf /vendor/etc/init/sharjeck_wake_watchdog.rc; chmod 755 /vendor/bin/sharjeck-wake-watchdog; chmod 644 /vendor/etc/tvbox-background-whitelist.conf /vendor/etc/init/sharjeck_wake_watchdog.rc; sync'
adb -s "$SERIAL" shell 'mount -o remount,ro /vendor' || true
adb -s "$SERIAL" shell 'rm -f /data/local/tmp/lingxi_screen_bridge/*; rmdir /data/local/tmp/lingxi_screen_bridge 2>/dev/null' || true
old_accessibility="$(tr -d '\r' < "$BACKUP/accessibility-services.old")"
adb -s "$SERIAL" shell settings put secure enabled_accessibility_services "$old_accessibility"
adb -s "$SERIAL" shell cmd package install-existing "$OLD_PACKAGE" || \
  adb -s "$SERIAL" install -r "$BACKUP/old-wake.apk"
adb -s "$SERIAL" shell setprop ctl.start sharjeck_wake_watchdog
adb -s "$SERIAL" shell cmd activity start-foreground-service --user 0 -n "$OLD_SERVICE"
printf 'Restored %s.\n' "$OLD_PACKAGE"
