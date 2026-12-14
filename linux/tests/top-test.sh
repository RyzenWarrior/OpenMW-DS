#!/usr/bin/env bash
# OpenMW-DS for Linux: test the game side of the top-screen panels (src/companion_top.cpp) with
# an off-screen OSG viewer on a virtual X screen. Needs OpenSceneGraph, SDL2 and Xvfb.
set -euo pipefail
HERE=$(cd "$(dirname "$0")" && pwd)
T=$(mktemp -d)
trap 'kill $XVFB 2>/dev/null || true; rm -rf "$T"' EXIT
python3 "$HERE/../tools/gen_jni_table.py" "$HERE/fake_androidmain.cpp" "$T/table.cpp" >/dev/null
g++ -std=c++20 -O1 -g -Wall -Wextra -Werror -I "$HERE/fake" -I "$HERE/../jni" -I "$HERE/../src" $(sdl2-config --cflags) \
  "$HERE/top_render_test.cpp" "$HERE/../src/companion_top.cpp" "$HERE/../src/companion_linux.cpp" \
  "$HERE/fake_androidmain.cpp" "$T/table.cpp" \
  -losgViewer -losgDB -losgGA -losgUtil -losg -lOpenThreads -lGL $(sdl2-config --libs) -pthread -o "$T/top_test"
D=:$((90 + RANDOM % 9))
Xvfb "$D" -screen 0 640x480x24 -nolisten tcp >/dev/null 2>&1 &
XVFB=$!
sleep 1
DISPLAY=$D LIBGL_ALWAYS_SOFTWARE=1 XDG_RUNTIME_DIR="$T" OPENMW_DS_SOCKET="$T/s.sock" \
  timeout 120 "$T/top_test" 2> >(grep -v 'X11ErrorHandling\|BadMatch\|opcode\|Error code\|serial\|ResourceID' >&2)
