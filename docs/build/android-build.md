# Android build (lightweight APK + dev variants)

## Variants

| Variant | Command | Toolchain in APK | Game code | FMOD dex |
|---|---|---|---|---|
| `runtimeRelease` | `uv run tools/android/build_runtime.py --release` | No | Imported | `d8.jar` (small asset) |
| `runtimeDebug` | `uv run tools/android/build_runtime.py` | No | Imported | `d8.jar` |
| `developerRelease` (public, toolchain) | `uv run tools/android/build_app.py --release` | Yes | On-device build | full toolchain |
| dev (game baked in) | `uv run tools/android/build_game.py` | No | In APK | — |

## Build the lightweight APK

```sh
# prerequisites: NDK, deps.sh, build_all.py's LuaJIT build (for the kit, only in dev)
uv run tools/android/build_runtime.py --release
# -> build/android-runtime/noitadroid-<version>.apk
```

`build_runtime.py` stages `build/android-runtime/`:
- `jniLibs/arm64-v8a/libSDL2.so` (from `.local-deps/build/SDL2`).
- `jniLibs/arm64-v8a/libc++_shared.so` (from the NDK sysroot, when needed).
- `assets/d8.jar` (for FMOD import; produced by `build_toolchain.py:step_d8`
  logic, or copied from `.local-deps/toolchain/assets/d8.jar` if a toolchain
  build exists).
- `assets/noitadroid.properties` with `native=imported`, `native.abi=4`,
  `noita.exe.sha256`, `msvcp120.dll.sha256`, `data.wak.size`.

Then `./gradlew -q -Pnoitadroid.runtime assembleRelease` (or `assembleDebug`).

## Verify the lightweight APK excludes the toolchain

```sh
unzip -l build/android-runtime/noitadroid-*.apk | grep -E 'libnd_|toolchain.zip|kit.zip|libpython|libcapstone|libnd_innoextract'
# (no output = toolchain absent, as required)
unzip -l build/android-runtime/noitadroid-*.apk | grep -E 'libSDL2|libc\+\+_shared|d8.jar|noitadroid.properties'
# lib/arm64-v8a/libSDL2.so, assets/d8.jar, assets/noitadroid.properties present
```

CI runs these assertions (see `github-actions.md`).

## Build the standalone game package (separate)

```sh
NOITA_DIR=<GOG install> uv run tools/android/build_game.py --library --package
# -> dist/noita-android-arm64.tar.zst
```

The APK and the package are **independently distributable**: the APK is public
(contains no game/FMOD code); the package is the user's own recompiled code.

## Signing

Release builds sign with `.local-deps/keys/release.properties` when present
(the published APKs' key), else the debug key. Keep the key to allow in-place
updates.

## GHCR image

The recommended reproducible environment for both the package and the APK is
`ghcr.io/ancientcatz/noitadroid:latest` (see `github-actions.md`).
