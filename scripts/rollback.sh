#!/usr/bin/env bash
# Restores a device from a backup directory created by deploy.sh.
#
# Two scenarios, taken from the backup MANIFEST:
# - migration: verify the installed app matches the backup's recorded build, uninstall
#   app.lingxi.assistant, restore the stock vendor watchdog files, whitelist and
#   accessibility settings, and re-enable/reinstall the stock bridge package.
# - upgrade: same-package rollback. The previous APK recorded at deploy time is reinstalled
#   over the current one with `pm install -r -d`, preserving app data. No uninstall happens.
#   Vendor files, guard services, RECORD_AUDIO and accessibility settings are restored from
#   the backup REGARDLESS of whether pm install succeeds, so the device is never left with
#   stopped watchdogs.
#
# All checks (device identity, complete manifest, per-file sha256, installed-APK match,
# scenario prerequisites) run BEFORE any mutation. Backups without a complete MANIFEST are
# refused because they cannot be verified. Stale /data/local/tmp staging files are removed
# before pushing, so optional files absent from the backup can never restore old content.
#
# Environment:
# - TVBOX_ADB  required, explicit ADB serial (must match the backup's serial)
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
. "$ROOT/scripts/deploy_common.sh"

if [ "$#" -ne 1 ]; then
  printf 'Usage: %s BUILD_BACKUP_DIRECTORY\n' "$0" >&2
  exit 2
fi
BACKUP="$1"
[ -d "$BACKUP" ] || die "backup directory not found: $BACKUP"

require_serial
device_preflight
verify_manifest

# The installed app must be exactly the build this backup recorded, in BOTH scenarios.
verify_current_matches_backup

# ---- Mutation phase. ----
install_mount_trap

stop_guards() {
adb_shell setprop ctl.stop sharjeck_wake_watchdog || true
adb_shell setprop ctl.stop lingxi_network_guard || true
adb_shell setprop ctl.stop lingxi_screen_bridge || true
adb_shell 'ps -ef | grep -F "/vendor/bin/lingxi-network-guard" | grep -v grep | while read -r user pid rest; do kill "$pid"; done' || true
adb_shell 'ps -ef | grep -F "/vendor/bin/lingxi-screen-bridge" | grep -v grep | while read -r user pid rest; do kill "$pid"; done' || true
# The old bridge may not know about the stream directory. Only remove it if empty.
adb_shell 'rmdir /data/local/tmp/lingxi_screen_stream 2>/dev/null' || true
}
# Remove stale staging files so optional backups marked "absent" can never restore
# leftover content from an earlier run.
adb_shell 'rm -f /data/local/tmp/lingxi-watchdog-old /data/local/tmp/lingxi-whitelist-old /data/local/tmp/lingxi-watchdog-old.rc /data/local/tmp/lingxi-network-guard-old /data/local/tmp/lingxi_network_guard.rc-old /data/local/tmp/lingxi-screen-bridge-old /data/local/tmp/lingxi_screen_bridge.rc-old /data/local/tmp/lingxi-prev.apk' || true

stage_backup_vendor_files() {
  adb -s "$SERIAL" push "$BACKUP/sharjeck-wake-watchdog.old" /data/local/tmp/lingxi-watchdog-old >/dev/null \
    || die "cannot stage sharjeck-wake-watchdog.old"
  adb -s "$SERIAL" push "$BACKUP/tvbox-background-whitelist.conf.old" /data/local/tmp/lingxi-whitelist-old >/dev/null \
    || die "cannot stage tvbox-background-whitelist.conf.old"
  adb -s "$SERIAL" push "$BACKUP/sharjeck_wake_watchdog.rc.old" /data/local/tmp/lingxi-watchdog-old.rc >/dev/null \
    || die "cannot stage sharjeck_wake_watchdog.rc.old"
  local file
  for file in lingxi-network-guard lingxi_network_guard.rc lingxi-screen-bridge lingxi_screen_bridge.rc; do
    if [ -s "$BACKUP/$file.old" ]; then
      adb -s "$SERIAL" push "$BACKUP/$file.old" "/data/local/tmp/$file-old" >/dev/null \
        || die "cannot stage $file"
    fi
  done
}

restore_vendor_partition() {
  remount_vendor_rw
  adb_shell 'cp /data/local/tmp/lingxi-watchdog-old /vendor/bin/sharjeck-wake-watchdog; cp /data/local/tmp/lingxi-whitelist-old /vendor/etc/tvbox-background-whitelist.conf; cp /data/local/tmp/lingxi-watchdog-old.rc /vendor/etc/init/sharjeck_wake_watchdog.rc; if [ -s /data/local/tmp/lingxi-network-guard-old ]; then cp /data/local/tmp/lingxi-network-guard-old /vendor/bin/lingxi-network-guard; else rm -f /vendor/bin/lingxi-network-guard; fi; if [ -s /data/local/tmp/lingxi_network_guard.rc-old ]; then cp /data/local/tmp/lingxi_network_guard.rc-old /vendor/etc/init/lingxi_network_guard.rc; else rm -f /vendor/etc/init/lingxi_network_guard.rc; fi; if [ -s /data/local/tmp/lingxi-screen-bridge-old ]; then cp /data/local/tmp/lingxi-screen-bridge-old /vendor/bin/lingxi-screen-bridge; else rm -f /vendor/bin/lingxi-screen-bridge; fi; if [ -s /data/local/tmp/lingxi_screen_bridge.rc-old ]; then cp /data/local/tmp/lingxi_screen_bridge.rc-old /vendor/etc/init/lingxi_screen_bridge.rc; else rm -f /vendor/etc/init/lingxi_screen_bridge.rc; fi; chown root:root /vendor/bin/sharjeck-wake-watchdog /vendor/etc/tvbox-background-whitelist.conf /vendor/etc/init/sharjeck_wake_watchdog.rc; chmod 755 /vendor/bin/sharjeck-wake-watchdog; chmod 644 /vendor/etc/tvbox-background-whitelist.conf /vendor/etc/init/sharjeck_wake_watchdog.rc; sync' \
    || die "cannot restore vendor files from $BACKUP"
  remount_vendor_ro
}

start_guards() {
  adb_shell setprop ctl.start sharjeck_wake_watchdog || true
  adb_shell setprop ctl.start lingxi_network_guard || true
  adb_shell setprop ctl.start lingxi_screen_bridge || true
  # A restored init .rc is not re-parsed until reboot; start the guards directly when they
  # are not already running.
  adb_shell 'if ! ps -ef | grep -F "/vendor/bin/lingxi-network-guard" | grep -v grep >/dev/null; then /vendor/bin/lingxi-network-guard >/dev/null 2>&1 </dev/null & fi' || true
  adb_shell 'if ! ps -ef | grep -F "/vendor/bin/lingxi-screen-bridge" | grep -v grep >/dev/null; then /vendor/bin/lingxi-screen-bridge >/dev/null 2>&1 </dev/null & fi' || true
}

restore_accessibility_settings() {
  local old_accessibility
  old_accessibility="$(tr -d '\r' < "$BACKUP/accessibility-services.old")"
  adb_shell settings put secure enabled_accessibility_services "$old_accessibility"
  if [ -n "$RB_ACCESSIBILITY_ENABLED" ] && [ "$RB_ACCESSIBILITY_ENABLED" != "none" ]; then
    adb_shell settings put secure accessibility_enabled "$RB_ACCESSIBILITY_ENABLED"
  fi
}

stage_backup_vendor_files
if [ "$RB_SCENARIO" = "upgrade" ]; then
  adb -s "$SERIAL" push "$BACKUP/prev-app.apk" /data/local/tmp/lingxi-prev.apk >/dev/null \
    || die "cannot stage the previous APK"
  stop_guards
  install_rc=0
  adb_shell pm install -r -d /data/local/tmp/lingxi-prev.apk || install_rc=$?
  adb_shell rm -f /data/local/tmp/lingxi-prev.apk || true
  # Restore the pre-upgrade device state even when the APK reinstall failed; the device
  # must never be left with stopped watchdogs or revoked permissions.
  restore_vendor_partition
  start_guards
  if [ "$(manifest_value record_audio_granted)" = true ]; then
    adb_shell pm grant "$NEW_PACKAGE" android.permission.RECORD_AUDIO
  else
    adb_shell pm revoke "$NEW_PACKAGE" android.permission.RECORD_AUDIO
  fi
  restore_accessibility_settings
  adb_shell cmd activity start-foreground-service --user 0 -n "$NEW_SERVICE" || true
  if [ "$install_rc" != "0" ]; then
    die "pm install of the previous APK failed (rc=$install_rc); vendor files, guards, RECORD_AUDIO and accessibility were restored, but the newer build is still installed"
  fi
  printf 'Rolled back %s to the previous APK recorded in %s (app data preserved).\n' "$NEW_PACKAGE" "$BACKUP"
  exit 0
fi

# Migration rollback: remove the new app and restore the stock bridge environment.
stop_guards
adb_shell am force-stop "$NEW_PACKAGE"
adb -s "$SERIAL" uninstall "$NEW_PACKAGE" >/dev/null
restore_vendor_partition
adb_shell 'rm -f /data/local/tmp/lingxi_screen_bridge/*; rmdir /data/local/tmp/lingxi_screen_bridge 2>/dev/null' || true
restore_accessibility_settings
adb_shell cmd package install-existing "$OLD_PACKAGE" \
  || { [ -s "$BACKUP/old-wake.apk" ] && adb -s "$SERIAL" install -r "$BACKUP/old-wake.apk" >/dev/null; } \
  || die "cannot restore the stock bridge package $OLD_PACKAGE"
adb_shell setprop ctl.start sharjeck_wake_watchdog
adb_shell cmd activity start-foreground-service --user 0 -n "$OLD_SERVICE"
printf 'Restored %s from %s.\n' "$OLD_PACKAGE" "$BACKUP"
