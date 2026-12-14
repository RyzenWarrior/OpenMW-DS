#!/bin/sh
# OpenMW-DS for Linux: check the bundle on a distribution it was not built on. CI runs this in
# a Fedora container (the base ArmadaOS uses):
#   test-in-container.sh /path/OpenMW-DS-<arch>.tar.gz
# Installs what any Fedora desktop has (graphics, sound, X/Wayland client libraries), then:
#   - every bundled program, library and plugin finds all of its libraries
#   - the game, the launcher, the bottom-screen app and the start script run (--version)
set -eu
TARBALL=$1
if command -v dnf >/dev/null; then
    dnf -y -q install mesa-libGL mesa-libEGL libglvnd-glx libglvnd-opengl libX11 libXext libXrandr libXi \
        libXcursor libXinerama libXrender libXtst libXxf86vm libXScrnSaver libICE libSM libxkbcommon \
        libxkbcommon-x11 xcb-util-wm xcb-util-image xcb-util-keysyms xcb-util-renderutil \
        xcb-util-cursor libwayland-client libwayland-cursor libwayland-egl libdecor libdrm \
        mesa-libgbm alsa-lib pulseaudio-libs fontconfig freetype dbus-libs libuuid \
        file findutils which coreutils >/dev/null
fi
W=$(mktemp -d)
tar -C "$W" -xzf "$TARBALL"
B=$(ls -d "$W"/OpenMW-DS-*)

echo "== libraries"
missing=$(mktemp)
find "$B/usr/bin" "$B/usr/lib" -path "$B/usr/lib/openmw-ds-bottom" -prune -o -type f -print |
while read -r f; do
    file -b "$f" | grep -q '^ELF' || continue
    ldd "$f" 2>/dev/null | awk -v f="${f#$B/}" '/not found/ {print f ": " $1}'
done | sort -u > "$missing"
if [ -s "$missing" ]; then
    echo "missing libraries:"; cat "$missing"
    exit 1
fi
echo "all found"

echo "== programs"
"$B/OpenMW-DS" --version
OSG_LIBRARY_PATH="$B/usr/lib" "$B/usr/bin/openmw" --version
if [ -x "$B/usr/bin/openmw-ds-bottom" ]; then "$B/usr/bin/openmw-ds-bottom" --version; fi
# The launcher has no --version; start it off-screen and expect it to still be running after 10 s.
rc=0
QT_QPA_PLATFORM=offscreen timeout 10 "$B/usr/bin/openmw-launcher" >/dev/null 2>&1 || rc=$?
if [ "$rc" -eq 124 ]; then echo "launcher started (stopped after 10 s)"; else echo "launcher exited with $rc"; exit 1; fi
echo "test-in-container: OK"
