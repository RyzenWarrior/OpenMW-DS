# OpenMW-DS for Linux (AYN Thor on ArmadaOS)

A Linux ARM64 build of OpenMW-DS: regular desktop OpenMW (full OpenGL, its own launcher and
settings, normal mods) with the companion's engine changes, and the companion's bottom screen
as a Linux app.

**Status: stage 3 of 3 (built and tested in CI; not yet tried on a Thor).**

1. **Engine**: OpenMW with the companion patches and a Linux connection for the bottom
   screen. Built on GitHub for ARM64. *Done.*
2. **Bottom screen** (`companion-desktop/`): Josh's companion UI, built for Compose for
   Desktop, started on the Thor's bottom screen through ArmadaOS's `armada-run-bottom`.
   *Builds and runs against a stand-in game in CI; not yet tried on a Thor.*
3. **Package and updates** (`bundle/`, `updater/`, the release workflow): a self-contained
   folder that runs on ArmadaOS (tested on Fedora in CI), and a launcher that updates from this
   repository's releases, tries each new build on probation and rolls back automatically.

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
  key events (`src/companion_sdl.cpp`).
- **Where the window goes**: in ArmadaOS Game Mode, `openmw-ds` starts it through
  `armada-run-bottom`; it loads the bottom display's settings, fills that display, and
  `openmw-ds-claim` tags the window so gamescope shows it (same as Eden Duo / Peanuts Native /
  dusklight-bottom). On a desktop it goes full screen on the smallest screen that is not the
  primary one. The window does not take focus, so the game keeps the controller.
- **The pause/options menu**: the companion's options panel over the bottom screen while the
  game's pause or title menu is open, as on Android.
- **Top-screen panels**: what Android draws over the game (conversation history, combat health,
  alchemy/enchanting/spellmaking, the DS map's top half, split looting and barter, persuasion,
  level-up, FPS, journal draft, the keyboard and quick-slot corner buttons) is drawn off screen by
  the bottom-screen app (`TopScreen.kt`) and shown by the game over its own GUI
  (`src/companion_top.cpp`, hooked in by `patches/0002`); taps on the panels go back to them.
  Show conditions are copied from `EngineActivity`.
- **Rumble**: the companion's haptic events (swing, hit, punch, hurt, fall) drive the
  controller's motors with Android's strengths (`src/companion_sdl.cpp`).
- **Multi-touch**: `openmw-ds-touch` reads the touchscreen through XInput 2.2 and feeds every
  finger to the bottom screen (pinch zoom on the map). Without a touchscreen, or if the X server
  will not hand over the touches, single-finger touch through the mouse is used.
- **Gyro aiming**: Josh's patch drives OpenMW's own gyro support, which on Linux uses a gyro the
  controller reports through SDL (e.g. a DualSense-style virtual controller). Whether the Thor's
  gyro shows up that way depends on ArmadaOS.
- Switches: `OPENMW_DS_TOP=0` (no top-screen panels), `OPENMW_DS_RUMBLE=0`,
  `OPENMW_DS_BOTTOM_MULTITOUCH=0`.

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
linux/tests/top-test.sh                    # the game side of the top-screen panels (Xvfb)
linux/build.sh                             # -> linux/out/openmw-ds-linux-<arch>.tar.gz
linux/build.sh --openmw-ref openmw-0.51.0  # another OpenMW
linux/apply-patches.sh <openmw-src> --report   # just check which patches apply
```

## Installing on the Thor

1. Download `OpenMW-DS-aarch64.tar.gz` from this repository's Releases (or the
   `OpenMW-DS-aarch64-…` artifact of an Actions run) and unpack it anywhere, e.g. in Desktop
   Mode's file manager or `tar -xzf OpenMW-DS-aarch64.tar.gz`.
2. First time only: `OpenMW-DS-aarch64/OpenMW-DS --launcher` opens OpenMW's own launcher to point
   it at your Morrowind data (its wizard can install it from the game's files) and pick mods.
3. `OpenMW-DS-aarch64/OpenMW-DS --install` sets up updates: it copies this build to
   `~/.local/share/openmw-ds/versions/` and adds an **OpenMW-DS** app entry. Add that entry to
   Steam (Desktop Mode: right-click → Add to Steam) and start the game from Steam's Game Mode.

### Updates and rollback

`~/.local/share/openmw-ds/openmw-ds-launch` (what the app entry starts) runs the current
version and, while you play, checks this repository's releases for a newer build of your
channel and downloads it. The next start tries it **on probation**:

- your OpenMW settings and saves are backed up first (`~/.local/share/openmw-ds/backups/`, the
  last 3 kept);
- after the session it checks how it went: the game must exit normally and the bottom screen
  must have connected and received in-game data (the bottom screen records this);
- good → it becomes the version to fall back to. Bad (a crash, or a bottom screen that never
  got data) → the previous version is put back at once, OpenMW's settings are restored from the
  backup, that build is never offered again, and the bottom screen says so at the next start.

`openmw-ds-launch --status | --check | --rollback | --use <id> | --channel stable|nightly |
--updates on|off`. `stable` follows the OpenMW version Josh's Android release uses; `nightly`
follows OpenMW's development branch.

Releases come from **Actions → OpenMW-DS Linux releases**: every Monday it builds with Josh's
newest companion code (no fork syncing needed), rebuilding only channels where something
changed, and publishes a release; a failed build opens an issue instead and players keep what
they have. Scheduled runs only start from the repository's default branch, so this branch
needs to be merged into `main` for the weekly run.

## Trying a build directly (Desktop Mode)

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

That tarball (`openmw-ds-linux-arm64`) uses the build machine's libraries; the
`OpenMW-DS-aarch64` bundle above is the one meant for other systems.

## Updating to a newer OpenMW

`linux/apply-patches.sh <src> --report` against the new version lists exactly which patches
need attention. Most failures after an OpenMW update are a hunk or two where the surrounding
code changed.
