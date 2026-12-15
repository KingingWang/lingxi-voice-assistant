#!/usr/bin/env bash
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
APK="${1:-$ROOT/app/build/outputs/apk/release/app-release.apk}"
if [ -z "${TVBOX_ADB:-}" ]; then
  printf 'Set TVBOX_ADB to the explicit ADB serial, for example 192.168.1.100:5555.\n' >&2
  exit 2
fi
SERIAL="$TVBOX_ADB"
OLD_PACKAGE="com.kingingwang.sharjeckwake"
NEW_PACKAGE="app.lingxi.assistant"
NEW_SERVICE="app.lingxi.assistant/.wake.WakeService"
OLD_SERVICE="com.kingingwang.sharjeckwake/.WakeService"
STAMP="$(date +%Y%m%d-%H%M%S)"
BACKUP="$ROOT/build/deploy-backup/$STAMP"

test -f "$APK"
adb connect "$SERIAL" >/dev/null
model="$(adb -s "$SERIAL" shell getprop ro.product.model | tr -d '\r')"
case "$model" in
  SK-L1002|SK_L1002) ;;
  *) printf 'Unexpected device model: %s\n' "$model" >&2; exit 1 ;;
esac
test "$(adb -s "$SERIAL" shell id -u | tr -d '\r')" = "0"
mkdir -p "$BACKUP"
sha256sum "$APK" > "$BACKUP/new-apk.sha256"
adb -s "$SERIAL" shell pm path "$OLD_PACKAGE" | tr -d '\r' | sed 's/^package://' > "$BACKUP/old-apk-path.txt" || true
old_path="$(sed -n '1p' "$BACKUP/old-apk-path.txt")"
if [ -n "$old_path" ]; then adb -s "$SERIAL" pull "$old_path" "$BACKUP/old-wake.apk" >/dev/null; fi
adb -s "$SERIAL" shell cat /vendor/bin/sharjeck-wake-watchdog > "$BACKUP/sharjeck-wake-watchdog.old"
adb -s "$SERIAL" shell cat /vendor/etc/init/sharjeck_wake_watchdog.rc > "$BACKUP/sharjeck_wake_watchdog.rc.old"
adb -s "$SERIAL" shell cat /vendor/etc/tvbox-background-whitelist.conf > "$BACKUP/tvbox-background-whitelist.conf.old"
adb -s "$SERIAL" shell cat /vendor/bin/lingxi-network-guard > "$BACKUP/lingxi-network-guard.old" 2>/dev/null || true
adb -s "$SERIAL" shell cat /vendor/etc/init/lingxi_network_guard.rc > "$BACKUP/lingxi_network_guard.rc.old" 2>/dev/null || true
adb -s "$SERIAL" shell cat /vendor/bin/lingxi-screen-bridge > "$BACKUP/lingxi-screen-bridge.old" 2>/dev/null || true
adb -s "$SERIAL" shell cat /vendor/etc/init/lingxi_screen_bridge.rc > "$BACKUP/lingxi_screen_bridge.rc.old" 2>/dev/null || true
adb -s "$SERIAL" shell settings get secure enabled_accessibility_services | tr -d '\r' > "$BACKUP/accessibility-services.old"

printf 'Backup: %s\n' "$BACKUP"
adb -s "$SERIAL" install -r "$APK"
adb -s "$SERIAL" shell pm grant "$NEW_PACKAGE" android.permission.RECORD_AUDIO
app_gid="$(adb -s "$SERIAL" shell stat -c %g "/data/user/0/$NEW_PACKAGE" | tr -d '\r')"
test -n "$app_gid"
sed "s/__LINGXI_APP_GID__/$app_gid/g" "$ROOT/device/lingxi-screen-bridge" > "$BACKUP/lingxi-screen-bridge"
adb -s "$SERIAL" shell am force-stop "$NEW_PACKAGE"
adb -s "$SERIAL" shell setprop ctl.stop sharjeck_wake_watchdog || true
adb -s "$SERIAL" shell setprop ctl.stop lingxi_screen_bridge || true
adb -s "$SERIAL" shell setprop ctl.stop lingxi_network_guard || true
adb -s "$SERIAL" shell 'ps -ef | grep -F "/vendor/bin/lingxi-screen-bridge" | grep -v grep | while read -r user pid rest; do kill "$pid"; done' || true
adb -s "$SERIAL" shell 'ps -ef | grep -F "/vendor/bin/lingxi-network-guard" | grep -v grep | while read -r user pid rest; do kill "$pid"; done' || true
adb -s "$SERIAL" shell am force-stop "$OLD_PACKAGE"

adb -s "$SERIAL" push "$ROOT/device/sharjeck-wake-watchdog" /data/local/tmp/lingxi-watchdog >/dev/null
adb -s "$SERIAL" push "$ROOT/device/sharjeck_wake_watchdog.rc" /data/local/tmp/lingxi-watchdog.rc >/dev/null
adb -s "$SERIAL" push "$ROOT/device/lingxi-network-guard" /data/local/tmp/lingxi-network-guard >/dev/null
adb -s "$SERIAL" push "$ROOT/device/lingxi_network_guard.rc" /data/local/tmp/lingxi_network_guard.rc >/dev/null
adb -s "$SERIAL" push "$BACKUP/lingxi-screen-bridge" /data/local/tmp/lingxi-screen-bridge >/dev/null
adb -s "$SERIAL" push "$ROOT/device/lingxi_screen_bridge.rc" /data/local/tmp/lingxi_screen_bridge.rc >/dev/null
adb -s "$SERIAL" shell 'echo 1 > /sys/class/remount/need_remount 2>/dev/null; mount -o remount,rw /vendor'
adb -s "$SERIAL" shell 'cp /data/local/tmp/lingxi-watchdog /vendor/bin/sharjeck-wake-watchdog; cp /data/local/tmp/lingxi-watchdog.rc /vendor/etc/init/sharjeck_wake_watchdog.rc; cp /data/local/tmp/lingxi-network-guard /vendor/bin/lingxi-network-guard; cp /data/local/tmp/lingxi_network_guard.rc /vendor/etc/init/lingxi_network_guard.rc; cp /data/local/tmp/lingxi-screen-bridge /vendor/bin/lingxi-screen-bridge; cp /data/local/tmp/lingxi_screen_bridge.rc /vendor/etc/init/lingxi_screen_bridge.rc; chown root:root /vendor/bin/sharjeck-wake-watchdog /vendor/etc/init/sharjeck_wake_watchdog.rc /vendor/bin/lingxi-network-guard /vendor/etc/init/lingxi_network_guard.rc /vendor/bin/lingxi-screen-bridge /vendor/etc/init/lingxi_screen_bridge.rc; chmod 755 /vendor/bin/sharjeck-wake-watchdog /vendor/bin/lingxi-network-guard /vendor/bin/lingxi-screen-bridge; chmod 644 /vendor/etc/init/sharjeck_wake_watchdog.rc /vendor/etc/init/lingxi_network_guard.rc /vendor/etc/init/lingxi_screen_bridge.rc'
adb -s "$SERIAL" shell "mkdir -p /data/local/tmp/lingxi_screen_bridge; chown root:$app_gid /data/local/tmp/lingxi_screen_bridge; chmod 770 /data/local/tmp/lingxi_screen_bridge"
adb -s "$SERIAL" shell "grep -F -x '$NEW_PACKAGE' /vendor/etc/tvbox-background-whitelist.conf >/dev/null || printf '%s\n' '$NEW_PACKAGE' >> /vendor/etc/tvbox-background-whitelist.conf"
adb -s "$SERIAL" shell sync
adb -s "$SERIAL" shell 'mount -o remount,ro /vendor' || true

adb -s "$SERIAL" shell pm uninstall --user 0 "$OLD_PACKAGE" || true
adb -s "$SERIAL" shell setprop ctl.start sharjeck_wake_watchdog
adb -s "$SERIAL" shell setprop ctl.start lingxi_network_guard || true
adb -s "$SERIAL" shell setprop ctl.start lingxi_screen_bridge || true
# A newly installed init .rc is not parsed until reboot. Start it directly for this boot,
# unless init (or a previous deployment) has already started the exact guard process.
adb -s "$SERIAL" shell 'if ! ps -ef | grep -F "/vendor/bin/lingxi-network-guard" | grep -v grep >/dev/null; then /vendor/bin/lingxi-network-guard >/dev/null 2>&1 </dev/null & fi'
adb -s "$SERIAL" shell 'if ! ps -ef | grep -F "/vendor/bin/lingxi-screen-bridge" | grep -v grep >/dev/null; then /vendor/bin/lingxi-screen-bridge >/dev/null 2>&1 </dev/null & fi'
adb -s "$SERIAL" shell cmd activity start-foreground-service --user 0 -n "$NEW_SERVICE"
# Package-replace callbacks can remove a newly written accessibility entry asynchronously.
# Enable only after installation and service startup have settled, then fail deployment if the
# component does not remain in the enabled list.
sleep 1
current="$(adb -s "$SERIAL" shell settings get secure enabled_accessibility_services | tr -d '\r')"
component="$NEW_PACKAGE/.screen.ScreenAccessibilityService"
case ":$current:" in
  *":$component:"*) updated="$current" ;;
  *) if [ -z "$current" ] || [ "$current" = "null" ]; then updated="$component"; else updated="$current:$component"; fi ;;
esac
adb -s "$SERIAL" shell settings put secure accessibility_enabled 1
adb -s "$SERIAL" shell settings put secure enabled_accessibility_services "$updated"
sleep 1
enabled="$(adb -s "$SERIAL" shell settings get secure enabled_accessibility_services | tr -d '\r')"
case ":$enabled:" in
  *":$component:"*) ;;
  *) printf 'Accessibility service did not stay enabled: %s\n' "$component" >&2; exit 1 ;;
esac
printf 'Deployed %s. Configure the API key in the app before AI testing.\n' "$NEW_PACKAGE"
