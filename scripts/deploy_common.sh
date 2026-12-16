# Shared preflight, backup-manifest and mount helpers for deploy.sh and rollback.sh.
#
# Sourced by both scripts; not executable on its own. Callers must run under
# `set -euo pipefail` and define ROOT (repository root) and SERIAL (via require_serial).
#
# Safety contract (plan item A7):
# - Every device-identity, package, version and backup check happens BEFORE any mutation.
# - Backups carry a MANIFEST with device identity, scenario and per-file sha256 so rollback
#   can refuse incomplete or corrupted backups instead of half-restoring a device.
# - /vendor is remounted read-write only inside a trap-guarded window; any exit path
#   (success, failure, interrupt) remounts it read-only again.
# - No application data or credentials are ever pulled; only APKs, vendor scripts,
#   init files, the whitelist and accessibility settings.

OLD_PACKAGE="com.kingingwang.sharjeckwake"
NEW_PACKAGE="app.lingxi.assistant"
NEW_SERVICE="app.lingxi.assistant/.wake.WakeService"
OLD_SERVICE="com.kingingwang.sharjeckwake/.WakeService"
EXPECTED_SDK="28"
ALLOWED_MODELS="SK-L1002 SK_L1002"

# Android build tools such as apksigner invoke `java` from PATH. A configured JAVA_HOME is
# therefore preferred before the APK signature gate.
if [ -n "${JAVA_HOME:-}" ] && [ -x "${JAVA_HOME}/bin/java" ]; then
  PATH="${JAVA_HOME}/bin:${PATH}"
  export PATH
fi

die() {
  printf 'ERROR: %s\n' "$*" >&2
  exit 1
}

adb_shell() {
  # A successful last chmod/sync must not mask an earlier failed vendor copy.
  case "$1" in
    'cp /data/local/tmp/'*|'mkdir -p /data/local/tmp/'*)
      adb -s "$SERIAL" shell "set -e; $1" | tr -d '\r' ;;
    *) adb -s "$SERIAL" shell "$@" | tr -d '\r' ;;
  esac
}

require_serial() {
  if [ -z "${TVBOX_ADB:-}" ]; then
    printf 'Set TVBOX_ADB to the explicit ADB serial, for example 192.168.1.100:5555.\n' >&2
    exit 2
  fi
  SERIAL="$TVBOX_ADB"
}

# Verifies the exact target device before anything is written. Refuses unknown models,
# wrong API levels and non-root shells instead of best-effort continuing.
device_preflight() {
  adb connect "$SERIAL" >/dev/null || true
  local state
  state="$(adb -s "$SERIAL" get-state 2>/dev/null || true)"
  [ "$state" = "device" ] || die "device $SERIAL is not ready (adb get-state: '${state:-none}')"
  MODEL="$(adb_shell getprop ro.product.model)"
  case "$MODEL" in
    SK-L1002|SK_L1002) ;;
    *) die "unexpected device model: '${MODEL:-unknown}' (allowed: $ALLOWED_MODELS)" ;;
  esac
  SDK="$(adb_shell getprop ro.build.version.sdk)"
  [ "$SDK" = "$EXPECTED_SDK" ] || die "unexpected Android API level: '${SDK:-unknown}' (expected $EXPECTED_SDK)"
  FINGERPRINT="$(adb_shell getprop ro.build.fingerprint)"
  [ -n "$FINGERPRINT" ] || die "cannot identify the target firmware"
  [ "$(adb_shell id -u)" = "0" ] || die "adb shell is not root on $SERIAL; the rooted SK_L1002 target is required"
}

package_installed() {
  local out
  out="$(adb_shell pm path "$1" 2>/dev/null || true)"
  case "$out" in
    package:*) return 0 ;;
  esac
  return 1
}

package_path() {
  adb_shell pm path "$1" | sed -n 's/^package://p' | head -n1
}

package_version_code() {
  adb_shell dumpsys package "$1" | sed -n 's/.*versionCode=\([0-9][0-9]*\).*/\1/p' | head -n1
}

package_signature() {
  adb_shell dumpsys package "$1" | sed -n 's/.*signatures=[^[]*\[\([0-9a-fA-F]*\)\].*/\1/p' | head -n1
}

file_sha256() {
  sha256sum "$1" | awk '{print $1}'
}

# Locates an Android build tool. Resolution order:
# 1. explicit override env var (LINGXI_AAPT / LINGXI_APKSIGNER),
# 2. the highest-versioned build-tools directory under ANDROID_HOME/ANDROID_SDK_ROOT,
# 3. PATH. Prints an empty string when the tool cannot be found; callers must fail
# closed on unknown rather than deploying an unverified APK.
find_build_tool() {
  local tool="$1" override_var override sdk candidate
  override_var="LINGXI_$(printf '%s' "$tool" | tr '[:lower:]' '[:upper:]')"
  override="${!override_var:-}"
  if [ -n "$override" ]; then
    if [ -x "$override" ]; then
      printf '%s\n' "$override"
      return 0
    fi
    die "$override_var points to a non-executable file: $override"
  fi
  sdk="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
  if [ -n "$sdk" ] && [ -d "$sdk/build-tools" ]; then
    candidate="$(ls -1 "$sdk/build-tools" 2>/dev/null | sort -V | tail -n1)"
    if [ -n "$candidate" ] && [ -x "$sdk/build-tools/$candidate/$tool" ]; then
      printf '%s\n' "$sdk/build-tools/$candidate/$tool"
      return 0
    fi
  fi
  command -v "$tool" 2>/dev/null || true
}

# versionCode of a local APK, read with aapt. Empty when not parseable.
apk_version_code() {
  "$1" dump badging "$2" 2>/dev/null \
    | sed -n "s/^package: name='app\\.lingxi\\.assistant' .*versionCode='\([0-9][0-9]*\)'.*/\1/p"
}

# SHA-256 certificate digest of the first signer, read with apksigner. Empty when unknown.
apk_cert_digest() {
  "$1" verify --print-certs "$2" 2>/dev/null \
    | sed -n 's/^Signer #1 certificate SHA-256 digest: //p' | head -n1
}

# Copies one device file into the backup directory and records it in the manifest.
# required=1 aborts the whole run before any mutation when the file is missing or empty.
backup_remote_file() {
  local remote="$1" name="$2" required="$3"
  if adb_shell cat "$remote" > "$BACKUP/$name" 2>/dev/null && [ -s "$BACKUP/$name" ]; then
    manifest_add_file "$name"
    return 0
  fi
  rm -f "$BACKUP/$name"
  if [ "$required" = "1" ] || ! adb_shell "test ! -e $remote"; then
    die "required device file missing or empty: $remote (aborted before any device change)"
  fi
  MANIFEST_FILES+=("$name absent")
  return 0
}

MANIFEST_FILES=()

manifest_add_file() {
  local f="$BACKUP/$1"
  if [ -s "$f" ]; then
    MANIFEST_FILES+=("$1 $(file_sha256 "$f")")
  else
    MANIFEST_FILES+=("$1 absent")
  fi
}

write_manifest() {
  {
    printf 'version=1\n'
    printf 'stamp=%s\n' "$STAMP"
    printf 'scenario=%s\n' "$SCENARIO"
    printf 'serial=%s\n' "$SERIAL"
    printf 'model=%s\n' "$MODEL"
    printf 'sdk=%s\n' "$SDK"
    printf 'fingerprint=%s\n' "${FINGERPRINT:-unknown}"
    printf 'new_apk_sha256=%s\n' "${NEW_APK_SHA256:-none}"
    printf 'new_version_code=%s\n' "${NEW_VERSION_CODE:-none}"
    printf 'new_apk_signature=%s\n' "${NEW_APK_SIGNATURE:-none}"
    printf 'installed_version_code=%s\n' "${INSTALLED_VERSION_CODE:-none}"
    printf 'installed_signature=%s\n' "${INSTALLED_SIGNATURE:-none}"
    printf 'accessibility_enabled=%s\n' "${ACCESSIBILITY_ENABLED_OLD:-none}"
    printf 'record_audio_granted=%s\n' "${RECORD_AUDIO_GRANTED:-none}"
    printf 'files:\n'
    local line
    for line in ${MANIFEST_FILES[@]+"${MANIFEST_FILES[@]}"}; do
      printf '%s\n' "$line"
    done
  } > "$BACKUP/MANIFEST"
}

manifest_value() {
  sed -n "s/^$1=//p" "$BACKUP/MANIFEST" | head -n1
}

require_backup_file() {
  [ -s "$BACKUP/$1" ] || die "backup is incomplete: $1 is missing or empty; refusing to change the device"
}

# Validates a backup directory against the device it is about to be applied to.
# Sets RB_* variables. Runs entirely before any mutation.
verify_manifest() {
  [ -f "$BACKUP/MANIFEST" ] || die "backup has no MANIFEST: $BACKUP (backups from older script versions cannot be verified; refusing to change the device)"
  local key
  for key in version stamp scenario serial model sdk fingerprint new_apk_sha256 \
      new_version_code new_apk_signature installed_version_code installed_signature \
      accessibility_enabled record_audio_granted; do
    grep -q "^$key=" "$BACKUP/MANIFEST" \
      || die "backup MANIFEST is incomplete: missing '$key'; refusing to change the device"
  done
  grep -qx 'files:' "$BACKUP/MANIFEST" \
    || die "backup MANIFEST is incomplete: missing the files section"
  [ -n "$(sed -n '/^files:$/,$p' "$BACKUP/MANIFEST" | tail -n +2 | sed -n '1p')" ] \
    || die "backup MANIFEST is incomplete: no file entries"
  RB_SCENARIO="$(manifest_value scenario)"
  case "$RB_SCENARIO" in
    migration|upgrade) ;;
    *) die "unknown backup scenario: '${RB_SCENARIO:-}'" ;;
  esac
  RB_SERIAL="$(manifest_value serial)"
  [ "$RB_SERIAL" = "$SERIAL" ] || die "backup was created for serial '$RB_SERIAL', current TVBOX_ADB is '$SERIAL'"
  RB_MODEL="$(manifest_value model)"
  [ "$RB_MODEL" = "$MODEL" ] || die "backup was created on model '$RB_MODEL', current device is '$MODEL'"
  RB_SDK="$(manifest_value sdk)"
  [ "$RB_SDK" = "$SDK" ] || die "backup was created on API level '$RB_SDK', current device is '$SDK'"
  [ "$(manifest_value version)" = 1 ] || die "unsupported manifest version"
  [ "$(manifest_value fingerprint)" = "$FINGERPRINT" ] || die "device firmware changed"
  RB_ACCESSIBILITY_ENABLED="$(manifest_value accessibility_enabled)"
  RB_NEW_APK_SHA256="$(manifest_value new_apk_sha256)"
  RB_NEW_VERSION_CODE="$(manifest_value new_version_code)"
  local in_files=0 line name hash actual apk=prev-app.apk
  [ "$RB_SCENARIO" != migration ] || apk=old-wake.apk
  local expected=("$apk" sharjeck-wake-watchdog.old sharjeck_wake_watchdog.rc.old
    tvbox-background-whitelist.conf.old accessibility-services.old
    lingxi-network-guard.old lingxi_network_guard.rc.old lingxi-screen-bridge.old lingxi_screen_bridge.rc.old)
  for name in "${expected[@]}"; do
    [ "$(awk -v file="$name" '$1 == file {n++} END {print n+0}' "$BACKUP/MANIFEST")" = 1 ] \
      || die "backup MANIFEST is incomplete: $name"
  done
  while IFS= read -r line; do
    [ -n "$line" ] || continue
    if [ "$line" = "files:" ]; then in_files=1; continue; fi
    [ "$in_files" = "1" ] || continue
    name="${line%% *}"
    hash="${line#* }"
    [[ "$name" =~ ^[a-zA-Z0-9_.-]+$ ]] && [ ! -L "$BACKUP/$name" ] \
      || die "invalid backup entry"
    if [ "$hash" = "absent" ]; then
      [ ! -e "$BACKUP/$name" ] || die "unexpected backup file: $name"
      continue
    fi
    [ -s "$BACKUP/$name" ] || die "backup file missing: $name"
    actual="$(file_sha256 "$BACKUP/$name")"
    [ "$actual" = "$hash" ] || die "backup file corrupted: $name (sha256 mismatch)"
  done < "$BACKUP/MANIFEST"
  for name in "${expected[@]:0:5}"; do require_backup_file "$name"; done
  [[ "$RB_ACCESSIBILITY_ENABLED" =~ ^(0|1|null)$ ]] || die "invalid accessibility switch"
  [[ "$(<"$BACKUP/accessibility-services.old")" =~ ^[[:alnum:]._:/-]*$ ]] \
    || die "unexpected accessibility settings"
}

# Pulls the currently installed $NEW_PACKAGE APK and refuses the rollback when the device
# runs a different build than the one this backup recorded. Applies to BOTH scenarios:
# a migration rollback must not uninstall an app version it has no record of, and an
# upgrade rollback must not reinstall prev-app.apk over an unknown newer build.
verify_current_matches_backup() {
  local cur_path tmpdir cur_sha cur_vc
  package_installed "$NEW_PACKAGE" \
    || die "$NEW_PACKAGE is not installed; there is nothing to roll back"
  cur_path="$(package_path "$NEW_PACKAGE")"
  [ -n "$cur_path" ] || die "cannot resolve the installed path of $NEW_PACKAGE"
  tmpdir="$(mktemp -d)"
  if ! adb -s "$SERIAL" pull "$cur_path" "$tmpdir/current.apk" >/dev/null; then
    rm -rf "$tmpdir"
    die "cannot pull the installed $NEW_PACKAGE APK for verification; refusing to change the device"
  fi
  cur_sha="$(file_sha256 "$tmpdir/current.apk")"
  rm -rf "$tmpdir"
  [ "$cur_sha" = "$RB_NEW_APK_SHA256" ] \
    || die "the installed $NEW_PACKAGE APK does not match the build recorded in this backup; the device runs a different version - use the backup created by that deployment instead"
  cur_vc="$(package_version_code "$NEW_PACKAGE")"
  if [ -z "$cur_vc" ] || [ "$cur_vc" != "$RB_NEW_VERSION_CODE" ]; then
    die "installed versionCode ($cur_vc) differs from the backup record ($RB_NEW_VERSION_CODE); refusing rollback"
  fi
}

VENDOR_RW=0

install_mount_trap() {
  trap 'remount_vendor_ro' EXIT
  trap 'exit 130' INT
  trap 'exit 143' TERM
}

remount_vendor_rw() {
  adb_shell 'echo 1 > /sys/class/remount/need_remount 2>/dev/null; mount -o remount,rw /vendor' \
    || die "cannot remount /vendor read-write; device left unchanged"
  VENDOR_RW=1
}

remount_vendor_ro() {
  if [ "$VENDOR_RW" = "1" ]; then
    adb_shell 'mount -o remount,ro /vendor' || die "cannot restore read-only /vendor; check device immediately"
    VENDOR_RW=0
  fi
}
