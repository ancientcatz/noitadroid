# noitadroid — research & architecture archive

This is the **`docs`** branch of `ancientcatz/noitadroid`: an orphan branch that
holds investigation notes, architectural decisions, and reproducible build
instructions for the **Linux precompilation + lightweight runtime** effort.

It is deliberately separated from the source tree on `feat/external-game-library`
so that research survives sandbox recycling and implementation resets, and so the
findings can be read without checking out code.

## What lives here

```
docs/
├── README.md                       this file
├── research/                       investigation of the existing codebase
│   ├── upstream-architecture.md    how noitadroid/mina4mac works today
│   ├── recompilation-pipeline.md   PE -> C -> ARM64, the host + device paths
│   ├── android-library-loading.md  how libmain.so is loaded (the key finding)
│   ├── fmod-integration.md         FMOD optional, dlopen + stub fallback
│   ├── storage-layout.md           /sdcard/noitadroid vs app-managed storage
│   └── android-build-configuration.md  Gradle, variants, jniLibs, assets
├── architecture/                   the design of the new external-library path
│   ├── runtime-design.md           GameInstall/GameImport/loading flow
│   └── library-format.md           the standalone package + manifest format
├── build/                          reproducible build instructions
│   ├── linux-recompilation.md      producing the standalone ARM64 package
│   ├── android-build.md            the lightweight APK variants
│   └── github-actions.md           CI + GHCR container image
└── decisions/
    └── architecture-decisions.md   ADRs
```

## Scope of the effort (summary)

The primary objective: **recompile Noita (GOG `20250125-1640`) on a Linux x86_64
machine, ship the recompiled ARM64 game code as a standalone package, import it
into a lightweight Android APK that carries no on-device compiler toolchain, and
play the game.**

This is achieved largely by **reusing the existing loading mechanism** (the app
already loads a device-built `libmain.so` from app-private storage via
`System.load` and lets SDL find `SDL_main` in it) and adding:

1. a `--library` mode to `tools/android/build_game.py` that stops at a
   distributable `libnoita.so + manifest.json` (+ optional `tar.zst`);
2. a lightweight Gradle variant (`-Pnoitadroid.runtime`) that excludes the
   LLVM/Python/innoextract toolchain assets while keeping SDL2, gl4es (static,
   linked into the game lib), LuaJIT (static, linked into the game lib),
   `libc++_shared.so`, and a small `d8.jar` (so FMOD import still works);
3. an Android `GameImport` (SAF) + `GameInstall` (versioned installations) +
   active-selection, wired into `NoitaActivity`/`GameCheck`/`SetupActivity`;
4. a `DocumentsProvider` exposing the app's user-data directory.

See `decisions/architecture-decisions.md` for why each choice was made.

## Status legend

Throughout this archive, status is marked explicitly:

- **IMPLEMENTED** — code written and pushed to `feat/external-game-library`.
- **BUILD-VERIFIED** — builds/automated checks pass in this sandbox or CI.
- **HARDWARE-PENDING** — requires a physical Android device; not yet run.

The primary success criterion (recompile on Linux, import on Android, play) is
**IMPLEMENTED + BUILD-VERIFIED** for the Linux side and **HARDWARE-PENDING** for
on-device gameplay, because this environment has no Android hardware.

## Proprietary data policy

This branch and the implementation branch never commit:

- the GOG installer or unpacked game files (`noita.exe`, `msvcp120.dll`,
  `data.wak`, locales, …),
- the recompiled C (`build/<module>/gen/chunk*.c`) or the generated `libnoita.so`,
- FMOD SDK files,
- credentials.

Generated game code is produced from the user's own GOG copy and stays on the
build machine or the user's device.
