#!/usr/bin/env bash
# Host test: direct_ts_auto_supervisor.sh source selection (GEN2 vs wireless alt-screen
# bridge) with stubbed device commands. The supervisor copy is rewritten to keep all
# /tmp state inside a fixture directory. Interpreter: $MIBR_TEST_KSH, else ksh/mksh/bash.
set -euo pipefail
ROOT=$(cd "$(dirname "$0")/.." && pwd)
SUP_SRC=$ROOT/modules/carplay/runtime/auto-direct/direct_ts_auto_supervisor.sh
SH=${MIBR_TEST_KSH:-}
if [ -z "$SH" ]; then
  for c in ksh mksh bash; do command -v "$c" >/dev/null 2>&1 && { SH=$(command -v "$c"); break; }; done
fi
[ -n "$SH" ] || { echo "no ksh/mksh/bash found" >&2; exit 2; }

FIX=$(mktemp -d "${TMPDIR:-/tmp}/wcpsup.XXXXXX")
SUP_PID=""
cleanup() {
  [ -n "$SUP_PID" ] && kill -9 "$SUP_PID" 2>/dev/null || true
  pkill -f 'sleep 1234' 2>/dev/null || true
  rm -rf "$FIX"
}
trap cleanup EXIT

mkdir -p "$FIX/root/scripts" "$FIX/root/bin" "$FIX/root/config/features" "$FIX/tmp" "$FIX/stubs"
TMPD=$FIX/tmp
sed "s#/tmp/#$TMPD/#g" "$SUP_SRC" > "$FIX/root/scripts/direct_ts_auto_supervisor.sh"

cat > "$FIX/root/scripts/common.sh" <<EOF
BASE=$FIX/root
runtime_init_durable(){ return 0; }
load_altscreen_config(){ ALTSCREEN111_TEE_PORT=19820; ALTSCREEN111_FPS=30; DIRECT_OUTPUT_FPS=30; DIRECT_PACE=1; DIRECT_PACE_BUFFER=3; return 0; }
carplay_stack_health(){ return 0; }
direct_log(){ echo "\$*" >> $FIX/direct.log; }
direct_new_run(){ mkdir -p $FIX/runs/\$1; echo $FIX/runs/\$1; }
EOF
cat > "$FIX/root/scripts/writev_gate.sh" <<EOF
#!/bin/sh
echo "\$1" >> $FIX/gate.log
EOF
cat > "$FIX/root/bin/direct-ts-remux" <<EOF
#!/bin/sh
echo "\$1" >> $FIX/remux.log
exec /bin/sleep 1234
EOF
cat > "$FIX/stubs/pidin" <<'EOF'
#!/bin/sh
echo "  100 1 /usr/bin/j9 -jar MIBR-NavIgnore.jar"
echo "  200 1 pps/displaymanager"
EOF
cat > "$FIX/stubs/sleep" <<'EOF'
#!/bin/sh
exec /bin/sleep 0.2
EOF
chmod +x "$FIX/root/scripts/writev_gate.sh" "$FIX/root/bin/direct-ts-remux" "$FIX/stubs/pidin" "$FIX/stubs/sleep"
echo "loaded=1" > "$TMPD/mibr-isotx2-gate.stats"

fail() { echo "WCP_SUPERVISOR_SOURCE=FAIL $*" >&2; [ -f "$FIX/direct.log" ] && tail -20 "$FIX/direct.log" >&2; exit 1; }
wait_for() { # seconds, command...
  local n=$(( $1 * 10 )); shift
  while [ "$n" -gt 0 ]; do "$@" && return 0; /bin/sleep 0.1; n=$((n-1)); done
  return 1
}
remux_count() { [ -f "$FIX/remux.log" ] && wc -l < "$FIX/remux.log" | tr -d ' ' || echo 0; }
has_count() { [ "$(remux_count)" -ge "$1" ]; }
auto_state_is() { [ "$(cat "$TMPD/mibr-direct-auto.state" 2>/dev/null)" = "$1" ]; }
no_proc() { ! kill -0 "$1" 2>/dev/null; }

reset_fixture() {
  if [ -n "$SUP_PID" ]; then
    # The supervisor traps TERM without exiting; it leaves when the enable marker is gone.
    rm -f "$FIX/root/config/features/mibr-carplay-autodirect.enabled"
    wait_for 15 no_proc "$SUP_PID" || kill -9 "$SUP_PID" 2>/dev/null || true
    wait "$SUP_PID" 2>/dev/null || true
  fi
  SUP_PID=""
  pkill -f 'sleep 1234' 2>/dev/null || true
  rm -f "$FIX/remux.log" "$FIX/gate.log" "$FIX/direct.log" "$TMPD"/mibr-carplay111.* "$TMPD"/mibr-wcp-alt111.* \
        "$TMPD"/mibr-direct-auto* "$FIX/root/config/features/"*
  rm -rf "$FIX/runs"
  : > "$FIX/root/config/features/mibr-carplay-autodirect.enabled"
}
start_sup() {
  PATH="$FIX/stubs:$PATH" MIBR_ROOT="$FIX/root" "$SH" "$FIX/root/scripts/direct_ts_auto_supervisor.sh" \
    > "$FIX/sup.out" 2>&1 &
  SUP_PID=$!
}
gen2_on() { echo streaming > "$TMPD/mibr-carplay111.state"; echo 1000 > "$TMPD/mibr-carplay111.heartbeat"; }
wcp_on() {
  echo streaming > "$TMPD/mibr-wcp-alt111.state"; echo 5000 > "$TMPD/mibr-wcp-alt111.heartbeat"
  echo "$WCP_LIVE" > "$TMPD/mibr-wcp-alt111.pid"; echo 29822 > "$TMPD/mibr-wcp-alt111.port"
}
marker_on() { : > "$FIX/root/config/features/mibr-wireless-alt111.enabled"; }
first_port() { sed -n "${1}p" "$FIX/remux.log"; }

/bin/sleep 1000 & WCP_LIVE=$!
trap 'kill "$WCP_LIVE" 2>/dev/null || true; cleanup' EXIT

# 1. no marker: legacy behaviour, GEN2 port even when the wireless bridge claims streaming
reset_fixture; gen2_on; wcp_on; start_sup
wait_for 10 has_count 1 || fail "case1: no remux start"
[ "$(first_port 1)" = "tcp://127.0.0.1:19820" ] || fail "case1: expected gen2 tee, got $(first_port 1)"
echo 1001 > "$TMPD/mibr-carplay111.heartbeat"
wait_for 10 auto_state_is direct || fail "case1: never reached direct"
grep -q '^source=' "$FIX"/runs/*/SUMMARY.txt 2>/dev/null && fail "case1: legacy summary changed"
echo idle > "$TMPD/mibr-carplay111.state"
wait_for 10 grep -q 'stopped reason=stream_state_idle' "$FIX/direct.log" || fail "case1: no return to stock"

# 2. marker on, GEN2 idle, wireless streaming: wireless port is used
reset_fixture; marker_on; wcp_on; start_sup
wait_for 10 has_count 1 || fail "case2: no remux start"
[ "$(first_port 1)" = "tcp://127.0.0.1:29822" ] || fail "case2: expected wcp port, got $(first_port 1)"
echo 5001 > "$TMPD/mibr-wcp-alt111.heartbeat"
wait_for 10 auto_state_is direct || fail "case2: never reached direct"
[ "$(remux_count)" = 1 ] || fail "case2: more than one remux"

# 3. latch: GEN2 starts streaming during the wireless session -> no switch, one writer
gen2_on
/bin/sleep 1.5
[ "$(remux_count)" = 1 ] || fail "case3: source switched mid-session"
auto_state_is direct || fail "case3: left direct state"
# wireless ends -> back to stock, then next session picks GEN2 (it is now streaming)
echo waiting > "$TMPD/mibr-wcp-alt111.state"
wait_for 10 has_count 2 || fail "case3: no follow-up session"
[ "$(first_port 2)" = "tcp://127.0.0.1:19820" ] || fail "case3: next session should be gen2, got $(first_port 2)"
grep -q 'source=wcp' "$FIX"/runs/auto-direct-1/SUMMARY.txt || fail "case3: summary lacks source=wcp"

# 4. marker on, both streaming: GEN2 keeps priority
reset_fixture; marker_on; gen2_on; wcp_on; start_sup
wait_for 10 has_count 1 || fail "case4: no remux start"
[ "$(first_port 1)" = "tcp://127.0.0.1:19820" ] || fail "case4: gen2 must win, got $(first_port 1)"

# 5. dead bridge pid, 6. missing heartbeat, 7. invalid port: wireless source is rejected
reset_fixture; marker_on; wcp_on; echo 999999 > "$TMPD/mibr-wcp-alt111.pid"; start_sup
/bin/sleep 1.5
[ "$(remux_count)" = 0 ] || fail "case5: dead bridge pid was accepted"
auto_state_is waiting_stream111 || fail "case5: expected waiting_stream111"
echo "$WCP_LIVE" > "$TMPD/mibr-wcp-alt111.pid"; rm -f "$TMPD/mibr-wcp-alt111.heartbeat"
/bin/sleep 1.0
[ "$(remux_count)" = 0 ] || fail "case6: missing heartbeat was accepted"
echo 5000 > "$TMPD/mibr-wcp-alt111.heartbeat"; echo "29x" > "$TMPD/mibr-wcp-alt111.port"
/bin/sleep 1.0
[ "$(remux_count)" = 0 ] || fail "case7: invalid port was accepted"
echo 29822 > "$TMPD/mibr-wcp-alt111.port"
wait_for 10 has_count 1 || fail "case7: valid wireless source not accepted"

# 8. wireless state present but marker removed: ignored
reset_fixture; wcp_on; start_sup
/bin/sleep 1.5
[ "$(remux_count)" = 0 ] || fail "case8: wireless source used without marker"

echo "WCP_SUPERVISOR_SOURCE=PASS interpreter=$(basename "$SH")"
