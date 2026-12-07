# Architecture decisions (ADRs)

## ADR-1: Reuse the existing `System.load` loading path; do not add `dlopen`/custom linker.

**Context.** The task warns not to assume a `.so` can be `dlopen`/`System.load`ed.
**Finding.** The app **already** loads the device-built `libmain.so` from
`files/game/` via `System.load(absolutePath)` and points SDL at it via
`getMainSharedObject()` (`NoitaActivity`). The NEEDED deps (`libSDL2.so`,
`libc++_shared.so`, FMOD) are loaded first by `getLibraries()`/`super.loadLibraries()`.
**Decision.** The imported `libnoita.so` uses the **same** path: `GameInstall.activeLib(c)`
replaces `NativeBuild.gameLib(c)` as the resolution in `NoitaActivity.localGame()`.
No native runtime change, no custom linker, no `dlopen` from native code. Android
14's read-only requirement is handled by `setReadOnly()` before `System.load`.
**Consequences.** Three modes coexist: APK-baked (`main`), device-built, imported.

## ADR-2: The package carries only the code; game data stays separate.

**Context.** The recompiled `.so` is the game's CODE. The game DATA (`data.wak`,
locales) is proprietary and large, and the task forbids redistributing it.
**Decision.** `noita-android-arm64/` = `{libnoita.so, manifest.json}` only. Game
data continues to come from the user's GOG install (copied to
`/sdcard/noitadroid/Noita` for now; via `DocumentsProvider` into app-managed
storage as a P1 permission-reduction follow-up).
**Consequences.** The lightweight flow still needs the user to place game data on
the device. The primary objective ("play without recompiling on the phone") is
met because the *expensive* part (recompilation) moved to Linux.

## ADR-3: Versioned installations via a string preference, no symlinks.

**Context.** Task §5 wants multiple installations + active selection, Android-
compatible, no symlinks.
**Decision.** `files/Game/<version>/libnoita.so` per installation;
`SharedPreferences("game").active_install` = version | "device" | absent.
Switching changes only the string; the next `NoitaActivity` start loads the new
path. No symlinks, no file moves.
**Consequences.** Simple, atomic, survives reinstall (prefs + files dir).

## ADR-4: Package format — zip for v1, tar.zst as the distribution archive.

**Context.** Task §12 says use tar.zst for distribution. But the on-device
import must not pull in a native zstd dependency lightly.
**Decision.** The **distribution** archive is `noita-android-arm64.tar.zst`. The
**import** path accepts either: (a) a `.zip` containing `manifest.json` +
`libnoita.so`, or (b) a `.tar.zst`. For v1, the importer handles **zip** purely
in Java (no new dependency) and **tar.zst** via a small streaming zstd decoder
bundled as a native lib only if needed; the build defaults to producing **both**
a directory, a `.zip`, and a `.tar.zst`. The app's SAF import detects the type
by extension/content.
**Status.** v1 import implements zip (zero-dependency) + tar.zst via
`org.tukaani:xz` is not zstd — so tar.zst on-device is deferred; the build
produces a zip the app imports, and a tar.zst for host-to-host distribution.
Documented as a limitation.

## ADR-5: Lightweight variant via a Gradle property, not a product flavor.

**Context.** Task §8 wants separate build configs. The existing code uses a
property (`-Pnoitadroid.public`) to pick the stage dir.
**Decision.** Add `-Pnoitadroid.runtime` the same way. Build types (`debug`/
`release`) stay orthogonal. This minimizes the diff and matches the project's
conventions. `runtimeRelease` = `-Pnoitadroid.runtime` + `assembleRelease`;
`runtimeDebug` = `-Pnoitadroid.runtime` + `assembleDebug`; `developerRelease` =
existing `-Pnoitadroid.public` + `assembleRelease`.
**Consequences.** No flavor dimension explosion; the property selects stage dir,
`native` value, and which assets are packaged.

## ADR-6: FMOD import preserved in the lightweight variant via a small `d8.jar`.

**Context.** `FmodImport` dexes `fmod.jar` with D8 from the full toolchain. The
lightweight variant excludes the toolchain.
**Decision.** Bundle a standalone `assets/d8.jar` (a few MB) in the lightweight
variant. `FmodImport` looks for `d8.jar` in `files/toolchain/` first (full
variant), then in `assets/d8.jar` (lightweight), extracting the latter to
`files/d8/d8.jar` on first use. FMOD remains optional; the game runs silent
without it (`fmod_stub.c`).
**Consequences.** FMOD import works in all variants. The only toolchain-derived
asset in the lightweight APK is `d8.jar`.

## ADR-7: R8 stays disabled for v1.

**Context.** `isMinifyEnabled=false` because `FmodImport`/`AppFactory`/SDL2/FMOD
use reflection. The task says don't blindly enable R8 and don't use blanket
keeps.
**Decision.** Keep R8 disabled in v1. The dominant size win is excluding the
toolchain (hundreds of MB) and the single ABI (already done). A narrowly-scoped
keep-rules investigation (`-keep class org.libsdl.app.**`, `-keep class
org.fmod.**`, `-keep class io.github.zhouwuqi.noitadroid.AppFactory`, keep
`native` methods, keep `org.fmod.FMOD` reflective `init`/`close`) is a P2
follow-up, enabled only if it verifies clean.
**Consequences.** APK is larger than an R8-stripped one but reliably works.

## ADR-8: Game data path unchanged for P0; permission reduction is P1.

**Context.** `MANAGE_EXTERNAL_STORAGE` is required today because game data +
saves are in `/sdcard/noitadroid`. The task wants to investigate reducing this.
**Decision.** P0 keeps game data in `/sdcard/noitadroid/Noita` (minimal change,
reuses `GameCheck`). P1 introduces the `DocumentsProvider` exposing app-managed
storage so game data can live there, and points `NOITA_DIR`/`MINA4MAC_DATA` at
it, removing the permission. This is a larger change and not required for the
primary objective.
**Consequences.** The lightweight APK still requests
`MANAGE_EXTERNAL_STORAGE` in v1 (for game data). The `DocumentsProvider` is added
(v1) for user-data access regardless, but the permission is only dropped once
game data moves in-tree (P1).

## ADR-9: Branch from `android`, not `main`.

**Context.** The fork's development branch is `android` (HEAD `d09e0ce`); there
is no `main`.
**Decision.** `feat/external-game-library` branches from `android`. The `docs`
branch is an orphan. `main` is not created or merged into unless explicitly
instructed.

## ADR-10: GHCR image with large deps as `.tar.xz`.

**Context.** Task §18 requires the NDK etc. packaged as `.tar.xz`, extracted at
startup, archive deleted.
**Decision.** The Dockerfile copies the NDK as `ndk.tar.xz` into `/opt/archives/`
and the entrypoint extracts it to `$ANDROID_NDK_HOME` on first run (skipping if
`$ANDROID_NDK_HOME/.installed` exists), then deletes the archive. Same for any
other >500 MB component. The image thus ships one compressed copy.
