#!/usr/bin/env bash
# Sandbox tests for deploy.sh / rollback.sh against scripts/tests/fake-adb plus fake
# aapt/apksigner build tools. Runs entirely on the local machine: no real adb, no device,
# no network.
#
# Usage: scripts/tests/run_fake_adb_tests.sh
set -u
unset ANDROID_HOME ANDROID_SDK_ROOT LINGXI_AAPT LINGXI_APKSIGNER LINGXI_ALLOW_DOWNGRADE

HERE="$(cd "$(dirname "$0")" && pwd)"
SCRIPTS="$(cd "$HERE/.." && pwd)"
ROOT="$(cd "$SCRIPTS/.." && pwd)"
OLD_PACKAGE="com.kingingwang.sharjeckwake"
NEW_PACKAGE="app.lingxi.assistant"
COMPONENT="$NEW_PACKAGE/.screen.ScreenAccessibilityService"
DEFAULT_CERT="cafe0000cafe0000cafe0000cafe0000cafe0000cafe0000cafe0000cafe0000"

PASS=0
FAIL=0
WORK="$(mktemp -d)" || exit 1
cleanup() { [ -d "$WORK/bin" ] && rm -rf -- "$WORK"; }
trap cleanup EXIT

mkdir -p "$WORK/bin" "$WORK/tools" || exit 1
ln -s "$HERE/fake-adb" "$WORK/bin/adb" || exit 1
[ -x "$WORK/bin/adb" ] || exit 1

# Fake aapt: versionCode comes from FAKE_AAPT_VERSIONCODE (default 1, matching the repo).
cat > "$WORK/tools/aapt" <<'EOF'
#!/usr/bin/env bash
printf "package: name='app.lingxi.assistant' versionCode='%s' versionName='0.1.0'\n" \
  "${FAKE_AAPT_VERSIONCODE:-1}"
EOF
# Fake apksigner: digest comes from FAKE_CERT_<BASENAME> or FAKE_CERT_DIGEST.
cat > "$WORK/tools/apksigner" <<'EOF'
#!/usr/bin/env bash
apk="${@: -1}"
base="$(basename "$apk")"
var="FAKE_CERT_$(printf '%s' "$base" | tr 'a-z' 'A-Z' | tr -c 'A-Z0-9' '_')"
digest="${!var:-${FAKE_CERT_DIGEST:-cafe0000cafe0000cafe0000cafe0000cafe0000cafe0000cafe0000cafe0000}}"
printf 'Verifies\n'
printf 'Signer #1 certificate SHA-256 digest: %s\n' "$digest"
EOF
chmod +x "$WORK/tools/aapt" "$WORK/tools/apksigner"

printf 'fake apk payload v1\n' > "$WORK/app-release.apk"

new_device() {
  local d="$1"
  mkdir -p "$d/prop" "$d/pkg" "$d/vendor/bin" "$d/vendor/etc/init" "$d/settings" "$d/tmp"
  printf 'SK_L1002\n' > "$d/prop/model"
  printf '28\n' > "$d/prop/sdk"
  printf '0\n' > "$d/prop/uid"
  printf 'test/sk-l1002/9\n' > "$d/prop/fingerprint"
  printf '10123\n' > "$d/prop/appgid"
  printf '#!/system/bin/sh\nold watchdog\n' > "$d/vendor/bin/sharjeck-wake-watchdog"
  printf 'service sharjeck_wake_watchdog /vendor/bin/sharjeck-wake-watchdog\n' > "$d/vendor/etc/init/sharjeck_wake_watchdog.rc"
  printf 'com.other.app\n' > "$d/vendor/etc/tvbox-background-whitelist.conf"
  mkdir -p "$d/pkg/$OLD_PACKAGE"
  printf 'stock bridge apk\n' > "$d/pkg/$OLD_PACKAGE/base.apk"
  printf '/data/app/%s/base.apk\n' "$OLD_PACKAGE" > "$d/pkg/$OLD_PACKAGE/path"
  printf '5\n' > "$d/pkg/$OLD_PACKAGE/versioncode"
  printf 'bbbb2222\n' > "$d/pkg/$OLD_PACKAGE/signature"
  printf 'null\n' > "$d/settings/enabled_accessibility_services"
  printf '0\n' > "$d/settings/accessibility_enabled"
}

preinstall_new() { # $1=device $2=versionCode
  mkdir -p "$1/pkg/$NEW_PACKAGE"
  printf 'installed lingxi apk\n' > "$1/pkg/$NEW_PACKAGE/base.apk"
  printf '/data/app/%s/base.apk\n' "$NEW_PACKAGE" > "$1/pkg/$NEW_PACKAGE/path"
  printf '%s\n' "$2" > "$1/pkg/$NEW_PACKAGE/versioncode"
  printf 'aaaa1111\n' > "$1/pkg/$NEW_PACKAGE/signature"
  printf '    android.permission.RECORD_AUDIO: granted=true\n' > "$1/pkg/$NEW_PACKAGE/grants"
}

latest_backup() { ls -1dt "$1"/* 2>/dev/null | head -n1; }

start_case() {
  CASE="$1"
  DEV="$WORK/dev-$CASE"
  LOGF="$WORK/log-$CASE"
  BROOT="$WORK/backup-$CASE"
  new_device "$DEV"
  : > "$LOGF"
  mkdir -p "$BROOT"
}

# Extra "VAR=value" arguments are exported into the deploy environment.
run_deploy() {
  env PATH="$WORK/bin:$WORK/tools:$PATH" FAKE_DEV="$DEV" FAKE_ADB_LOG="$LOGF" \
      TVBOX_ADB=192.168.50.5:5555 LINGXI_SETTLE_SECONDS=0 LINGXI_BACKUP_ROOT="$BROOT" \
      "$@" bash "$SCRIPTS/deploy.sh" "$WORK/app-release.apk" >"$WORK/out-$CASE" 2>&1
}

# Same as run_deploy but WITHOUT the fake build tools on PATH (fail-closed testing).
run_deploy_notools() {
  env PATH="$WORK/bin:/usr/bin:/bin" FAKE_DEV="$DEV" FAKE_ADB_LOG="$LOGF" \
      TVBOX_ADB=192.168.50.5:5555 LINGXI_SETTLE_SECONDS=0 LINGXI_BACKUP_ROOT="$BROOT" \
      "$@" bash "$SCRIPTS/deploy.sh" "$WORK/app-release.apk" >"$WORK/out-$CASE" 2>&1
}

# $1 = backup directory; extra "VAR=value" arguments are exported.
run_rollback() {
  local backup="$1"
  shift
  env PATH="$WORK/bin:$WORK/tools:$PATH" FAKE_DEV="$DEV" FAKE_ADB_LOG="$LOGF" \
      TVBOX_ADB=192.168.50.5:5555 \
      "$@" bash "$SCRIPTS/rollback.sh" "$backup" >"$WORK/rout-$CASE" 2>&1
}

finish_case() { # $1 = 0 on pass
  if [ "$1" = "0" ]; then
    PASS=$((PASS + 1))
    printf 'PASS %s\n' "$CASE"
  else
    FAIL=$((FAIL + 1))
    printf 'FAIL %s\n' "$CASE"
    sed 's/^/    deploy output: /' "$WORK/out-$CASE" 2>/dev/null | head -5
    sed 's/^/    rollback output: /' "$WORK/rout-$CASE" 2>/dev/null | head -5
  fi
}

log_has() { grep -Eq "$1" "$LOGF"; }
log_has_not() { ! grep -Eq "$1" "$LOGF"; }
note() { printf '    %s\n' "$1" >&2; }

t_wrong_model() {
  start_case wrong_model
  printf 'OTHER-BOX\n' > "$DEV/prop/model"
  run_deploy; rc=$?
  ok=1
  [ "$rc" = "1" ] || { note "expected exit 1, got $rc"; ok=0; }
  log_has_not ' install -r ' || { note 'install happened despite wrong model'; ok=0; }
  finish_case $((1 - ok))
}

t_wrong_sdk() {
  start_case wrong_sdk
  printf '30\n' > "$DEV/prop/sdk"
  run_deploy; rc=$?
  ok=1
  [ "$rc" = "1" ] || { note "expected exit 1, got $rc"; ok=0; }
  log_has_not ' install -r ' || { note 'install happened despite wrong sdk'; ok=0; }
  finish_case $((1 - ok))
}

t_non_root() {
  start_case non_root
  printf '2000\n' > "$DEV/prop/uid"
  run_deploy; rc=$?
  ok=1
  [ "$rc" = "1" ] || { note "expected exit 1, got $rc"; ok=0; }
  log_has_not ' install -r ' || { note 'install happened despite non-root'; ok=0; }
  finish_case $((1 - ok))
}

t_fail_closed_without_build_tools() {
  start_case no_build_tools
  run_deploy_notools; rc=$?
  ok=1
  [ "$rc" = "1" ] || { note "expected exit 1, got $rc"; ok=0; }
  log_has_not ' install -r ' || { note 'install happened without APK verification'; ok=0; }
  grep -q 'aapt not found' "$WORK/out-$CASE" || { note 'missing fail-closed aapt message'; ok=0; }
  finish_case $((1 - ok))
}

t_migration_without_old_package() {
  start_case migration_without_old
  rm -rf "$DEV/pkg/$OLD_PACKAGE"
  run_deploy; rc=$?
  ok=1
  [ "$rc" = "1" ] || { note "expected exit 1, got $rc"; ok=0; }
  log_has_not ' install -r ' || { note 'install happened without stock bridge'; ok=0; }
  finish_case $((1 - ok))
}

t_missing_required_vendor_file() {
  start_case missing_vendor_file
  rm -f "$DEV/vendor/bin/sharjeck-wake-watchdog"
  run_deploy; rc=$?
  ok=1
  [ "$rc" = "1" ] || { note "expected exit 1, got $rc"; ok=0; }
  log_has_not ' install -r ' || { note 'install happened despite missing backup source'; ok=0; }
  finish_case $((1 - ok))
}

t_migration_happy() {
  start_case migration_happy
  run_deploy; rc=$?
  ok=1
  [ "$rc" = "0" ] || { note "expected exit 0, got $rc"; ok=0; }
  b="$(latest_backup "$BROOT")"
  [ -n "$b" ] && [ -f "$b/MANIFEST" ] || { note 'MANIFEST missing'; ok=0; }
  if [ -n "$b" ] && [ -f "$b/MANIFEST" ]; then
    grep -qx 'scenario=migration' "$b/MANIFEST" || { note 'wrong scenario'; ok=0; }
    grep -qx "new_apk_signature=$DEFAULT_CERT" "$b/MANIFEST" || { note 'APK cert not recorded'; ok=0; }
    grep -qx 'new_version_code=1' "$b/MANIFEST" || { note 'aapt versionCode not recorded'; ok=0; }
    [ -s "$b/old-wake.apk" ] || { note 'old-wake.apk not backed up'; ok=0; }
    [ -s "$b/sharjeck-wake-watchdog.old" ] || { note 'watchdog not backed up'; ok=0; }
    while read -r name hash; do
      [ "$hash" = "absent" ] && continue
      actual="$(sha256sum "$b/$name" | awk '{print $1}')"
      [ "$actual" = "$hash" ] || { note "manifest hash mismatch: $name"; ok=0; }
    done < <(sed -n '/^files:$/,$p' "$b/MANIFEST" | tail -n +2)
    ! grep -q '__LINGXI_APP_GID__' "$DEV/vendor/bin/lingxi-screen-bridge" \
      || { note 'GID placeholder not substituted'; ok=0; }
    grep -q '10123' "$DEV/vendor/bin/lingxi-screen-bridge" \
      || { note 'GID not written into bridge'; ok=0; }
    grep -q 'capture stream' "$DEV/vendor/bin/lingxi-screen-bridge" \
      || { note 'stream protocol missing from installed bridge'; ok=0; }
    grep -q 'exec screencap -j -d 0' "$DEV/vendor/bin/lingxi-screen-bridge" \
      || { note 'explicit primary display or streaming JPEG missing'; ok=0; }
    ! grep -q 'screencap -j .*screen_' "$DEV/vendor/bin/lingxi-screen-bridge" \
      || { note 'legacy image-file protocol installed'; ok=0; }
  fi
  grep -Fxq "$NEW_PACKAGE" "$DEV/vendor/etc/tvbox-background-whitelist.conf" \
    || { note 'whitelist not updated'; ok=0; }
  [ -d "$DEV/disabled/$OLD_PACKAGE" ] || { note 'old package not disabled'; ok=0; }
  grep -q "$COMPONENT" "$DEV/settings/enabled_accessibility_services" \
    || { note 'accessibility service not enabled'; ok=0; }
  [ "$(cat "$DEV/settings/accessibility_enabled")" = "1" ] \
    || { note 'accessibility master switch not enabled'; ok=0; }
  rw=$(grep -n 'remount,rw' "$LOGF" | head -1 | cut -d: -f1)
  ro=$(grep -n 'remount,ro' "$LOGF" | tail -1 | cut -d: -f1)
  [ -n "$rw" ] && [ -n "$ro" ] && [ "$ro" -gt "$rw" ] \
    || { note 'vendor not remounted rw then ro'; ok=0; }
  log_has 'ctl.start sharjeck_wake_watchdog' || { note 'watchdog not restarted'; ok=0; }
  log_has 'dumpsys accessibility' || { note 'real accessibility connection not checked'; ok=0; }
  log_has_not "am force-stop $NEW_PACKAGE" \
    || { note 'new app force-stopped during accessibility binding'; ok=0; }
  finish_case $((1 - ok))
}

t_accessibility_connection_failure() {
  start_case accessibility_connection_failure
  run_deploy FAKE_ACCESSIBILITY_NEVER_CONNECT=1 LINGXI_ACCESSIBILITY_CHECKS=2; rc=$?
  ok=1
  [ "$rc" = "1" ] || { note "expected exit 1, got $rc"; ok=0; }
  grep -q 'authorized but not connected' "$WORK/out-$CASE" \
    || { note 'missing real-connection failure'; ok=0; }
  [ "$(cat "$DEV/settings/accessibility_enabled")" = "0" ] \
    || { note 'master switch not restored after connection failure'; ok=0; }
  grep -q 'null' "$DEV/settings/enabled_accessibility_services" \
    || { note 'service list not restored after connection failure'; ok=0; }
  finish_case $((1 - ok))
}

t_accessibility_delayed_connection() {
  start_case accessibility_delayed_connection
  run_deploy FAKE_ACCESSIBILITY_CONNECT_AFTER=3 LINGXI_ACCESSIBILITY_CHECKS=4; rc=$?
  ok=1
  [ "$rc" = "0" ] || { note "expected exit 0, got $rc"; ok=0; }
  [ "$(cat "$DEV/settings/accessibility_polls")" = "3" ] \
    || { note 'deployment did not wait for the delayed connection'; ok=0; }
  [ ! -f "$DEV/settings/accessibility_rebound" ] \
    || { note 'delayed connection caused an unnecessary rebind'; ok=0; }
  finish_case $((1 - ok))
}

t_accessibility_component_rebind_recovers() {
  start_case accessibility_component_rebind
  run_deploy FAKE_ACCESSIBILITY_REQUIRE_REBIND=1 LINGXI_ACCESSIBILITY_CHECKS=2; rc=$?
  ok=1
  [ "$rc" = "0" ] || { note "expected exit 0, got $rc"; ok=0; }
  [ -f "$DEV/settings/accessibility_rebound" ] \
    || { note 'component was not rebound after the failed initial connection'; ok=0; }
  log_has 'dumpsys accessibility' || { note 'connection was not rechecked'; ok=0; }
  finish_case $((1 - ok))
}

t_upgrade_signature_mismatch() {
  start_case upgrade_sig_mismatch
  preinstall_new "$DEV" 1
  run_deploy FAKE_CERT_PREV_APP_APK=beef9999beef9999; rc=$?
  ok=1
  [ "$rc" = "1" ] || { note "expected exit 1, got $rc"; ok=0; }
  log_has_not ' install -r ' || { note 'install happened despite signature mismatch'; ok=0; }
  b="$(latest_backup "$BROOT")"
  [ -s "$b/prev-app.apk" ] || { note 'prev APK not pulled for verification'; ok=0; }
  grep -q 'signature mismatch' "$WORK/out-$CASE" || { note 'missing signature mismatch message'; ok=0; }
  finish_case $((1 - ok))
}

t_upgrade_blocks_downgrade() {
  start_case upgrade_downgrade
  preinstall_new "$DEV" 10
  run_deploy; rc=$?
  ok=1
  [ "$rc" = "1" ] || { note "expected exit 1, got $rc"; ok=0; }
  log_has_not ' install -r ' || { note 'downgrade was installed'; ok=0; }
  b="$(latest_backup "$BROOT")"
  [ -s "$b/prev-app.apk" ] || { note 'prev APK not backed up before refusal'; ok=0; }
  run_deploy LINGXI_ALLOW_DOWNGRADE=1; rc=$?
  [ "$rc" = "0" ] || { note "expected exit 0 with LINGXI_ALLOW_DOWNGRADE=1, got $rc"; ok=0; }
  b="$(latest_backup "$BROOT")"
  grep -qx 'scenario=upgrade' "$b/MANIFEST" || { note 'wrong scenario on override run'; ok=0; }
  grep -qx 'installed_version_code=10' "$b/MANIFEST" || { note 'installed version not recorded'; ok=0; }
  grep -qx 'record_audio_granted=true' "$b/MANIFEST" || { note 'RECORD_AUDIO state not recorded'; ok=0; }
  finish_case $((1 - ok))
}

t_upgrade_happy() {
  start_case upgrade_happy
  preinstall_new "$DEV" 1
  run_deploy; rc=$?
  ok=1
  [ "$rc" = "0" ] || { note "expected exit 0, got $rc"; ok=0; }
  b="$(latest_backup "$BROOT")"
  grep -qx 'scenario=upgrade' "$b/MANIFEST" || { note 'wrong scenario'; ok=0; }
  [ -s "$b/prev-app.apk" ] || { note 'prev-app.apk missing'; ok=0; }
  grep -qx 'installed_signature=aaaa1111' "$b/MANIFEST" || { note 'installed signature not recorded'; ok=0; }
  finish_case $((1 - ok))
}

t_deploy_failure_restores_ro_mount() {
  start_case failure_ro_mount
  run_deploy FAKE_FAIL_ON='cp /data/local/tmp/lingxi-watchdog /vendor'; rc=$?
  ok=1
  [ "$rc" = "1" ] || { note "expected exit 1, got $rc"; ok=0; }
  rw=$(grep -n 'remount,rw' "$LOGF" | head -1 | cut -d: -f1)
  ro=$(grep -n 'remount,ro' "$LOGF" | tail -1 | cut -d: -f1)
  [ -n "$rw" ] && [ -n "$ro" ] && [ "$ro" -gt "$rw" ] \
    || { note '/vendor not remounted read-only after failure'; ok=0; }
  finish_case $((1 - ok))
}

t_rollback_rejects_missing_manifest() {
  start_case rollback_no_manifest
  mkdir -p "$BROOT/legacy"
  printf 'null\n' > "$BROOT/legacy/accessibility-services.old"
  run_rollback "$BROOT/legacy"; rc=$?
  ok=1
  [ "$rc" = "1" ] || { note "expected exit 1, got $rc"; ok=0; }
  log_has_not "uninstall $NEW_PACKAGE" || { note 'device mutated without manifest'; ok=0; }
  finish_case $((1 - ok))
}

t_rollback_rejects_incomplete_manifest() {
  start_case rollback_incomplete_manifest
  run_deploy >/dev/null; rc=$?
  ok=1
  [ "$rc" = "0" ] || { note "deploy prerequisite failed: $rc"; ok=0; }
  b="$(latest_backup "$BROOT")"
  grep -v '^record_audio_granted=' "$b/MANIFEST" > "$b/MANIFEST.tmp" && mv "$b/MANIFEST.tmp" "$b/MANIFEST"
  run_rollback "$b"; rc=$?
  [ "$rc" = "1" ] || { note "expected exit 1, got $rc"; ok=0; }
  grep -q 'MANIFEST is incomplete' "$WORK/rout-$CASE" || { note 'missing incomplete-manifest message'; ok=0; }
  log_has_not "uninstall $NEW_PACKAGE" || { note 'device mutated with incomplete manifest'; ok=0; }
  finish_case $((1 - ok))
}

t_rollback_rejects_corrupt_backup() {
  start_case rollback_corrupt
  run_deploy >/dev/null; rc=$?
  ok=1
  [ "$rc" = "0" ] || { note "deploy prerequisite failed: $rc"; ok=0; }
  b="$(latest_backup "$BROOT")"
  printf 'tampered\n' >> "$b/sharjeck-wake-watchdog.old"
  run_rollback "$b"; rc=$?
  [ "$rc" = "1" ] || { note "expected exit 1, got $rc"; ok=0; }
  log_has_not "uninstall $NEW_PACKAGE" || { note 'device mutated with corrupt backup'; ok=0; }
  finish_case $((1 - ok))
}

t_rollback_rejects_wrong_device() {
  start_case rollback_wrong_device
  run_deploy >/dev/null; rc=$?
  ok=1
  [ "$rc" = "0" ] || { note "deploy prerequisite failed: $rc"; ok=0; }
  b="$(latest_backup "$BROOT")"
  printf 'SK-L1002\n' > "$DEV/prop/model"   # allowed model, but different from backup
  run_rollback "$b"; rc=$?
  [ "$rc" = "1" ] || { note "expected exit 1, got $rc"; ok=0; }
  log_has_not "uninstall $NEW_PACKAGE" || { note 'device mutated on model mismatch'; ok=0; }
  finish_case $((1 - ok))
}

t_migration_rollback_rejects_unknown_build() {
  start_case rollback_unknown_build
  run_deploy >/dev/null; rc=$?
  ok=1
  [ "$rc" = "0" ] || { note "deploy prerequisite failed: $rc"; ok=0; }
  b="$(latest_backup "$BROOT")"
  printf 'some other build\n' > "$DEV/pkg/$NEW_PACKAGE/base.apk"
  run_rollback "$b"; rc=$?
  [ "$rc" = "1" ] || { note "expected exit 1, got $rc"; ok=0; }
  grep -q 'does not match the build recorded' "$WORK/rout-$CASE" \
    || { note 'missing unknown-build message'; ok=0; }
  [ -d "$DEV/pkg/$NEW_PACKAGE" ] || { note 'package removed despite refusal'; ok=0; }
  log_has_not "uninstall $NEW_PACKAGE" || { note 'uninstall happened despite mismatch'; ok=0; }
  finish_case $((1 - ok))
}

t_rollback_migration_happy() {
  start_case rollback_migration
  run_deploy >/dev/null; rc=$?
  ok=1
  [ "$rc" = "0" ] || { note "deploy prerequisite failed: $rc"; ok=0; }
  b="$(latest_backup "$BROOT")"
  run_rollback "$b"; rc=$?
  [ "$rc" = "0" ] || { note "expected exit 0, got $rc"; ok=0; }
  [ ! -d "$DEV/pkg/$NEW_PACKAGE" ] || { note 'new package still installed'; ok=0; }
  [ -d "$DEV/pkg/$OLD_PACKAGE" ] || { note 'old package not restored'; ok=0; }
  grep -q 'old watchdog' "$DEV/vendor/bin/sharjeck-wake-watchdog" \
    || { note 'vendor watchdog not restored'; ok=0; }
  [ ! -f "$DEV/vendor/bin/lingxi-screen-bridge" ] \
    || { note 'lingxi screen bridge left behind'; ok=0; }
  log_has 'rmdir /data/local/tmp/lingxi_screen_stream' || { note 'stream cleanup missing'; ok=0; }
  ! grep -q "$NEW_PACKAGE" "$DEV/vendor/etc/tvbox-background-whitelist.conf" \
    || { note 'whitelist not restored'; ok=0; }
  [ "$(cat "$DEV/settings/accessibility_enabled")" = "0" ] \
    || { note 'accessibility master switch not restored'; ok=0; }
  grep -q 'null' "$DEV/settings/enabled_accessibility_services" \
    || { note 'accessibility list not restored'; ok=0; }
  log_has 'ctl.start sharjeck_wake_watchdog' || { note 'watchdog not started'; ok=0; }
  log_has "$OLD_PACKAGE/.WakeService" || { note 'old service not started'; ok=0; }
  rw=$(grep -n 'remount,rw' "$LOGF" | tail -1 | cut -d: -f1)
  ro=$(grep -n 'remount,ro' "$LOGF" | tail -1 | cut -d: -f1)
  [ -n "$rw" ] && [ -n "$ro" ] && [ "$ro" -gt "$rw" ] \
    || { note 'vendor not remounted ro after rollback'; ok=0; }
  finish_case $((1 - ok))
}

t_rollback_ignores_stale_temp_files() {
  start_case rollback_stale_tmp
  run_deploy >/dev/null; rc=$?
  ok=1
  [ "$rc" = "0" ] || { note "deploy prerequisite failed: $rc"; ok=0; }
  b="$(latest_backup "$BROOT")"
  # A previous failed run left an optional staging file behind; the backup marks it absent.
  mkdir -p "$DEV/tmp"
  printf 'STALE CONTENT\n' > "$DEV/tmp/lingxi-network-guard-old"
  printf 'STALE CONTENT\n' > "$DEV/tmp/lingxi-screen-bridge-old"
  run_rollback "$b"; rc=$?
  [ "$rc" = "0" ] || { note "expected exit 0, got $rc"; ok=0; }
  [ ! -f "$DEV/vendor/bin/lingxi-network-guard" ] \
    || { note 'stale network guard content reached /vendor'; ok=0; }
  [ ! -f "$DEV/vendor/bin/lingxi-screen-bridge" ] \
    || { note 'stale screen bridge content reached /vendor'; ok=0; }
  finish_case $((1 - ok))
}

t_rollback_upgrade_restores_prev_and_guards() {
  start_case rollback_upgrade
  preinstall_new "$DEV" 1
  printf 'previous bridge protocol\n' > "$DEV/vendor/bin/lingxi-screen-bridge"
  printf 'previous apk payload\n' > "$DEV/pkg/$NEW_PACKAGE/base.apk"
  run_deploy >/dev/null; rc=$?
  ok=1
  [ "$rc" = "0" ] || { note "deploy prerequisite failed: $rc"; ok=0; }
  b="$(latest_backup "$BROOT")"
  grep -q 'previous apk payload' "$b/prev-app.apk" \
    || { note 'prev-app.apk does not contain the pre-deploy payload'; ok=0; }
  run_rollback "$b"; rc=$?
  [ "$rc" = "0" ] || { note "expected exit 0, got $rc"; ok=0; }
  log_has 'pm install -r -d' || { note 'previous APK not reinstalled'; ok=0; }
  log_has_not "uninstall $NEW_PACKAGE" || { note 'upgrade rollback must not uninstall'; ok=0; }
  [ -d "$DEV/pkg/$NEW_PACKAGE" ] || { note 'package disappeared during upgrade rollback'; ok=0; }
  grep -q 'previous apk payload' "$DEV/pkg/$NEW_PACKAGE/base.apk" \
    || { note 'installed APK is not the previous one'; ok=0; }
  grep -qx 'previous bridge protocol' "$DEV/vendor/bin/lingxi-screen-bridge" \
    || { note 'screen bridge not restored alongside previous APK'; ok=0; }
  log_has 'pm grant .*RECORD_AUDIO' || { note 'RECORD_AUDIO not restored'; ok=0; }
  log_has 'ctl.start sharjeck_wake_watchdog' || { note 'watchdog not restarted'; ok=0; }
  log_has 'ctl.start lingxi_network_guard' || { note 'network guard not restarted'; ok=0; }
  log_has 'ctl.start lingxi_screen_bridge' || { note 'screen bridge not restarted'; ok=0; }
  log_has "start-foreground-service --user 0 -n $NEW_PACKAGE/.wake.WakeService" \
    || { note 'assistant service not restarted'; ok=0; }
  finish_case $((1 - ok))
}

t_rollback_upgrade_pm_failure_still_restores_guards() {
  start_case rollback_upgrade_pm_fail
  preinstall_new "$DEV" 1
  run_deploy >/dev/null; rc=$?
  ok=1
  [ "$rc" = "0" ] || { note "deploy prerequisite failed: $rc"; ok=0; }
  b="$(latest_backup "$BROOT")"
  run_rollback "$b" FAKE_FAIL_ON='pm install -r -d'; rc=$?
  [ "$rc" = "1" ] || { note "expected exit 1, got $rc"; ok=0; }
  grep -q 'were restored, but the newer build is still installed' "$WORK/rout-$CASE" \
    || { note 'missing degraded-state message'; ok=0; }
  stop_line=$(grep -n 'ctl.stop sharjeck_wake_watchdog' "$LOGF" | head -1 | cut -d: -f1)
  start_line=$(grep -n 'ctl.start sharjeck_wake_watchdog' "$LOGF" | tail -1 | cut -d: -f1)
  [ -n "$stop_line" ] && [ -n "$start_line" ] && [ "$start_line" -gt "$stop_line" ] \
    || { note 'watchdog stopped but never restarted after pm install failure'; ok=0; }
  log_has 'pm grant .*RECORD_AUDIO' || { note 'RECORD_AUDIO not restored after failure'; ok=0; }
  [ -d "$DEV/pkg/$NEW_PACKAGE" ] || { note 'package must remain installed'; ok=0; }
  finish_case $((1 - ok))
}

t_wrong_model
t_wrong_sdk
t_non_root
t_fail_closed_without_build_tools
t_migration_without_old_package
t_missing_required_vendor_file
t_migration_happy
t_accessibility_connection_failure
t_accessibility_delayed_connection
t_accessibility_component_rebind_recovers
t_upgrade_signature_mismatch
t_upgrade_blocks_downgrade
t_upgrade_happy
t_deploy_failure_restores_ro_mount
t_rollback_rejects_missing_manifest
t_rollback_rejects_incomplete_manifest
t_rollback_rejects_corrupt_backup
t_rollback_rejects_wrong_device
t_migration_rollback_rejects_unknown_build
t_rollback_migration_happy
t_rollback_ignores_stale_temp_files
t_rollback_upgrade_restores_prev_and_guards
t_rollback_upgrade_pm_failure_still_restores_guards

printf '\n%d passed, %d failed\n' "$PASS" "$FAIL"
[ "$FAIL" = "0" ]
