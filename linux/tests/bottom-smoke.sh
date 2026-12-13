#!/usr/bin/env bash
# OpenMW-DS for Linux: start the bottom-screen app against the stand-in game (the same one
# run.sh uses) on a virtual screen, and check that it connects, gets the replay and live data,
# and draws. Needs Xvfb.
#   linux/tests/bottom-smoke.sh <bottom-screen app dir (createDistributable output)>
set -euo pipefail
HERE=$(cd "$(dirname "$0")" && pwd)
APPDIR=$(cd "$1" && pwd)
T=$(mktemp -d)
cleanup() { kill "${GAME:-}" "${XVFB:-}" 2>/dev/null || true; }
trap cleanup EXIT
export OPENMW_DS_SOCKET="$T/test.sock"
report_exceptions() {
  [[ -f "$T/app.log" ]] || return 0
  grep -vE '^W/GameFont' "$T/app.log" > "$T/app.checked" || true
  sed -i '/^java.io.FileNotFoundException: asset libopenmw\/resources\/vfs\/fonts/,/^[^\t ]/{/^java.io.FileNotFoundException: asset/d;/^\s\+at /d}' "$T/app.checked"
  grep -qE 'Exception|Error:' "$T/app.checked" || return 1
  awk '/Exception|Error:/ && !/^\s+at / { if (!seen[$0]++) { n = 14; print "----" } } n > 0 { print; n-- }' "$T/app.checked" \
    | head -n 150 > "$T/exc"
  cat "$T/exc" >&2
  if [[ -n "${GITHUB_ACTIONS:-}" ]]; then
    split -l 40 "$T/exc" "$T/exc.part."
    for part in "$T"/exc.part.*; do
      echo "::error title=bottom screen exception::$(cut -c1-300 "$part" | sed -e 's/%/%25/g' | awk '{printf "%s%%0A", $0}')"
    done
  fi
  return 0
}
fail() {
  echo "FAIL: $*" >&2
  [[ -n "${GITHUB_ACTIONS:-}" ]] && echo "::error title=smoke test::$* / $(grep '^TOP ' "$T/game.out" 2>/dev/null | tr '\n' ' ')"
  report_exceptions || true
  if [[ -n "${GITHUB_ACTIONS:-}" && -f "$T/app.log" ]]; then
    echo "::error title=smoke test log::$(grep -vE '^D/|^\s+at |exportIconToPng' "$T/app.log" | head -45 | cut -c1-200 | sed -e 's/%/%25/g' | awk '{printf "%s%%0A", $0}')"
  fi
  tail -40 "$T/app.log" >&2 || true
  exit 1
}

python3 "$HERE/../tools/gen_jni_table.py" "$HERE/fake_androidmain.cpp" "$T/table.cpp" >/dev/null
g++ -std=c++20 -O1 -I "$HERE/fake" -I "$HERE/../jni" -I "$HERE/../src" \
  "$HERE/fake_game.cpp" "$HERE/fake_androidmain.cpp" "$HERE/../src/companion_linux.cpp" "$T/table.cpp" \
  -pthread -o "$T/fake_game"

Xvfb :77 -screen 0 1240x1080x24 -nolisten tcp >/dev/null 2>&1 &
XVFB=$!
# The top-screen keyboard button on, so there is a top-screen panel to draw and tap.
mkdir -p "$T/home/.config/openmw-ds/prefs"
echo '{"top_keyboard_button":{"t":"b","v":true}}' > "$T/home/.config/openmw-ds/prefs/companion_ui_settings.json"
FAKE_TOP=960x540 FAKE_DIR="$T" FAKE_TOP_TAP=32,32,18 "$T/fake_game" 90 > "$T/game.out" 2> "$T/game.err" &
GAME=$!
for _ in $(seq 50); do [[ -S "$OPENMW_DS_SOCKET" ]] && break; sleep 0.1; done
[[ -S "$OPENMW_DS_SOCKET" ]] || fail "the stand-in game did not open its socket"

set +e
DISPLAY=:77 HOME="$T/home" XDG_CONFIG_HOME="$T/home/.config" XDG_DATA_HOME="$T/home/.local/share" \
  XDG_CACHE_HOME="$T/home/.cache" OPENMW_DS_BOTTOM_SCREEN=0 SKIKO_RENDER_API=${SKIKO_RENDER_API:-SOFTWARE} \
  OPENMW_DS_BOTTOM_SNAPSHOT="$T/shot.png" OPENMW_DS_BOTTOM_SNAPSHOT_DELAY=25 OPENMW_DS_BOTTOM_SNAPSHOT_EXIT=1 \
  OPENMW_DS_BOTTOM_SNAPSHOT_ACTIONS="${SMOKE_ACTIONS:-tap:952,988}" \
  timeout 120 "$APPDIR/bin/openmw-ds-bottom" --debug > "$T/app.log" 2>&1
rc=$?
set -e
echo "--- app log (filtered) ---"
grep -vE '^D/' "$T/app.log" | head -80
echo "---"
[[ $rc -eq 0 ]] || fail "the app exited with $rc"
grep -q 'replay done; live' "$T/app.log" || fail "the app never went live"
grep -q '^SNAPSHOT ' "$T/app.log" || fail "no snapshot"
grep -q 'sent as touch' "$T/app.log" || fail "touch input was not installed"
grep '^SNAPSHOT ' "$T/app.log"
if [[ -n "${GITHUB_ACTIONS:-}" && -f "$T/shot.thumb.jpg" ]]; then
  b64=$(base64 -w0 "$T/shot.thumb.jpg")
  i=0
  while [[ -n "$b64" ]]; do
    i=$((i + 1))
    # Annotations hold at most 4096 characters, and a step gets at most 10.
    echo "::notice title=bottom-thumb-$i::${b64:0:4000}"
    b64=${b64:4000}
    [[ $i -lt 7 ]] || break
  done
fi
echo "top screen: $(grep '^TOP ' "$T/game.out" || echo none)"
grep -qE '^TOP seq=[1-9][0-9]* flags=3 opaque=[1-9]' "$T/game.out" || fail "the top-screen panel (keyboard button) was not drawn"
if report_exceptions; then echo "FAIL: exception" >&2; exit 1; fi
echo "linux/tests/bottom-smoke.sh: bottom screen OK"
