#!/usr/bin/env bash
# Local sandbox smoke test for the streaming screenshot bridge (device/lingxi-screen-bridge).
#
# Fully simulated and CI-safe: screencap/input/chown are PATH stubs, directories are
# relocated into a mktemp sandbox with sed, STREAM_TIMEOUT is forced to 1s, and the daemon
# runs under mksh (Android /system/bin/sh family) or bash. No adb, no device, no root, and
# no screenshot byte ever lands in a regular file.
set -u

REPO_ROOT=$(cd "$(dirname "$0")/../.." && pwd)
DAEMON_SRC="$REPO_ROOT/device/lingxi-screen-bridge"
SHELL_BIN=$(command -v mksh || command -v bash)
STREAM_BYTES=200000 # > 64KiB pipe/FIFO buffer: proves real streaming, not one write

PASS=0
FAIL=0
WORK=
WORK_CREATED=
DPID=

ok()  { PASS=$((PASS + 1)); echo "PASS: $1"; }
bad() { FAIL=$((FAIL + 1)); echo "FAIL: $1"; }
check() {
    if [ "$2" = "$3" ]; then ok "$1"; else bad "$1 (expected '$3', got '$2')"; fi
}
check_nonzero() {
    if [ "$2" != 0 ] && [ "$2" != TIMEOUT ]; then ok "$1"
    else bad "$1 (expected nonzero status, got '$2')"; fi
}

cleanup() {
    if [ -n "${DPID:-}" ]; then
        kill "${DPID}" 2>/dev/null
        wait "${DPID}" 2>/dev/null
    fi
    # Only ever remove the exact directory mktemp created for this run.
    if [ -n "${WORK_CREATED:-}" ] && [ "$WORK" = "$WORK_CREATED" ] && [ -d "$WORK" ]; then
        rm -rf "$WORK"
    fi
}
trap cleanup EXIT

for tool in mkfifo pgrep timeout awk sed cp; do
    command -v "$tool" >/dev/null 2>&1 || { echo "$tool is required"; exit 1; }
done
[ -f "$DAEMON_SRC" ] || { echo "missing $DAEMON_SRC"; exit 1; }

WORK=$(mktemp -d)
WORK_CREATED=$WORK
sed -e "s|__LINGXI_APP_GID__|$(id -g)|" \
    -e "s|/data/local/tmp/lingxi_screen_bridge|$WORK/bridge|g" \
    -e "s|/data/local/tmp/lingxi_screen_stream|$WORK/stream|g" \
    -e "s|^STREAM_TIMEOUT=.*|STREAM_TIMEOUT=1|" \
    "$DAEMON_SRC" > "$WORK/bridge.sh"
grep -q "^STREAM_TIMEOUT=1$" "$WORK/bridge.sh" \
    || { echo "daemon has no STREAM_TIMEOUT= line to override"; exit 1; }

mkdir -p "$WORK/bin"
# A uniquely named byte producer keeps pgrep matches sandbox-scoped: after exec, the
# writer's cmdline still contains $WORK, so a parallel CI job can never be matched.
# exec also keeps the writer a single process, so a watchdog kill cannot orphan children.
cp "$(command -v dd)" "$WORK/bin/writer-dd"
# When $WORK/failmode exists, the producer writes all bytes and then exits nonzero.
cat > "$WORK/bin/screencap" <<EOF
#!/bin/sh
# The target firmware hangs without an explicit primary display, and its PNG encoder is much
# slower than JPEG. Lock the streaming format and display; this is not a file-path option.
[ "\$#" -eq 3 ] && [ "\$1" = "-j" ] && [ "\$2" = "-d" ] && [ "\$3" = "0" ] || exit 64
d=\$(dirname "\$0")
if [ -f "\$d/../failmode" ]; then
    "\$d/writer-dd" if=/dev/zero bs=$STREAM_BYTES count=1 2>/dev/null
    exit 3
fi
exec "\$d/writer-dd" if=/dev/zero bs=$STREAM_BYTES count=1 2>/dev/null
EOF
printf '#!/bin/sh\nexit 0\n' > "$WORK/bin/input"
# CI is unprivileged: the daemon's chown calls must succeed without actually chowning.
printf '#!/bin/sh\nexit 0\n' > "$WORK/bin/chown"
chmod +x "$WORK/bin/screencap" "$WORK/bin/input" "$WORK/bin/chown" "$WORK/bin/writer-dd"

start_daemon() {
    PATH="$WORK/bin:$PATH" "$SHELL_BIN" "$WORK/bridge.sh" \
        > "$WORK/daemon.log" 2>&1 &
    DPID=$!
    tries=0
    while [ $tries -lt 100 ]; do
        [ -d "$WORK/stream" ] && [ -d "$WORK/bridge" ] && return 0
        sleep 0.05
        tries=$((tries + 1))
    done
    bad "daemon did not create its directories"
    return 1
}

# Helpers use req_/done_/fifo_ prefixed variables: they run in the current shell, so a
# generic name like `id` would leak into the calling scenario and corrupt later requests.
publish() { # req_id command...
    req_id=$1
    shift
    printf '%s\n' "$*" > "$WORK/bridge/$req_id.request.tmp"
    mv "$WORK/bridge/$req_id.request.tmp" "$WORK/bridge/$req_id.request"
}

wait_done() { # done_id [limit_s] -> prints status or TIMEOUT
    done_id=$1
    done_limit=${2:-4}
    done_tries=0
    while [ $done_tries -lt $((done_limit * 20)) ]; do
        if [ -f "$WORK/bridge/$done_id.done" ]; then
            cat "$WORK/bridge/$done_id.done"
            return 0
        fi
        sleep 0.05
        done_tries=$((done_tries + 1))
    done
    echo TIMEOUT
    return 1
}

wait_fifo() { # fifo_id [limit_s]
    fifo_id=$1
    fifo_limit=${2:-3}
    fifo_tries=0
    while [ $fifo_tries -lt $((fifo_limit * 20)) ]; do
        [ -p "$WORK/stream/$fifo_id.fifo" ] && return 0
        sleep 0.05
        fifo_tries=$((fifo_tries + 1))
    done
    return 1
}

# Reads the FIFO itself (no byte file is ever written); timeout bounds the blocking open.
drain_size() { # id -> prints bytes read
    timeout 5 wc -c "$WORK/stream/$1.fifo" 2>/dev/null | awk '{print $1}'
}

stray_writers() {
    pgrep -f "$WORK/bin/" 2>/dev/null | wc -l
}

daemon_procs() { # the daemon main plus any un-reaped writer subshell sharing its cmdline
    pgrep -f "$WORK/bridge.sh" 2>/dev/null | wc -l
}

fifo_gone() { # id
    [ ! -e "$WORK/stream/$1.fifo" ] && [ ! -L "$WORK/stream/$1.fifo" ]
}

happy_path() { # id
    id=$1
    publish "$id" capture stream
    if ! wait_fifo "$id"; then
        bad "[$id] daemon never created the capture FIFO"
        return
    fi
    size=$(drain_size "$id")
    status=$(wait_done "$id" 6)
    check "[$id] streaming capture succeeds" "$status" "0"
    check "[$id] reader received the full byte stream" "${size:-none}" "$STREAM_BYTES"
    fifo_gone "$id" \
        && ok "[$id] FIFO unlinked after the writer closed" \
        || bad "[$id] FIFO must be unlinked after success"
    check "[$id] no stray writer process" "$(stray_writers)" "0"
    check "[$id] writer subshell was reaped" "$(daemon_procs)" "1"
}

producer_fails_after_bytes() { # id
    id=$1
    : > "$WORK/failmode"
    publish "$id" capture stream
    wait_fifo "$id" || { bad "[$id] FIFO never appeared"; rm -f "$WORK/failmode"; return; }
    size=$(drain_size "$id")
    status=$(wait_done "$id" 6)
    rm -f "$WORK/failmode"
    check "[$id] all bytes still reach the reader" "${size:-none}" "$STREAM_BYTES"
    check "[$id] producer exit code is reported directly" "$status" "3"
    fifo_gone "$id" \
        && ok "[$id] FIFO unlinked after producer failure" \
        || bad "[$id] FIFO must be unlinked after producer failure"
    check "[$id] no stray writer process" "$(stray_writers)" "0"
}

reader_disappears() { # id
    id=$1
    publish "$id" capture stream
    if ! wait_fifo "$id"; then
        bad "[$id] FIFO never appeared"
        return
    fi
    # Read one block, then vanish: the producer must die by SIGPIPE, never hang.
    timeout 8 dd if="$WORK/stream/$id.fifo" of=/dev/null bs=1024 count=1 2>/dev/null
    status=$(wait_done "$id" 6)
    check_nonzero "[$id] vanished reader fails the capture (SIGPIPE)" "$status"
    fifo_gone "$id" \
        && ok "[$id] FIFO unlinked after reader disappeared" \
        || bad "[$id] FIFO must be unlinked after reader disappeared"
    check "[$id] no stray writer process" "$(stray_writers)" "0"
    check "[$id] killed writer subshell was reaped" "$(daemon_procs)" "1"
}

cancel_no_reader() { # id
    id=$1
    publish "$id" capture stream
    if ! wait_fifo "$id"; then
        bad "[$id] daemon never created the capture FIFO"
        return
    fi
    : > "$WORK/bridge/$id.cancel"
    tries=0
    while [ $tries -lt 60 ]; do
        fifo_gone "$id" && break
        sleep 0.05
        tries=$((tries + 1))
    done
    fifo_gone "$id" \
        && ok "[$id] FIFO removed after cancel" \
        || bad "[$id] cancelled capture must remove its FIFO"
    sleep 0.3
    [ -f "$WORK/bridge/$id.done" ] \
        && bad "[$id] cancelled capture must not publish done" \
        || ok "[$id] no done marker after cancel"
    [ -f "$WORK/bridge/$id.cancel" ] \
        && bad "[$id] cancel marker must be consumed" \
        || ok "[$id] cancel marker consumed"
    check "[$id] blocked writer was killed" "$(stray_writers)" "0"
    check "[$id] killed writer subshell was reaped" "$(daemon_procs)" "1"
}

timeout_no_reader() { # id
    id=$1
    publish "$id" capture stream
    started=$(date +%s)
    status=$(wait_done "$id" 6)
    elapsed=$(( $(date +%s) - started ))
    check "[$id] unread capture times out" "$status" "75"
    [ "$elapsed" -ge 1 ] && [ "$elapsed" -le 4 ] \
        && ok "[$id] watchdog is bounded (~${elapsed}s)" \
        || bad "[$id] watchdog out of bounds (${elapsed}s)"
    fifo_gone "$id" \
        && ok "[$id] FIFO removed after timeout" \
        || bad "[$id] timed-out capture must remove its FIFO"
    check "[$id] blocked writer was killed" "$(stray_writers)" "0"
    check "[$id] killed writer subshell was reaped" "$(daemon_procs)" "1"
}

fixed_commands() { # tap_id key_id swipe_id
    publish "$1" input tap 10 20
    check "[$1] input tap still works" "$(wait_done "$1")" "0"
    publish "$2" input keyevent 999
    check "[$2] disallowed keyevent rejected" "$(wait_done "$2")" "64"
    publish "$3" input swipe 1 2 3 4 300
    check "[$3] daemon survives aborts" "$(wait_done "$3")" "0"
}

usage_errors() { # args_id legacy_cap_id legacy_rm_id
    publish "$1" capture stream extra
    check "[$1] extra capture arguments rejected" "$(wait_done "$1")" "64"
    publish "$2" screencap -j "$WORK/bridge/screen_1.jpg"
    check "[$2] legacy file-based capture removed" "$(wait_done "$2")" "64"
    publish "$3" rm -f /data/local/tmp/lingxi_screen_bridge/screen_1.jpg
    check "[$3] legacy delete command removed" "$(wait_done "$3")" "64"
}

occupied_paths() { # id_regular id_symlink
    id=$1
    echo occupied > "$WORK/stream/$id.fifo"
    publish "$id" capture stream
    check_nonzero "[$id] occupied FIFO path rejected" "$(wait_done "$id")"
    [ -f "$WORK/stream/$id.fifo" ] && [ "$(cat "$WORK/stream/$id.fifo")" = occupied ] \
        && ok "[$id] pre-existing regular file untouched" \
        || bad "[$id] pre-existing regular file must not be replaced or removed"
    rm -f "$WORK/stream/$id.fifo"
    id=$2
    ln -s /nonexistent-target "$WORK/stream/$id.fifo"
    publish "$id" capture stream
    check_nonzero "[$id] symlinked FIFO path rejected" "$(wait_done "$id")"
    [ -L "$WORK/stream/$id.fifo" ] \
        && ok "[$id] dangling symlink untouched" \
        || bad "[$id] dangling symlink must not be followed or removed"
    rm -f "$WORK/stream/$id.fifo"
}

sandbox_hygiene() {
    found=$(find "$WORK" \( -name '*.png' -o -name '*.jpg' \) 2>/dev/null | wc -l)
    check "no image file was ever created" "$found" "0"
    regular=$(find "$WORK/stream" -type f 2>/dev/null | wc -l)
    check "stream directory holds no regular files" "$regular" "0"
    logsize=$(wc -c < "$WORK/daemon.log" | tr -d ' ')
    [ "$logsize" -lt 10000 ] \
        && ok "daemon log holds no image bytes (${logsize}B)" \
        || bad "daemon log too large (${logsize}B)"
    mode=$(stat -c %a "$WORK/stream" 2>/dev/null || stat -f %Lp "$WORK/stream")
    check "stream directory is not group-writable (mode)" "$mode" "710"
    bmode=$(stat -c %a "$WORK/bridge" 2>/dev/null || stat -f %Lp "$WORK/bridge")
    check "bridge directory mode" "$bmode" "770"
}

if ! start_daemon; then
    echo "daemon log:"
    cat "$WORK/daemon.log"
    exit 1
fi

happy_path 101
producer_fails_after_bytes 102
reader_disappears 103
cancel_no_reader 104
timeout_no_reader 105
fixed_commands 106 107 108
usage_errors 109 110 111
occupied_paths 112 113

# The TERM trap must clean up without leaving children behind.
kill "$DPID" 2>/dev/null
wait "$DPID" 2>/dev/null
DPID=
sleep 0.2
check "no daemon process survives shutdown" "$(daemon_procs)" "0"

sandbox_hygiene

echo
echo "passed=$PASS failed=$FAIL (shell: $SHELL_BIN, uid: $(id -u))"
[ "$FAIL" = 0 ] || exit 1
