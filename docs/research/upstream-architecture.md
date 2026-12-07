# Upstream architecture (investigation findings)

Investigation of `ancientcatz/noitadroid` at commit `d09e0ce` (branch `android`,
app version 0.3.0). All statements below are read from the actual source, not
assumed. File paths are relative to the repo root.

## What the project is

noitadroid is a **native Android port of Noita**: the Windows x86 (32-bit) game
is **statically recompiled to ARM64** and run on Android with no emulator, Wine,
or Proton. It is built on `mina4mac` (Paul Straw's Apple-Silicon recompiler),
retargeted to Android/Linux. (`README.md`, `docs/README.mina4mac.md`.)

The fork's active development branch is **`android`** (not `main`). HEAD `d09e0ce`
matches the commit referenced in the task. The fork has no `main` branch; the
task's "fork baseline" maps to `android`.

## The three build scripts

| Script | Produces | Carries the toolchain? | Carries game code? |
|---|---|---|---|
| `tools/android/build_app.py` | `build/android-app/noitadroid.apk` (`-Pnoitadroid.public`) | **Yes** (LLVM, Python, innoextract, D8) | No |
| `tools/android/build_game.py` | `build/android/noitadroid.apk` (dev) | No | **Yes** (baked into the APK) |
| `tools/android/build_toolchain.py` | `.local-deps/toolchain/{jniLibs,assets}` | Builds the toolchain the public APK ships | — |

`build_toolchain.py` is the heavy step: LLVM 21.1.8 multicall driver
(`libnd_llvm.so`), Python 3.14 (`libnd_python.so` + stdlib), capstone, pefile,
D8, innoextract — ~10 GB and an hour to build. This is what the **lightweight**
variant must exclude.

## The recompilation pipeline (host side)

`tools/discover.py` → `tools/build_all.py` → `tools/android/build_game.py`.

1. **`discover.py <module>`** (`module` ∈ {noita, msvcp120}): recursive-descent
   x86 code discovery over the PE's `.text`. Output:
   `build/<module>/discover.pkl` (decoded instructions, function starts, jump
   tables). **Target-independent** (pure PE analysis with capstone).

2. **`build_all.py`**: lifts every discovered function to chunked C
   (`build/<module>/gen/chunkNNN.c`, 128 chunks, round-robin), writes the combined
   `build/gen_all/{table.c, decls.h}` (the `FN_TABLE` of address→`F_<addr>`), and
   builds LuaJIT + the host launcher (`build/mina4mac`). The generated C is
   **target-independent** — `build_game.py` reuses it for Android.

3. **`build_game.py`** (Android): regenerates the SDL2 + GL bridges for Android
   (`build/android/gen/{sdl2_gen.c, gl_gen.c}`), recompiles the runtime + chunks
   for `aarch64-linux-android29` with `-march=armv8.2-a+rcpc`, links
   `libmain.so` (LuaJIT static, gl4es static, links `-lSDL2 -lGLESv3 -lEGL -lm
   -ldl -llog -landroid`), stages `jniLibs/arm64-v8a/{libmain.so, libSDL2.so,
   [libfmod.so, libfmodstudio.so], libc++_shared.so}`, writes
   `assets/noitadroid.properties`, then `./gradlew assembleDebug`.

**The recompilation already runs on Linux for Android ARM64.** The README's
"Building from source" documents exactly this. The NDK clang at
`.local-deps/ndk` (or `ANDROID_NDK_HOME`) drives it (`tools/target.py`:
`cc()` = `[NDK_BIN/clang, --target=aarch64-linux-android29, -march=armv8.2-a+rcpc]`).

## What `libmain.so` is and exports

`build_game.py:link()` writes a version script:
```
{ global: SDL_main; Java_io_github_zhouwuqi_noitadroid_*; local: *; };
```
So `libmain.so` exports `SDL_main` (the entry SDL's Java activity calls) and the
JNI natives of `NoitaActivity` (`nativeFrames`, `nativeHold`, `nativeSetCores`).
Everything else is local. `libmain.so` `NEEDED libSDL2.so` (and `libc++_shared.so`
when C++ is used; `libfmod.so`/`libfmodstudio.so` when FMOD is staged).

## The runtime (HLE shim)

`runtime/` is the High-Level-Emulation layer that stands in for the Windows
DLLs the recompiled game calls: `kernel32.c`, `msvcr120*.c`, `opengl32.c`,
`sdl2.c`, `fmod.c`/`fmod_stub.c`, `hle.c`, `proc.c`, `rt.c`, `heap.c`, `sched.c`,
`thread.c`, `galaxy.c`, `wininet.c`, `ws2_32.c`, `user32.c`, `shlwapi.c`,
`shell32.c`, `lua51.c` (LuaJIT bridge), `gles.c` (gl4es GLES context bridge),
`joblog.c`. `runtime/compat/` provides Darwin-header stand-ins
(`compat.h` force-included off-Apple).

`runtime/android_main.c` is the Android entry: `SDL_main` reads
`--home <dir> --game <dir> --fmod-dir <dir> --env NAME=VALUE` from
`NoitaActivity.getArguments()`, sets `NOITA_DIR`/`MINA4MAC_DATA`/`MINA4MAC_FMOD`,
redirects stdout/stderr to `<home>/noitadroid.log` + logcat, fits the display,
and calls `noitadroid_main` (`runtime/main.c`, compiled with `-Dmain=noitadroid_main`).

**`<home>` defaults to `/storage/emulated/0/noitadroid`** (shared storage,
requires `MANAGE_EXTERNAL_STORAGE`). `NOITA_DIR=<home>/Noita` (game files);
`MINA4MAC_DATA=<home>/save` (saves); `MINA4MAC_FMOD` = the native library
directory.

Critically: `SDL_main` checks `access(NOITA_DIR/noita.exe, R_OK)` and fails with
a message if missing. **The recompiled `libmain.so` is the game's CODE; the game
DATA (`data.wak`, locales, etc.) must also be present on the device.** The
`noita.exe` check is a sentinel that the game folder is there.

## The Android app (`android/app`)

20 Java files in `io.github.zhouwuqi.noitadroid`:
`SetupActivity` (launcher/first-screen), `NoitaActivity` (extends SDL's
`SDLActivity`), `GameCheck` (readiness checks), `NativeBuild` (device-build
state + paths), `BuildService` (foreground build), `FmodImport` (FMOD SAF
import + D8 dexing), `AppFactory` (AppComponentFactory that injects FMOD's dex
into the class loader), `GameDrawer`/`TouchOverlay`/`TouchControls`/`TouchEditor`/
`TouchIcons`/`PadMap`/`Perf`/`StatsOverlay` (controls + overlay), `SaveTransfer`
(save export/import), `GameState`, `RestartActivity`, `Lang`, `Ui`.

SDL2's Java glue comes from `.local-deps/src/SDL2/android-project/app/src/main/java`
(`build.gradle.kts: java.srcDir`). The app's own Java is in
`android/app/src/main/java`.

## Gradle (`android/app/build.gradle.kts`)

- `applicationId = io.github.zhouwuqi.noitadroid`, `versionCode=4`,
  `versionName="0.3.0"`, `compileSdk=36`, `minSdk=30`, `targetSdk=36`.
- **`minSdk=30`** because of `MANAGE_EXTERNAL_STORAGE` (all-files access), where
  the game and saves live today.
- **`abiFilters += "arm64-v8a"`** — ABI filtering is **already done**.
- `-Pnoitadroid.public` switches the stage dir to `build/android-app` (toolchain
  variant). Without it, stage = `build/android` (dev variant with game baked in).
- `isMinifyEnabled = false` with the comment *"FmodImport and AppFactory reach
  classes by name"* — R8 is disabled because of reflection.
- `extractNativeLibs = true` (libs extracted to the native lib dir so
  `runtime/fmod.c` can dlopen them by path and the toolchain programs run).
- `AppFactory` is registered as `android:appComponentFactory`.
- FMOD's `fmod.jar` is included as a dependency only in the non-public variant
  (`if (!public) implementation(fileTree(...fmod.jar))`).

## GOG build identity

`tools/android/device_build.py` pins the supported build:
```
EXPECTED = {
  "noita.exe":   "f0f5ffd1c64558663ac7cffaf689f4899732a56494c3530b806bf3357d094363",
  "msvcp120.dll":"87c42ca155473e4e71857d03497c8cbc28fa8ff7f2c8d72e8a1f39b71078f608",
}
NATIVE_ABI = 4   # the app<->libmain.so native interface version
```
`GameCheck.GOG_BUILD = "20250125-1640"`. `NativeBuild.need()` compares the
device-built `libmain.json`'s `abi` and `noita.exe` sha256 against these.

## Conclusion

The expensive recompilation **already runs on Linux**; the on-device build is an
*alternative* path that ships the whole toolchain in the APK. The lightweight
effort therefore does **not** need to reimplement the recompiler — it needs to
(1) stop `build_game.py` at a distributable library + manifest, and (2) make the
APK import that library instead of building on device. The loading mechanism to
do (2) already exists (see `android-library-loading.md`).
