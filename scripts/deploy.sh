#!/usr/bin/env bash
# Deploys Lingxi to the rooted SK_L1002 Android 9 target.
#
# Two scenarios are detected before any mutation:
# - migration: the stock bridge package is still installed; it is backed up (APK + vendor
#   files) so rollback.sh can restore it later.
# - upgrade: app.lingxi.assistant is already installed; the currently installed APK is
#   pulled into the backup so a same-package rollback is possible. Downgrades are refused
#   unless LINGXI_ALLOW_DOWNGRADE=1.
#
# Environment:
# - TVBOX_ADB                 required, explicit ADB serial
# - LINGXI_AAPT / LINGXI_APKSIGNER  explicit build-tool paths (else ANDROID_HOME, else PATH)
# - LINGXI_ALLOW_DOWNGRADE=1  permit installing a lower versionCode over a higher one
# - LINGXI_BACKUP_ROOT        override backup location (default: $ROOT/build/deploy-backup)
# - LINGXI_SETTLE_SECONDS     settle delay around accessibility writes (default: 1)
# - LINGXI_ACCESSIBILITY_CHECKS  polls per connection attempt before a component rebind (default: 20)
#
# The new APK is verified locally before anything touches the device: versionCode is read
# with aapt and the signing certificate with apksigner. For upgrades the certificate must
# match the pulled installed APK. Unknown means fail closed - no deployment.
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
. "$ROOT/scripts/deploy_common.sh"

APK="${1:-$ROOT/app/build/outputs/apk/release/app-release.apk}"
[ -f "$APK" ] || die "APK not found: $APK (build it with ./gradlew assembleRelease)"
STAMP="$(date +%Y%m%d-%H%M%S)"
BACKUP_PARENT="${LINGXI_BACKUP_ROOT:-$ROOT/build/deploy-backup}"
SETTLE="${LINGXI_SETTLE_SECONDS:-1}"
ACCESSIBILITY_CHECKS="${LINGXI_ACCESSIBILITY_CHECKS:-20}"
case "$ACCESSIBILITY_CHECKS" in
  ''|*[!0-9]*|0) die "LINGXI_ACCESSIBILITY_CHECKS must be a positive integer" ;;
esac

require_serial
device_preflight

NEW_APK_SHA256="$(file_sha256 "$APK")"
AAPT="$(find_build_tool aapt)"
APKSIGNER="$(find_build_tool apksigner)"
[ -n "$AAPT" ] || die "aapt not found (set ANDROID_HOME or LINGXI_AAPT); refusing to deploy an unverified APK"
[ -n "$APKSIGNER" ] || die "apksigner not found (set ANDROID_HOME or LINGXI_APKSIGNER); refusing to deploy an unverified APK"
NEW_VERSION_CODE="$(apk_version_code "$AAPT" "$APK")"
[ -n "$NEW_VERSION_CODE" ] || die "cannot read the versionCode of $APK; refusing to deploy an unverified APK"
NEW_APK_SIGNATURE="$(apk_cert_digest "$APKSIGNER" "$APK")"
[ -n "$NEW_APK_SIGNATURE" ] || die "cannot read the signing certificate of $APK; refusing to deploy an unverified APK"

if package_installed "$NEW_PACKAGE"; then
  SCENARIO="upgrade"
else
  SCENARIO="migration"
fi

mkdir -p "$BACKUP_PARENT"
BACKUP="$(mktemp -d "$BACKUP_PARENT/$STAMP-XXXXXX")"
MANIFEST_FILES=()
INSTALLED_VERSION_CODE="none"
INSTALLED_SIGNATURE="none"
RECORD_AUDIO_GRANTED="none"

# ---- Read-only backup phase: everything here happens before the device is touched. ----
if [ "$SCENARIO" = "migration" ]; then
  package_installed "$OLD_PACKAGE" \
    || die "migration expects the stock bridge $OLD_PACKAGE to be installed; unexpected device state, refusing to change it"
  OLD_PATH="$(package_path "$OLD_PACKAGE")"
  [ -n "$OLD_PATH" ] || die "cannot resolve the installed path of $OLD_PACKAGE"
  printf '%s\n' "$OLD_PATH" > "$BACKUP/old-apk-path.txt"
  adb -s "$SERIAL" pull "$OLD_PATH" "$BACKUP/old-wake.apk" >/dev/null \
    || die "cannot pull the stock bridge APK; rollback would be impossible"
  manifest_add_file old-wake.apk
else
  CUR_PATH="$(package_path "$NEW_PACKAGE")"
  [ -n "$CUR_PATH" ] || die "cannot resolve the installed path of $NEW_PACKAGE"
  adb -s "$SERIAL" pull "$CUR_PATH" "$BACKUP/prev-app.apk" >/dev/null \
    || die "cannot pull the currently installed APK; upgrade rollback would be impossible"
  manifest_add_file prev-app.apk
  INSTALLED_VERSION_CODE="$(package_version_code "$NEW_PACKAGE")"
  [ -n "$INSTALLED_VERSION_CODE" ] || die "unknown installed version"
  INSTALLED_SIGNATURE="$(package_signature "$NEW_PACKAGE")"
  PREV_SIGNATURE="$(apk_cert_digest "$APKSIGNER" "$BACKUP/prev-app.apk")"
  [ -n "$PREV_SIGNATURE" ] \
    || die "cannot read the signing certificate of the installed APK; refusing the upgrade"
  [ "$PREV_SIGNATURE" = "$NEW_APK_SIGNATURE" ] \
    || die "signature mismatch: $APK is signed with a different certificate than the installed $NEW_PACKAGE; refusing (an uninstall would lose app data)"
  if [ -n "$INSTALLED_VERSION_CODE" ] \
      && [ "$NEW_VERSION_CODE" -lt "$INSTALLED_VERSION_CODE" ] \
      && [ "${LINGXI_ALLOW_DOWNGRADE:-0}" != "1" ]; then
    die "refusing downgrade: installed versionCode $INSTALLED_VERSION_CODE > new APK versionCode $NEW_VERSION_CODE (set LINGXI_ALLOW_DOWNGRADE=1 to override)"
  fi
  if adb_shell dumpsys package "$NEW_PACKAGE" | grep -q 'android.permission.RECORD_AUDIO: granted=true'; then
    RECORD_AUDIO_GRANTED="true"
  else
    RECORD_AUDIO_GRANTED="false"
  fi
fi

backup_remote_file /vendor/bin/sharjeck-wake-watchdog sharjeck-wake-watchdog.old 1
backup_remote_file /vendor/etc/init/sharjeck_wake_watchdog.rc sharjeck_wake_watchdog.rc.old 1
backup_remote_file /vendor/etc/tvbox-background-whitelist.conf tvbox-background-whitelist.conf.old 1
backup_remote_file /vendor/bin/lingxi-network-guard lingxi-network-guard.old 0
backup_remote_file /vendor/etc/init/lingxi_network_guard.rc lingxi_network_guard.rc.old 0
backup_remote_file /vendor/bin/lingxi-screen-bridge lingxi-screen-bridge.old 0
backup_remote_file /vendor/etc/init/lingxi_screen_bridge.rc lingxi_screen_bridge.rc.old 0

ACCESSIBILITY_SERVICES_OLD="$(adb_shell settings get secure enabled_accessibility_services)"
printf '%s\n' "$ACCESSIBILITY_SERVICES_OLD" > "$BACKUP/accessibility-services.old"
manifest_add_file accessibility-services.old
ACCESSIBILITY_ENABLED_OLD="$(adb_shell settings get secure accessibility_enabled)"

write_manifest
verify_manifest
printf 'Backup: %s (scenario: %s)\n' "$BACKUP" "$SCENARIO"

# ---- Mutation phase. From here on the mount trap keeps /vendor read-only on any exit. ----
install_mount_trap

install_flags=(-r)
if [ "${LINGXI_ALLOW_DOWNGRADE:-0}" = 1 ]; then install_flags+=(-d); fi
adb -s "$SERIAL" install "${install_flags[@]}" "$APK" >/dev/null \
  || die "adb install failed (signature mismatch or storage issue); device otherwise unchanged, backup at $BACKUP"
adb_shell pm grant "$NEW_PACKAGE" android.permission.RECORD_AUDIO \
  || die "cannot grant RECORD_AUDIO to $NEW_PACKAGE"
app_gid="$(adb_shell stat -c %g "/data/user/0/$NEW_PACKAGE")"
case "$app_gid" in
  ''|*[!0-9]*) die "cannot read a numeric app GID for $NEW_PACKAGE (got: '${app_gid:-}')" ;;
esac
sed "s/__LINGXI_APP_GID__/$app_gid/g" "$ROOT/device/lingxi-screen-bridge" > "$BACKUP/lingxi-screen-bridge"
# Package replacement already stops the old process. A second force-stop here can kill the
# new process while system_server is binding its AccessibilityService, leaving a DEAD connection.
adb_shell setprop ctl.stop sharjeck_wake_watchdog || true
adb_shell setprop ctl.stop lingxi_screen_bridge || true
adb_shell setprop ctl.stop lingxi_network_guard || true
adb_shell 'ps -ef | grep -F "/vendor/bin/lingxi-screen-bridge" | grep -v grep | while read -r user pid rest; do kill "$pid"; done' || true
adb_shell 'ps -ef | grep -F "/vendor/bin/lingxi-network-guard" | grep -v grep | while read -r user pid rest; do kill "$pid"; done' || true
if [ "$SCENARIO" = "migration" ]; then
  adb_shell am force-stop "$OLD_PACKAGE" || true
fi

# Remove any stale staged files first so a failed earlier run can never leak old content
# into the vendor copies below.
adb_shell 'rm -f /data/local/tmp/lingxi-watchdog /data/local/tmp/lingxi-watchdog.rc /data/local/tmp/lingxi-network-guard /data/local/tmp/lingxi_network_guard.rc /data/local/tmp/lingxi-screen-bridge /data/local/tmp/lingxi_screen_bridge.rc' || true
adb -s "$SERIAL" push "$ROOT/device/sharjeck-wake-watchdog" /data/local/tmp/lingxi-watchdog >/dev/null
adb -s "$SERIAL" push "$ROOT/device/sharjeck_wake_watchdog.rc" /data/local/tmp/lingxi-watchdog.rc >/dev/null
adb -s "$SERIAL" push "$ROOT/device/lingxi-network-guard" /data/local/tmp/lingxi-network-guard >/dev/null
adb -s "$SERIAL" push "$ROOT/device/lingxi_network_guard.rc" /data/local/tmp/lingxi_network_guard.rc >/dev/null
adb -s "$SERIAL" push "$BACKUP/lingxi-screen-bridge" /data/local/tmp/lingxi-screen-bridge >/dev/null
adb -s "$SERIAL" push "$ROOT/device/lingxi_screen_bridge.rc" /data/local/tmp/lingxi_screen_bridge.rc >/dev/null
remount_vendor_rw
adb_shell 'cp /data/local/tmp/lingxi-watchdog /vendor/bin/sharjeck-wake-watchdog; cp /data/local/tmp/lingxi-watchdog.rc /vendor/etc/init/sharjeck_wake_watchdog.rc; cp /data/local/tmp/lingxi-network-guard /vendor/bin/lingxi-network-guard; cp /data/local/tmp/lingxi_network_guard.rc /vendor/etc/init/lingxi_network_guard.rc; cp /data/local/tmp/lingxi-screen-bridge /vendor/bin/lingxi-screen-bridge; cp /data/local/tmp/lingxi_screen_bridge.rc /vendor/etc/init/lingxi_screen_bridge.rc; chown root:root /vendor/bin/sharjeck-wake-watchdog /vendor/etc/init/sharjeck_wake_watchdog.rc /vendor/bin/lingxi-network-guard /vendor/etc/init/lingxi_network_guard.rc /vendor/bin/lingxi-screen-bridge /vendor/etc/init/lingxi_screen_bridge.rc; chmod 755 /vendor/bin/sharjeck-wake-watchdog /vendor/bin/lingxi-network-guard /vendor/bin/lingxi-screen-bridge; chmod 644 /vendor/etc/init/sharjeck_wake_watchdog.rc /vendor/etc/init/lingxi_network_guard.rc /vendor/etc/init/lingxi_screen_bridge.rc' \
  || die "cannot install vendor files; restore from $BACKUP with scripts/rollback.sh"
adb_shell "mkdir -p /data/local/tmp/lingxi_screen_bridge; chown root:$app_gid /data/local/tmp/lingxi_screen_bridge; chmod 770 /data/local/tmp/lingxi_screen_bridge" \
  || die "cannot prepare the screen bridge directory"
adb_shell "grep -F -x '$NEW_PACKAGE' /vendor/etc/tvbox-background-whitelist.conf >/dev/null || printf '%s\n' '$NEW_PACKAGE' >> /vendor/etc/tvbox-background-whitelist.conf" \
  || die "cannot update the background whitelist"
adb_shell sync || true
remount_vendor_ro

if [ "$SCENARIO" = "migration" ]; then
  adb_shell pm uninstall --user 0 "$OLD_PACKAGE" || true
fi
adb_shell setprop ctl.start sharjeck_wake_watchdog
adb_shell setprop ctl.start lingxi_network_guard || true
adb_shell setprop ctl.start lingxi_screen_bridge || true
# A newly installed init .rc is not parsed until reboot. Start it directly for this boot,
# unless init (or a previous deployment) has already started the exact guard process.
adb_shell 'if ! ps -ef | grep -F "/vendor/bin/lingxi-network-guard" | grep -v grep >/dev/null; then /vendor/bin/lingxi-network-guard >/dev/null 2>&1 </dev/null & fi'
adb_shell 'if ! ps -ef | grep -F "/vendor/bin/lingxi-screen-bridge" | grep -v grep >/dev/null; then /vendor/bin/lingxi-screen-bridge >/dev/null 2>&1 </dev/null & fi'
adb_shell cmd activity start-foreground-service --user 0 -n "$NEW_SERVICE"

# Package-replace callbacks can remove a newly written accessibility entry asynchronously.
# Enable only after installation and service startup have settled. An authorization string is
# not sufficient: system_server must report the real connection before deployment can succeed.
sleep "$SETTLE"
current="$(adb_shell settings get secure enabled_accessibility_services)"
component="$NEW_PACKAGE/.screen.ScreenAccessibilityService"

accessibility_connected() {
  adb_shell dumpsys accessibility | grep -F 'Service[label=灵犀 AI 助手,' >/dev/null
}

wait_for_accessibility() {
  local attempt
  for ((attempt = 0; attempt < ACCESSIBILITY_CHECKS; attempt++)); do
    if accessibility_connected; then return 0; fi
    if [ "$attempt" -lt "$((ACCESSIBILITY_CHECKS - 1))" ]; then sleep "$SETTLE"; fi
  done
  return 1
}

restore_accessibility_settings() {
  adb_shell settings put secure enabled_accessibility_services "$ACCESSIBILITY_SERVICES_OLD" || true
  adb_shell settings put secure accessibility_enabled "$ACCESSIBILITY_ENABLED_OLD" || true
}

case ":$current:" in
  *":$component:"*) updated="$current" ;;
  *) if [ -z "$current" ] || [ "$current" = "null" ]; then updated="$component"; else updated="$current:$component"; fi ;;
esac
adb_shell settings put secure enabled_accessibility_services "$updated"
adb_shell settings put secure accessibility_enabled 1
sleep "$SETTLE"
enabled="$(adb_shell settings get secure enabled_accessibility_services)"
case ":$enabled:" in
  *":$component:"*) ;;
  *)
    restore_accessibility_settings
    die "accessibility service did not stay enabled: $component (previous accessibility settings restored)"
    ;;
esac
if ! wait_for_accessibility; then
  # Rebind only Lingxi; do not interrupt the other accessibility services or toggle Wi-Fi/Bluetooth.
  without=""
  IFS=':' read -r -a entries <<< "$enabled"
  for entry in ${entries[@]+"${entries[@]}"}; do
    [ -n "$entry" ] && [ "$entry" != "$component" ] || continue
    if [ -z "$without" ]; then without="$entry"; else without="$without:$entry"; fi
  done
  adb_shell settings put secure enabled_accessibility_services "$without"
  sleep "$SETTLE"
  adb_shell settings put secure enabled_accessibility_services "$updated"
  adb_shell settings put secure accessibility_enabled 1
  if ! wait_for_accessibility; then
    restore_accessibility_settings
    die "accessibility service authorized but not connected: $component (previous accessibility settings restored; backup at $BACKUP)"
  fi
fi
printf 'Deployed %s (%s). Configure the API key in the app before AI testing.\n' "$NEW_PACKAGE" "$SCENARIO"
