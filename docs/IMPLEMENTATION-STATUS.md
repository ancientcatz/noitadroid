# Implementation status

Status of the `feat/external-game-library` branch against this archive's design, as of the
last push. Updated as work lands.

Legend: **IMPLEMENTED** (code pushed) · **BUILD-VERIFIED** (automated check passes) ·
**HARDWARE-PENDING** (needs a physical Android device).

## P0 — make the game playable without recompiling on the phone

| Item | Status | Notes |
|---|---|---|
| Understand the existing recompiler | BUILD-VERIFIED | `research/upstream-architecture.md`, `research/recompilation-pipeline.md` |
| `tools/android/build_game.py --library` (standalone ARM64 package + manifest) | IMPLEMENTED · BUILD-VERIFIED | `--library [--package] [--checksum] [--no-fmod] [--jobs]`; manifest writer exercised by `android-build.yml` (constants + `--help` surface); full recompile needs a staged GOG install (manual dispatch). |
| Understand the existing loading mechanism | BUILD-VERIFIED | `research/android-library-loading.md`: the app already loads a device-built `libmain.so` via `System.load` and points SDL at it. |
| Load the externally compiled game through the app | IMPLEMENTED · BUILD-VERIFIED (compile) | `GameInstall.activeLib()` replaces `NativeBuild.gameLib()` in `NoitaActivity.localGame()`; the lightweight APK that compiles in CI (`ci.yml` green) loads the imported `libnoita.so` through the unchanged `System.load` + `getMainSharedObject` path. On-device `System.load` of the imported `.so` is HARDWARE-PENDING. |
| Noita starts and runs | HARDWARE-PENDING | No Android device in this environment. The runtime path is unchanged (the same `libmain.so` content the dev APK bakes in), so the risk is low, but gameplay is not claimed as verified. |

## P1 — lightweight application

| Item | Status | Notes |
|---|---|---|
| Lightweight APK variant (`-Pnoitadroid.runtime`) | IMPLEMENTED · BUILD-VERIFIED | `build.gradle.kts` + `tools/android/build_runtime.py`; `ci.yml` builds `build/android-runtime/noitadroid.apk`. |
| Game package importing (SAF) | IMPLEMENTED · BUILD-VERIFIED (compile) | `GameImport` (zip): manifest validation + ELF AArch64 check + streaming + atomic staging; routed from `SetupActivity`. On-device import is HARDWARE-PENDING. |
| Versioned game installations | IMPLEMENTED · BUILD-VERIFIED (compile) | `GameInstall`: `files/Game/<version>/`, active-selection pref, `Switch installation…` UI. |
| FMOD optional | IMPLEMENTED · BUILD-VERIFIED (compile) | `fmod_stub.c` silent fallback (existing); `FmodImport.d8Jar()` falls back to bundled `assets/d8.jar` in the lightweight variant. On-device FMOD import is HARDWARE-PENDING. |
| DocumentsProvider | IMPLEMENTED · BUILD-VERIFIED (compile) | `NoitaDocumentsProvider` exposes `files/` as a document tree; registered in `AndroidManifest.xml`. On-device browse is HARDWARE-PENDING. |

## P2 — optimization and automation

| Item | Status | Notes |
|---|---|---|
| ABI filtering (`arm64-v8a` only) | BUILD-VERIFIED | Already in `build.gradle.kts`; `ci.yml` asserts only `lib/arm64-v8a/` is packaged. |
| R8 / minification | DEFERRED | Kept `isMinifyEnabled=false` (reflection: `AppFactory`/`FmodImport`/SDL2/FMOD). Documented in `decisions/architecture-decisions.md` ADR-7 as a follow-up; the dominant size win is excluding the toolchain. |
| `ci.yml` | BUILD-VERIFIED (green) | Builds the runtime APK; asserts the toolchain is absent, arm64-only, and runtime components present; uploads the public APK. |
| `android-build.yml` | BUILD-VERIFIED (green) | Validates the `--library` surface and manifest writer; full recompile only on manual dispatch with a staged GOG install. |
| `container.yml` + Dockerfile + entrypoint | BUILD-VERIFIED (green) | GHCR `ghcr.io/ancientcatz/noitadroid:{latest,sha-<commit>}`; NDK packaged as `.tar.xz` (parallel fast xz), extracted by `docker/entrypoint.sh` on first run. The image build runs in CI; the `verify` job checks the toolchain is usable. See the workflow run for the current status. |

## CI results (last checked)

- `ci.yml` — **green** on `c968cb1`: the lightweight APK builds; the compiler toolchain is absent from the
  APK; only `arm64-v8a` is packaged; `libSDL2.so`, `assets/d8.jar`, `assets/noitadroid.properties` are present.
- `android-build.yml` — **green**: `build_game.py --help` lists `--library/--package/--checksum/--no-fmod`;
  `device_build` constants (NATIVE_ABI=4, the GOG `20250125-1640` hashes) are correct.
- `container.yml` — **green**: `ghcr.io/ancientcatz/noitadroid:{latest,sha-<commit>}` builds and pushes;
  the `verify` job pulls the image and confirms clang/lld/cmake/ninja/python/uv/innoextract/java + the NDK
  (extracted by the entrypoint from `ndk.tar.xz`) + `gradlew --version` all work.

## What is NOT claimed

- **On-device gameplay** is not verified: this environment has no Android hardware. The exact remaining
  steps are in `build/linux-recompilation.md` and the implementation-branch README (recompile on Linux with
  your GOG copy, import the `.zip`, copy the game data, Start). The runtime path is unchanged from the
  shipped dev build, so the imported `libnoita.so` loads through the same `System.load` + `SDL_main`
  mechanism the device-built code already uses.
- **Full recompilation in public CI** is not run (proprietary GOG data). It runs locally or in the GHCR
  image with a mounted installer.
- **R8** is not enabled (deferred per ADR-7).
- **On-device tar.zst import** is deferred (ADR-4): the import reads a `.zip`; the `.tar.zst` is the host
  distribution archive.
