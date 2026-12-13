#!/usr/bin/env bash
# OpenMW-DS for Linux: build OpenMW with the bottom-screen companion.
#
#   linux/build.sh [--openmw-ref REF] [--out DIR] [--jobs N] [--bottom-dist DIR] [--release-id ID]
#
# REF is any OpenMW tag, branch or commit (default: the commit the Android release is
# pinned to, read from app/src/main/cpp/openmw/CMakeLists.txt). Examples:
#   --openmw-ref openmw-0.51.0     the 0.51.0 release
#   --openmw-ref master            OpenMW's development branch
#
# Result: DIR/openmw-ds-linux-<arch>.tar.gz with the game, launcher and wizard, the
# companion's Lua scripts, and an `openmw-ds` start script. With --bottom-dist (the output of
# `gradle createDistributable` in linux/companion-desktop, see the workflow), the bottom-screen
# app is packaged too and `openmw-ds` starts it.
#
# Dependencies: Ubuntu 24.04 packages, see linux/ubuntu-deps.txt. MyGUI 3.4.3 (newer than
# Ubuntu's) and RecastNavigation (Ubuntu's has no CMake files) are downloaded and built by
# OpenMW's own build; set MYGUI_SOURCE_DIR / RECAST_SOURCE_DIR to use local copies instead.
set -euo pipefail

HERE=$(cd "$(dirname "$0")" && pwd)
ROOT=$(cd "$HERE/.." && pwd)
OUT="$ROOT/linux/out"
JOBS=$(nproc)
REF=""
BOTTOM_DIST=""
RELEASE_ID=""
while [[ $# -gt 0 ]]; do
  case "$1" in
    --openmw-ref) REF=$2; shift 2 ;;
    --out) OUT=$2; shift 2 ;;
    --jobs) JOBS=$2; shift 2 ;;
    --bottom-dist) BOTTOM_DIST=$2; shift 2 ;;
    --release-id) RELEASE_ID=$2; shift 2 ;;
    *) echo "unknown option $1" >&2; exit 2 ;;
  esac
done
if [[ -z "$REF" ]]; then
  REF=$(sed -n 's/^set(OPENMW_VERSION \([0-9a-f]*\))/\1/p' "$ROOT/app/src/main/cpp/openmw/CMakeLists.txt")
  echo "build: using the Android release's OpenMW ($REF)"
fi
ARCH=$(uname -m)
mkdir -p "$OUT"
OUT=$(cd "$OUT" && pwd)
SRC="$OUT/openmw-src"
BUILD="$OUT/openmw-build"
STAGE="$OUT/stage"

echo "::group::OpenMW source ($REF)"
rm -rf "$SRC"
mkdir -p "$SRC"
git -C "$SRC" init -q
git -C "$SRC" remote add origin https://github.com/OpenMW/openmw
if ! git -C "$SRC" fetch -q --depth 1 origin "refs/tags/$REF:refs/tags/$REF" 2>/dev/null; then
  git -C "$SRC" fetch -q --depth 1 origin "$REF"
  git -C "$SRC" tag -f "$REF" FETCH_HEAD >/dev/null 2>&1 || true
fi
git -C "$SRC" checkout -q FETCH_HEAD 2>/dev/null || git -C "$SRC" checkout -q "refs/tags/$REF"
OPENMW_COMMIT=$(git -C "$SRC" rev-parse HEAD)
echo "OpenMW $REF = $OPENMW_COMMIT"
echo "::endgroup::"

echo "::group::Companion patches"
"$HERE/apply-patches.sh" "$SRC"
echo "::endgroup::"

echo "::group::Configure"
EXTRA=()
# Local copies instead of OpenMW's own downloads (for offline builds).
[[ -n "${MYGUI_SOURCE_DIR:-}" ]] && EXTRA+=("-DFETCHCONTENT_SOURCE_DIR_MYGUI=$MYGUI_SOURCE_DIR")
[[ -n "${RECAST_SOURCE_DIR:-}" ]] && EXTRA+=("-DFETCHCONTENT_SOURCE_DIR_RECASTNAVIGATION=$RECAST_SOURCE_DIR")
if command -v ccache >/dev/null; then
  EXTRA+=(-DCMAKE_C_COMPILER_LAUNCHER=ccache -DCMAKE_CXX_COMPILER_LAUNCHER=ccache)
fi
cmake -S "$SRC" -B "$BUILD" -G Ninja \
  -DCMAKE_BUILD_TYPE=Release \
  -DCMAKE_INSTALL_PREFIX=/usr \
  -DCMAKE_CXX_FLAGS="-DOPENMW_DS_LINUX" \
  -DOPENMW_DS_LINUX=ON \
  -DOPENMW_DS_LINUX_DIR="$HERE" \
  -DOPENMW_USE_SYSTEM_MYGUI=OFF \
  -DMYGUI_STATIC=ON \
  -DOPENMW_USE_SYSTEM_RECASTNAVIGATION=OFF \
  -DUSE_SYSTEM_TINYXML=ON \
  -DBUILD_OPENMW=ON -DBUILD_LAUNCHER=ON -DBUILD_WIZARD=ON -DBUILD_MWINIIMPORTER=ON \
  -DBUILD_OPENCS=OFF -DBUILD_BSATOOL=OFF -DBUILD_ESMTOOL=OFF -DBUILD_NIFTEST=OFF \
  -DBUILD_NAVMESHTOOL=OFF -DBUILD_BULLETOBJECTTOOL=OFF \
  -DBUILD_OPENMW_TESTS=OFF -DBUILD_COMPONENTS_TESTS=OFF -DBUILD_OPENCS_TESTS=OFF -DBUILD_BENCHMARKS=OFF \
  "${EXTRA[@]}"
echo "::endgroup::"

echo "::group::Build"
cmake --build "$BUILD" -j "$JOBS"
echo "::endgroup::"

echo "::group::Package"
rm -rf "$STAGE"
DESTDIR="$STAGE" cmake --install "$BUILD" >/dev/null
DATA="$STAGE/usr/share/games/openmw-ds"
mkdir -p "$DATA"
cp -r "$ROOT/app/src/main/assets/companion" "$DATA/companion"
install -m 755 "$HERE/launchers/openmw-ds" "$STAGE/usr/bin/openmw-ds"
cc -std=c11 -O2 -Wall "$HERE/tools/openmw-ds-claim.c" -ldl -o "$STAGE/usr/bin/openmw-ds-claim"
cc -std=c11 -O2 -Wall "$HERE/tools/openmw-ds-touch.c" -lX11 -lXi -o "$STAGE/usr/bin/openmw-ds-touch"
if [[ -n "$BOTTOM_DIST" ]]; then
  [[ -x "$BOTTOM_DIST/bin/openmw-ds-bottom" ]] || { echo "build: $BOTTOM_DIST is not the bottom-screen app" >&2; exit 1; }
  mkdir -p "$STAGE/usr/lib"
  cp -a "$BOTTOM_DIST" "$STAGE/usr/lib/openmw-ds-bottom"
  install -m 755 "$HERE/launchers/openmw-ds-bottom" "$STAGE/usr/bin/openmw-ds-bottom"
else
  echo "build: no --bottom-dist, so the package has no bottom-screen app (game + protocol only)"
fi
cc -std=c11 -O2 -Wall "$HERE/tools/openmw-ds-probe.c" -o "$STAGE/usr/bin/openmw-ds-probe"
install -m 755 "$HERE/updater/openmw-ds-launch" "$STAGE/usr/bin/openmw-ds-launch"
DS_COMMIT=$(git -C "$ROOT" rev-parse --short HEAD 2>/dev/null || echo unknown)
cat > "$DATA/BUILD-INFO" <<EOF
release=${RELEASE_ID:-dev-$(date -u +%Y%m%d-%H%M)}
openmw_ref=$REF
openmw_commit=$OPENMW_COMMIT
openmw_ds_commit=$DS_COMMIT
bottom_screen=$([[ -n "$BOTTOM_DIST" ]] && echo yes || echo no)
arch=$ARCH
built=$(date -u +%Y-%m-%dT%H:%M:%SZ)
EOF
TARBALL="$OUT/openmw-ds-linux-$ARCH.tar.gz"
tar -C "$STAGE" -czf "$TARBALL" usr
echo "build: $TARBALL ($(du -h "$TARBALL" | cut -f1))"
echo "::endgroup::"
