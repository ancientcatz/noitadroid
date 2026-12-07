# Android build configuration

The Gradle project (`android/`) and how the lightweight variants are added.

## Existing variants

`android/app/build.gradle.kts` selects a **stage dir** from a Gradle property:

```kotlin
val public = providers.gradleProperty("noitadroid.public").isPresent
val stage = repo.resolve(if (public) "build/android-app" else "build/android")
```

| Property | Stage dir | Toolchain in APK? | Game code in APK? | Built by |
|---|---|---|---|---|
| *(none)* | `build/android` | No | **Yes** (`libmain.so` in jniLibs) | `build_game.py` (dev) |
| `-Pnoitadroid.public` | `build/android-app` | **Yes** (toolchain.zip, kit.zip, `libnd_*.so`) | No | `build_app.py` |

- `build_app.py` stages `jniLibs/{libSDL2.so, libnd_llvm.so, libnd_ld.so,
  libnd_python.so, libcapstone.so, libnd_innoextract.so}` and
  `assets/{toolchain.zip, kit.zip, noitadroid.properties}`.
- `build_game.py` stages `jniLibs/{libmain.so, libSDL2.so, [libfmod.so,
  libfmodstudio.so], libc++_shared.so}` and `assets/noitadroid.properties`.

## New lightweight variant (`-Pnoitadroid.runtime`)

A third mode that **excludes the compiler toolchain** and **expects the game
code to be imported** at runtime:

| Property | Stage dir | Toolchain? | Game code? | D8 (for FMOD)? |
|---|---|---|---|---|
| `-Pnoitadroid.runtime` | `build/android-runtime` | **No** | **No** (imported) | **Yes** (small `d8.jar`) |

Staged by a new `tools/android/build_runtime.py` (mirrors `build_app.py` but
skips `toolchain.zip`/`kit.zip`/`libnd_*.so` and instead stages only
`jniLibs/{libSDL2.so, libc++_shared.so}` + `assets/{d8.jar,
noitadroid.properties}` with `native=imported`). The properties set
`native=imported` so `GameCheck`/`NativeBuild.onDevice()` recognize the mode and
`native.abi=NATIVE_ABI`.

### Build-type split (task §8)

The task asks for `runtimeRelease`/`runtimeDebug`/`developerRelease`. Mapped to
the existing Gradle structure (which uses build types `release`/`debug` +
the property for the stage dir), the lightweight variants are:

- `runtimeRelease`: `-Pnoitadroid.runtime` + `assembleRelease`
- `runtimeDebug`: `-Pnoitadroid.runtime` + `assembleDebug`
- `developerRelease`: existing `-Pnoitadroid.public` (or no property) +
  `assembleRelease` — the existing toolchain/dev build, unchanged.

Using a Gradle **property** (not a product flavor) keeps the change minimal and
matches the existing `-Pnoitadroid.public` pattern; the property selects the
stage dir, the `native` value in `noitadroid.properties`, and which assets are
packaged. Build types (`debug`/`release`) remain orthogonal.

## What the lightweight APK contains

- The Android application (all Java: SetupActivity, NoitaActivity, GameCheck,
  GameImport, GameInstall, DocumentsProvider, FmodImport, controls, etc.).
- SDL2 Java glue + `libSDL2.so` (arm64-v8a).
- `libc++_shared.so` (when needed).
- `assets/d8.jar` (for FMOD import).
- `assets/noitadroid.properties` (`native=imported`, `native.abi`, expected
  hashes, `data.wak.size`).
- The launcher icon (`ic_app`).

## What it excludes (verified absent)

No `libnd_llvm.so`, `libnd_ld.so`, `libnd_python.so`, `libcapstone.so`,
`libnd_innoextract.so`; no `assets/toolchain.zip`; no `assets/kit.zip`; no
Python stdlib; no LLVM/clang headers/sysroot; no innoextract; no
`libmain.so`/`libfmod*.so` baked in. CI verifies these are absent from the APK
(see `github-actions.md`).

## ABI filtering (task §10)

**Already done**: `defaultConfig { ndk { abiFilters += "arm64-v8a" } }`. Only
`arm64-v8a` is packaged. No change needed; CI asserts the APK contains no other
ABI.

## R8 / minification (task §11)

Currently `isMinifyEnabled = false` because `FmodImport` and `AppFactory` reach
classes by name (reflection), and SDL2's Java glue + FMOD's `org.fmod.*` (loaded
from dex at runtime) must be preserved. The lightweight variant keeps R8
**disabled** for now (functionality over size). A narrowly-scoped keep-rules
investigation is documented in `decisions/architecture-decisions.md` as a P2
follow-up; the primary size win is excluding the toolchain (~hundreds of MB),
not R8.

## Signing

Unchanged: release builds sign with `.local-deps/keys/release.properties` when
present, else the debug key. The published APKs' certificate SHA-256 is in the
README.

## `extractNativeLibs`

`true` in the manifest + `packaging { jniLibs.useLegacyPackaging = true }`. This
extracts `.so` files to the native lib dir so `runtime/fmod.c` can dlopen them
by path. The lightweight variant keeps this (FMOD, when imported, is loaded by
path too; and SDL2 expects it).
