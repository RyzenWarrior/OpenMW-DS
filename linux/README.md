# OpenMW-DS for Linux (AYN Thor on ArmadaOS)

A Linux ARM64 build of OpenMW-DS: regular desktop OpenMW (full OpenGL, its own launcher and
settings, normal mods) with the companion's engine changes, so a bottom-screen program can
show the same screens as the Android version.

**Status: stage 1 of 3.**

1. **Engine** (this folder): OpenMW with the companion patches and a Linux connection for the
   bottom screen. Built on GitHub for ARM64.
2. **Bottom screen**: the Android companion UI, moved to Compose for Desktop and started on
   the Thor's bottom screen through ArmadaOS's `armada-run-bottom`. *Not started.*
3. **Package and updates**: one AppImage, launched from Steam; an updater that keeps the last
   working version, tries new ones on probation and rolls back automatically. *Not started.*

Until stage 2 exists, the game runs as plain OpenMW plus the companion's gameplay options, and
`openmw-ds-probe` shows the data a bottom screen would get.

## How it fits together

```
Android                                  Linux
-------                                  -----
OpenMW + patches/openmw/*.patch          OpenMW + the same patches (Android-only ones skipped)
androidmain.cpp  <-- JNI -->  Kotlin     androidmain.cpp  <-- linux/jni/jni.h stand-in -->
                                           linux/src/companion_linux.cpp  <-- socket -->
                                           bottom-screen program (stage 2)
```

- **The patches are not copied.** `apply-patches.sh` reads the order from the Android build
  (`app/src/main/cpp/openmw/CMakeLists.txt`) and applies Josh's patches from
  `app/src/main/cpp/openmw/patches/openmw`, minus `android-only-patches.txt`. A new patch
  upstream is picked up automatically.
- **Strict.** The Android build ignores patches that fail (`|| true`). This one stops and
  lists them. Each patch is applied with whichever of `git apply`, GNU `patch` or a 3-way
  merge applies it fully.
- **The companion code is guarded with `#ifdef __ANDROID__`.** After patching,
  `tools/widen_guards.py` widens exactly the guards the patches added to
  `defined(__ANDROID__) || defined(OPENMW_DS_LINUX)`. OpenMW's own Android code is untouched.
- **`androidmain.cpp` is compiled unchanged.** `jni/jni.h` provides the small part of JNI it
  uses; `src/companion_linux.cpp` turns its calls into Kotlin into socket messages, and the
  bottom screen's requests into calls of its `Java_*` functions. `tools/gen_jni_table.py`
  generates that dispatch table from `androidmain.cpp` at build time, so new settings or
  getters work on Linux with no Linux change.
- **`patches/`** holds the Linux-only changes: build `androidmain.cpp` and the connection into
  the game, start the connection before the engine, and weak fallbacks so the launcher and
  wizard still link.

Wire format: [PROTOCOL.md](PROTOCOL.md).

## Building

On GitHub: **Actions → OpenMW-DS Linux** builds on every push that touches the Linux build or
the companion, and **Run workflow** lets you pick an OpenMW version (empty = the commit the
Android release uses; `openmw-0.51.0`; `master`; any commit). The result is an artifact
`openmw-ds-linux-arm64`.

Locally, on Ubuntu 24.04 (or ARM64 Linux with the same packages):

```sh
sudo apt install $(grep -v '^#' linux/ubuntu-deps.txt)
linux/tests/run.sh                         # the bottom-screen connection, without the game
linux/build.sh                             # -> linux/out/openmw-ds-linux-<arch>.tar.gz
linux/build.sh --openmw-ref openmw-0.51.0  # another OpenMW
linux/apply-patches.sh <openmw-src> --report   # just check which patches apply
```

## Trying it on the Thor (Desktop Mode)

Set up Morrowind for OpenMW as usual (the OpenMW launcher's first-run wizard can do it), then:

```sh
mkdir -p ~/openmw-ds && tar -xzf openmw-ds-linux-aarch64.tar.gz -C ~/openmw-ds
~/openmw-ds/usr/bin/openmw-ds               # OpenMW + the companion's scripts
~/openmw-ds/usr/bin/openmw-ds-probe --summary 30   # in another terminal, once in game
```

`openmw-ds` adds the companion's Lua scripts with `--data`/`--content` on top of your normal
`openmw.cfg`; everything else is regular OpenMW. Its log says
`OpenMW-DS: bottom-screen socket ...` when the companion side is up.

## Updating to a newer OpenMW

`linux/apply-patches.sh <src> --report` against the new version lists exactly which patches
need attention. Most failures after an OpenMW update are a hunk or two where the surrounding
code changed.
