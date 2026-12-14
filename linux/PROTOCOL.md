# OpenMW-DS for Linux: the bottom-screen connection

The game (OpenMW with the companion patches) and the bottom-screen program talk over a Unix
stream socket. The game listens; the bottom-screen program connects.

**Socket path:** `$OPENMW_DS_SOCKET` if set, else `$XDG_RUNTIME_DIR/openmw-ds.sock`, else
`/tmp/openmw-ds-<uid>.sock`. One bottom screen at a time: a new connection replaces the old.

## Frames

Everything is little-endian.

```
u32  length      bytes that follow (type + payload), at most 64 MiB
u8   type
...  payload
```

Payload building blocks: `u8`, `u32`, `i32`, `f32` (IEEE 754), `str` (`u32` byte count +
UTF-8), `bytes` (`u32` count + raw bytes).

Unknown frame types are ignored by both sides, so a newer program can talk to an older game
and vice versa. Incompatible changes bump the protocol version.

## Game → bottom screen

| Type | Payload | Meaning |
|---|---|---|
| `H` | `u32 protocol`, `str "openmw-ds-linux"`, `u32 n`, n × (`str name`, `str signature`) | First frame on every connection. The list is every native function the game accepts (see `N`), with signatures like `(Z)V`. |
| `C` | `str method`, `str jniSignature`, arguments | A call that Android's engine makes into Kotlin (`EngineActivity.onCompanionLine` etc.). |
| `E` | — | End of the replay: everything before this was remembered from before the connection, everything after is live. |
| `R` | `u32 id`, `u8 ok`, `str type`, value | Result of an `N` call with a non-zero id. |
| `p` | echo | Answer to `P`. |
| `W` | `str path`, `u32 width`, `u32 height`, `u32 headerSize` | The top-screen panels' shared memory (made by `src/companion_top.cpp`, at the game window's size). Sent again when the window is resized; replayed to late bottom screens. |
| `t` | `u8 action`, `f32 x`, `f32 y` | A tap on a top-screen panel (0 down, 1 move, 2 up), in panel pixels. The game does not see these presses. |

`C` arguments follow the JNI signature in order: `I` → `i32`, `F` → `f32`, `Z` → `u8`,
`Ljava/lang/String;` → `str`, `[B` → `bytes`, `[I` → `u32 n` + n × `i32`, `[F` → `u32 n` +
n × `f32`. The current callbacks (from `androidmain.cpp`):

| method | signature | |
|---|---|---|
| `onCompanionLine` | `(Ljava/lang/String;)V` | One `COMPANION_*` line (JSON after the prefix), exactly as on Android; parse with the same code as `LogParser.kt`. |
| `onCompanionMapTexture` | `(IIIIIFFFFF[B)V` | Local map segment: width, height, segX, segY, isInterior, boundsMinX/Y, angle, centerX/Y, RGBA. |
| `onCompanionGlobalMapBase` | `(IIIIII[B)V` | World map base image. |
| `onCompanionGlobalMapOverlay` | `(II[B)V` | World map overlay. |
| `onCompanionMapFog` | `(IIIII[B)V` | Fog of war for a map segment. |
| `onHudVisibilityChanged` | `(Z)V` | The game's HUD was shown or hidden. |

New callbacks added to `androidmain.cpp` come through automatically with their own
signatures.

**Replay.** The game remembers the last 20,000 lines and the newest image per
(callback, first three ints), and sends them right after `H` to every new connection, then
`E`. A bottom screen that starts late, or restarts, gets the current state.

**Back-pressure.** The game never waits for the bottom screen. If it falls behind by more
than 96 MiB, queued images are dropped (lines never are).

## Bottom screen → game

| Type | Payload | Meaning |
|---|---|---|
| `H` | `u32 protocol`, `str program name` | Optional, logged by the game. |
| `N` | `u32 id`, `str name`, `u8 argc`, argc × (`u8 type`, value) | Call `Java_org_openmw_EngineActivity_<name>` in `androidmain.cpp`, as Kotlin does on Android. Types: `Z` + `u8`, `I` + `i32`, `F` + `f32`, `S` + `str`. If `id` is not 0, the game answers with `R`. |
| `K` | `u8 down`, `i32 keyCode` | Press (1) or release (0) a key. The code is Android's `KeyEvent.KEYCODE_*`, as the companion passes to `SDLActivity.onNativeKeyDown/Up`; the game turns it into an SDL key event (`src/companion_sdl.cpp`), so the player's own bindings apply. |
| `P` | anything | Ping; answered with `p` and the same bytes. |

Examples: `setCompanionDsMap` `Z 1` (put the map on the bottom screen),
`sendCompanionCommand` `S "CMP:equip <id>"` (every `CompanionActions.kt` action),
`getCompanionQuickKeys` (returns `S`), `drainCompanionHaptics` (returns `[I`).

Calls run on the game's I/O thread, the way Kotlin's UI thread calls them on Android;
`androidmain.cpp` already hands anything engine-bound to the engine thread.

`R` values: `V` nothing; `Z`/`I` → `i32`; `S` → `str`; `[I` → `u32 n` + n × `i32`;
`[F` → `u32 n` + n × `f32`.

## Top-screen panels (shared memory)

The bottom screen draws Josh's top-screen panels (conversation history, combat health, alchemy,
enchanting, spellmaking, the DS map's top half, split looting/barter, persuasion, level-up, FPS,
journal draft, the corner buttons) off screen and writes them into the file named by `W`:

```
64-byte header: char[8] "OMWDSTOP", u32 version, u32 width, u32 height, u32 stride,
                u32 seq   (bottom screen: +1 after each finished frame)
                u32 flags (bottom screen: 1 = something to show, 2 = it takes taps)
then width x height pixels, BGRA, premultiplied alpha, top row first
```

The game draws them after its own GUI. A press goes to the panels when they take taps and the
pixel under it is not transparent; that press then stays with them until it is released.

## Trying it

`openmw-ds-probe` (installed next to the game) speaks this protocol:

```sh
openmw-ds-probe                     # watch what the game sends
openmw-ds-probe --summary 30        # counts per callback over 30 s
openmw-ds-probe natives             # what the game accepts
openmw-ds-probe call setCompanionDsMap Z1
openmw-ds-probe cmd "CMP:journal"
openmw-ds-probe key 68              # ` : the console
```
