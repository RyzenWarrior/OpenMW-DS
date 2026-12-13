# OpenMW-DS for Linux (AYN Thor on ArmadaOS)

A Linux ARM64 build of OpenMW-DS: regular desktop OpenMW (full OpenGL, its own launcher and
settings, normal mods) with the companion's engine changes, and the companion's bottom screen
as a Linux app.

**Status: stage 2 of 3.**

1. **Engine**: OpenMW with the companion patches and a Linux connection for the bottom
   screen. Built on GitHub for ARM64. *Done.*
2. **Bottom screen** (`companion-desktop/`): Josh's companion UI, built for Compose for
   Desktop, started on the Thor's bottom screen through ArmadaOS's `armada-run-bottom`.
   *Builds and runs against a stand-in game in CI; not yet tried on a Thor.*
3. **Package and updates**: one AppImage, launched from Steam; an updater that keeps the last
   working version, tries new ones on probation and rolls back automatically. *Not started.*

## How it fits together

```
Android                                  Linux
-------                                  -----
OpenMW + patches/openmw/*.patch          OpenMW + the same patches (Android-only ones skipped)
androidmain.cpp  <-- JNI -->  Kotlin     androidmain.cpp  <-- linux/jni/jni.h stand-in -->
                                           linux/src/companion_linux.cpp  <-- socket -->
                                           openmw-ds-bottom (Compose for Desktop,
                                           the same Kotlin companion sources)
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

### The bottom-screen app

- **Josh's companion sources are compiled unchanged**: `companion-desktop/build.gradle.kts`
  points at `app/src/main/java/org/openmw/companion` (and copies in `GameFont.kt` and
  `LoadOrder.kt`). Nothing in `app/` is edited, so his updates come through as they are.
- **Desktop stand-ins** (`companion-desktop/src/main/kotlin`) for the few Android APIs that
  code uses, under the same names: `Log`, `Context` and `SharedPreferences` (JSON files in
  `~/.config/openmw-ds/prefs`), `Bitmap`/`Matrix`/`BitmapFactory`, `SoundPool` (Java Sound),
  `KeyEvent` codes, `LocalContext`/`LocalConfiguration`, `painterResource(id)`, Android's
  `Font` constructors, and `EngineActivity`'s natives, each of which becomes the same call into
  `androidmain.cpp` over the socket.
- **`org.openmw.linux`**: the socket client (`GameLink`), the game's callbacks into
  `GameStateRepository` (`GameCallbacks`), what `EngineActivity.startCompanionScreen` does
  around the companion (`Host`: settings pushes, the controller-nav gate), and the window.
- **Keys**: the companion presses keys (console, F-keys, quick keys) with
  `SDLActivity.onNativeKeyDown/Up`; on Linux those are `K` frames that the game turns into SDL
  key events (`src/companion_keys.cpp`).
- **Where the window goes**: in ArmadaOS Game Mode, `openmw-ds` starts it through
  `armada-run-bottom`; it loads the bottom display's settings, fills that display, and
  `openmw-ds-claim` tags the window so gamescope shows it (same as Eden Duo / Peanuts Native /
  dusklight-bottom). On a desktop it goes full screen on the smallest screen that is not the
  primary one. The window does not take focus, so the game keeps the controller.
- **Not on Linux (yet)**: the top-screen overlays Android draws over the game (conversation
  history, alchemy/enchanting readouts, the DS map's top half, FPS); those screens stay
  vanilla on the top screen. Rumble (`drainCompanionHaptics`) and gyro aiming are not wired.
  Multi-touch (pinch zoom on the map) depends on touch reaching Java as a mouse, so only
  single-finger taps and drags.

## Building

On GitHub: **Actions → OpenMW-DS Linux** builds on every push that touches the Linux build or
the companion, and **Run workflow** lets you pick an OpenMW version (empty = the commit the
Android release uses; `openmw-0.51.0`; `master`; any commit). It builds the bottom-screen app
first and starts it against a stand-in game on a virtual screen (`tests/bottom-smoke.sh`),
then the game, and packages both. The result is an artifact `openmw-ds-linux-arm64`.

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
~/openmw-ds/usr/bin/openmw-ds               # the game + the bottom screen
~/openmw-ds/usr/bin/openmw-ds-probe --summary 30   # in another terminal, once in game
```

`openmw-ds` starts the bottom screen, then OpenMW with the companion's Lua scripts added with
`--data`/`--content` on top of your normal `openmw.cfg`; everything else is regular OpenMW. The
game's log says `OpenMW-DS: bottom-screen socket ...` when the companion side is up; the bottom
screen logs to `/tmp/openmw-ds-bottom-<uid>.log`. `OPENMW_DS_BOTTOM=off` starts the game alone,
`OPENMW_DS_BOTTOM=window` puts the bottom screen in a normal window, and `openmw-ds-bottom` can
also be started (or restarted) by itself while the game runs: it gets the current state from
the game's replay.

The tarball is built on Ubuntu; until stage 3 bundles its libraries, the game may need
libraries ArmadaOS does not have (the bottom-screen app carries its own Java runtime).

## Updating to a newer OpenMW

`linux/apply-patches.sh <src> --report` against the new version lists exactly which patches
need attention. Most failures after an OpenMW update are a hunk or two where the surrounding
code changed.
