#!/usr/bin/env bash
# OpenMW-DS for Linux: apply the companion patches to an OpenMW source tree.
#
#   linux/apply-patches.sh <openmw-source-dir> [--report]
#
# - The patch ORDER comes from the Android build (app/src/main/cpp/openmw/CMakeLists.txt), so
#   a patch added there is picked up here with no Linux change.
# - Patches named in linux/android-only-patches.txt are left out.
# - The companion code in the patches is guarded with `#ifdef __ANDROID__` (it means "the
#   companion exists here"). After all patches are in, those guards - only the lines the
#   patches added - are widened to also cover OPENMW_DS_LINUX (linux/tools/widen_guards.py).
#   OpenMW's own Android code is left alone.
# - Each patch is applied with whichever tool applies it CLEANLY: git apply (exact context),
#   GNU patch (tolerates moved code), or git's 3-way merge. A patch that none of them can
#   apply in full is an error: unlike the Android build (`|| true`), nothing is skipped
#   silently. --report keeps going and lists every failure at the end.
# - Then linux/patches/*.patch (the Linux-only changes) and androidmain.cpp.
set -euo pipefail

SRC=$(cd "$1" && pwd)
REPORT=0
[[ "${2:-}" == "--report" ]] && REPORT=1
HERE=$(cd "$(dirname "$0")" && pwd)
ROOT=$(cd "$HERE/.." && pwd)
PATCHDIR="$ROOT/app/src/main/cpp/openmw/patches/openmw"
ANDROID_CMAKE="$ROOT/app/src/main/cpp/openmw/CMakeLists.txt"
WORK=$(mktemp -d)
trap 'rm -rf "$WORK"' EXIT

if [[ ! -d "$SRC/.git" ]]; then
  git -C "$SRC" init -q
  git -C "$SRC" add -A
  git -C "$SRC" -c user.name=openmw-ds -c user.email=openmw-ds@localhost commit -qm "OpenMW source"
fi

# The Android build's order: every patches/openmw/<name>.patch in its OPENMW_PATCH list.
mapfile -t ORDER < <(grep -o 'openmw/patches/openmw/[^ )]*\.patch' "$ANDROID_CMAKE" | sed 's|.*/||' | awk '!seen[$0]++')
mapfile -t SKIP < <(grep -v '^\s*#' "$HERE/android-only-patches.txt" | sed 's/\s*$//' | grep -v '^$')
[[ ${#ORDER[@]} -gt 0 ]] || { echo "apply-patches: no patches found in $ANDROID_CMAKE" >&2; exit 1; }

is_skipped() { local p; for p in "${SKIP[@]}"; do [[ "$p" == "$1" ]] && return 0; done; return 1; }

apply_one() { # name, file -> echoes the method used; returns 1 if nothing applies cleanly
  local name=$1 file=$2
  if git -C "$SRC" apply --check --whitespace=nowarn "$file" 2>/dev/null; then
    git -C "$SRC" apply --whitespace=nowarn "$file"; echo "git"; return 0
  fi
  if (cd "$SRC" && patch -p1 -t -N --dry-run < "$file") > "$WORK/dry" 2>&1 \
      && ! grep -qE 'FAILED|Skipping|malformed|Reversed' "$WORK/dry"; then
    (cd "$SRC" && patch -p1 -t -N -s --no-backup-if-mismatch < "$file") >/dev/null; echo "patch"; return 0
  fi
  if git -C "$SRC" apply --3way --whitespace=nowarn "$file" >"$WORK/3way" 2>&1 \
      && [[ -z "$(git -C "$SRC" diff --name-only --diff-filter=U)" ]]; then
    git -C "$SRC" reset -q; echo "3way"; return 0
  fi
  git -C "$SRC" checkout -q -- . 2>/dev/null || true
  git -C "$SRC" reset -q 2>/dev/null || true
  return 1
}

commit_step() {
  git -C "$SRC" add -A
  git -C "$SRC" -c user.name=openmw-ds -c user.email=openmw-ds@localhost commit -qm "$1" --allow-empty
}

BASE=$(git -C "$SRC" rev-parse HEAD)
FAILED=()
APPLIED=0
for name in "${ORDER[@]}"; do
  if is_skipped "$name"; then echo "  skip  $name (Android-only)"; continue; fi
  [[ -f "$PATCHDIR/$name" ]] || { FAILED+=("$name: listed in the Android build but missing"); continue; }
  if how=$(apply_one "$name" "$PATCHDIR/$name"); then
    echo "  $(printf '%-5s' "$how") $name"
    commit_step "$name"
    APPLIED=$((APPLIED + 1))
  else
    echo "  FAIL  $name"
    FAILED+=("$name: $(grep -m2 -E 'FAILED|error' "$WORK/dry" "$WORK/3way" 2>/dev/null | sed 's|^[^:]*:||' | tr '\n' ' ')")
    [[ $REPORT == 1 ]] || break
  fi
done

if [[ ${#FAILED[@]} -eq 0 ]]; then
  python3 "$HERE/tools/widen_guards.py" "$SRC" "$BASE"
  commit_step "widen companion guards for Linux"
  for p in "$HERE"/patches/*.patch; do
    if how=$(apply_one "$(basename "$p")" "$p"); then
      echo "  $(printf '%-5s' "$how") linux/patches/$(basename "$p")"
      commit_step "linux/patches/$(basename "$p")"
    else
      FAILED+=("linux/patches/$(basename "$p")")
      echo "  FAIL  linux/patches/$(basename "$p")"
    fi
  done
  cp "$PATCHDIR/androidmain.cpp" "$SRC/apps/openmw/androidmain.cpp"
  commit_step "androidmain.cpp"
fi

# Any __ANDROID__ check the widening did not cover is worth a look: it may hide companion
# code from Linux.
OTHER=$(git -C "$SRC" diff "$BASE" -- . ':!apps/openmw/androidmain.cpp' 2>/dev/null \
  | grep -E '^\+.*__ANDROID__' | grep -v 'OPENMW_DS_LINUX' || true)
if [[ -n "$OTHER" ]]; then
  echo "apply-patches: note: added __ANDROID__ checks that are not companion guards:"
  echo "$OTHER" | sed 's/^/    /'
fi

if [[ ${#FAILED[@]} -gt 0 ]]; then
  echo
  echo "apply-patches: ${#FAILED[@]} patch(es) do not apply to this OpenMW:" >&2
  printf '  - %s\n' "${FAILED[@]}" >&2
  exit 1
fi
echo "apply-patches: $APPLIED companion patches + $(ls "$HERE"/patches/*.patch | wc -l) Linux patch(es) applied"
