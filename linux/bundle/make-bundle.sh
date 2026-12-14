#!/usr/bin/env bash
# OpenMW-DS for Linux: turn build.sh's stage folder into a self-contained folder that runs on
# other distributions (ArmadaOS is Fedora-based; the build is Ubuntu). Every library the game,
# its launcher/wizard and the OSG plugins need is copied in and found through RPATH ($ORIGIN),
# except the ones every Linux desktop provides and that must match the machine: glibc, the C++
# runtime, the graphics stack (GL/EGL/Vulkan/DRM/X11/xcb/Wayland) and the sound server
# libraries (see exclude-libs.txt). The bottom-screen app already carries its own Java runtime.
#
#   linux/bundle/make-bundle.sh --stage DIR --out DIR
#
# Result: DIR/OpenMW-DS-<arch>/ (start it with its `OpenMW-DS` script) and
# DIR/OpenMW-DS-<arch>.tar.gz. Uses only ldd and patchelf (Ubuntu package `patchelf`).
set -euo pipefail
HERE=$(cd "$(dirname "$0")" && pwd)
STAGE="" OUT=""
while [[ $# -gt 0 ]]; do
  case "$1" in
    --stage) STAGE=$2; shift 2 ;;
    --out) OUT=$2; shift 2 ;;
    *) echo "unknown option $1" >&2; exit 2 ;;
  esac
done
[[ -d "$STAGE/usr/bin" && -n "$OUT" ]] || { echo "usage: $0 --stage DIR --out DIR" >&2; exit 2; }
command -v patchelf >/dev/null || { echo "make-bundle: needs patchelf" >&2; exit 1; }
STAGE=$(cd "$STAGE" && pwd)
mkdir -p "$OUT"; OUT=$(cd "$OUT" && pwd)
ARCH=$(uname -m)
NAME="OpenMW-DS-$ARCH"
B="$OUT/$NAME"
rm -rf "$B"
mkdir -p "$B"
cp -a "$STAGE/usr" "$B/usr"
BIN="$B/usr/bin"
LIB="$B/usr/lib"
mkdir -p "$LIB"

# OpenMW reads an openmw.cfg next to its binary (its "local" config) instead of /etc/openmw;
# point it at the bundled resources wherever the folder is.
for f in defaults.bin gamecontrollerdb.txt; do cp "$STAGE/etc/openmw/$f" "$BIN/"; done
sed -e 's#^resources=.*#resources=?local?../share/games/openmw/resources#' \
    -e 's#^data=.*/resources/vfs-mw#data=?local?../share/games/openmw/resources/vfs-mw#' \
    "$STAGE/etc/openmw/openmw.cfg" > "$BIN/openmw.cfg"
grep -q '^resources=?local?' "$BIN/openmw.cfg" || { echo "make-bundle: could not relocate openmw.cfg" >&2; exit 1; }

# OSG plugins are loaded with dlopen at run time: copy the ones OpenMW needs (USED_OSG_PLUGINS).
OSGLIB=$(dirname "$(ldd "$BIN/openmw" | awk '/libosg\.so/ {print $3; exit}')")
PLUGSRC=$(ls -d "$OSGLIB"/osgPlugins-* | head -n1)
PLUGDIR="$LIB/$(basename "$PLUGSRC")"
mkdir -p "$PLUGDIR"
for p in bmp dae dds freetype jpeg osg png serializers_osg tga; do
  if [[ -f "$PLUGSRC/osgdb_$p.so" ]]; then cp "$PLUGSRC/osgdb_$p.so" "$PLUGDIR/"
  else echo "make-bundle: note: OSG plugin osgdb_$p.so not found" >&2; fi
done

# Qt plugins for the launcher and wizard (X11; Wayland desktops run them through Xwayland).
QTPLUG=""
if [[ -f "$BIN/openmw-launcher" ]]; then
  QTCORE=$(ldd "$BIN/openmw-launcher" | awk '/libQt6Core\.so/ {print $3; exit}')
  for d in "$(dirname "$QTCORE")/qt6/plugins" /usr/lib/qt6/plugins; do [[ -d "$d/platforms" ]] && { QTPLUG=$d; break; }; done
  if [[ -n "$QTPLUG" ]]; then
    for sub in platforms/libqxcb.so platforms/libqoffscreen.so xcbglintegrations imageformats iconengines; do
      if [[ -e "$QTPLUG/$sub" ]]; then
        mkdir -p "$LIB/qt6/plugins/$(dirname "$sub")"
        cp -a "$QTPLUG/$sub" "$LIB/qt6/plugins/$(dirname "$sub")/"
      fi
    done
    printf '[Paths]\nPrefix=..\nPlugins=lib/qt6/plugins\n' > "$BIN/qt.conf"
  else
    echo "make-bundle: note: Qt plugins not found; the launcher may not start" >&2
  fi
fi

# Every ELF we ship, outside the bottom-screen app's own runtime.
elves() {
  find "$BIN" "$LIB" -path "$LIB/openmw-ds-bottom" -prune -o -type f -print | while read -r f; do
    [[ "$(head -c4 "$f" | od -An -c | tr -d ' ')" == '177ELF' ]] && echo "$f"
  done
}
mapfile -t EXCLUDE < <(grep -v '^\s*#' "$HERE/exclude-libs.txt" | grep -v '^\s*$')
excluded() {
  local n=$1 pat
  for pat in "${EXCLUDE[@]}"; do [[ "$n" == $pat ]] && return 0; done
  return 1
}

# Copy in dependencies until nothing new turns up (plugins pull in more).
declare -A have=()
for round in 1 2 3 4; do
  added=0
  while read -r f; do
    while read -r soname path; do
      [[ -z "$path" || "$path" == "not" ]] && continue
      excluded "$soname" && continue
      [[ -n "${have[$soname]:-}" || -e "$LIB/$soname" ]] && { have[$soname]=1; continue; }
      cp -L "$path" "$LIB/$soname"
      chmod u+w "$LIB/$soname"
      have[$soname]=1
      added=$((added + 1))
    done < <(ldd "$f" 2>/dev/null | awk '$2 == "=>" && $3 ~ /^\// {print $1, $3}')
  done < <(elves)
  echo "make-bundle: round $round: $added libraries added"
  [[ $added -eq 0 ]] && break
done

# RPATHs relative to each file, so the folder works from anywhere.
while read -r f; do
  dir=$(dirname "$f")
  rel=$(realpath --relative-to="$dir" "$LIB")
  patchelf --set-rpath "\$ORIGIN/$rel" "$f" 2>/dev/null || echo "make-bundle: note: could not set RPATH on ${f#$B/}" >&2
done < <(elves)

install -m 755 "$HERE/OpenMW-DS" "$B/OpenMW-DS"
cp "$STAGE/usr/share/pixmaps/openmw.png" "$B/openmw-ds.png" 2>/dev/null || true
echo "make-bundle: $(find "$LIB" -maxdepth 1 -name '*.so*' | wc -l) libraries bundled; $(du -sh "$B" | cut -f1)"
tar -C "$OUT" -czf "$OUT/$NAME.tar.gz" "$NAME"
echo "make-bundle: $OUT/$NAME.tar.gz ($(du -h "$OUT/$NAME.tar.gz" | cut -f1))"
