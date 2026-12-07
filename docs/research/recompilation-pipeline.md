# Recompilation pipeline

How Noita's x86 Windows code becomes ARM64 Android native code, and where the
Linux precompilation fits.

## Inputs

- **GOG offline installer** `setup_noita_20250125-1640_(79502).exe` (the user's
  own copy; ~1.5 GB). Unpacked with `innoextract --gog -d .local-deps/noita-gog`.
- **NDK** at `.local-deps/ndk` (symlink to `<sdk>/ndk/29.0.14206865`) or
  `ANDROID_NDK_HOME`. Pinned: NDK 29.0.14206865, API 29.
- **gl4es + SDL2** built by `tools/android/deps.sh` into `.local-deps/build/`.
- **LuaJIT** submodule (`third_party/luajit`), built by `build_all.build_luajit()`
  for the target (static `libluajit.a`).

## Stages (all run on Linux for the Android target)

```
innoextract --gog -d .local-deps/noita-gog setup_noita_20250125-1640_(79502).exe
export NOITA_DIR=$PWD/.local-deps/noita-gog

# optional FMOD (sound): stages libfmod.so/libfmodstudio.so into .local-deps/fmod
tools/android/setup_fmod.sh path/to/fmodstudioapi20123android.tar.gz

# 1. discovery (target-independent PE analysis; cached in build/<module>/discover.pkl)
for m in noita msvcp120; do uv run tools/discover.py $m; done

# 2. host recompilation: PE -> C (build/<module>/gen/chunk*.c, build/gen_all/table.c+decls.h)
uv run tools/build_all.py

# 3. Android ARM64 game artifact (NEW: --library for a standalone package)
uv run tools/android/build_game.py --library
```

### Stage 1 — discovery (`tools/discover.py`)

Recursive-descent x86 decode of `.text` with capstone (CS_MODE_32). Seeds: the
PE entry point, exports in `.text`, relocation targets in `.text`, direct call
targets. Handles jump tables and (for `msvcp120`, which merges `.rdata` into
`.text`) weak seeds with a `plausible()` straight-line decode check. Output:
`build/<module>/discover.pkl` = `{insns, calls, jump_tables, unresolved,
import_calls}`. Pure analysis — no target dependency. Runs once per module.

### Stage 2 — lift (`tools/build_all.py`)

- Computes register-preservation summaries (`tools/regsum.py`,
  `tools/slots.py`) per module — `msvcp120` first, because `noita`'s summaries
  use its exports'.
- Lifts each function to C with `tools/lift.py` (`FnLifter`), in 128 chunks
  (round-robin by default; `--chunking contiguous` keeps neighbours). Unliftable
  functions become `guest_unimpl` stubs. Inline caches at sites in
  `tools/icache_sites.txt`.
- Writes `build/gen_all/decls.h` (`void F_<addr>(CPU*)` prototypes) and
  `build/gen_all/table.c` (`FN_TABLE[]` + `IC_TARGETS[]`).
- Builds LuaJIT for the target (`build/luajit/` on Linux,
  `build/android/luajit/` on Android).
- Compiles the runtime + chunks for the **host** target and links the host
  launcher `build/mina4mac`, the harness `build/harness_all`, and `build/bench`.

The generated C is **target-independent**: it uses the recompiler's own `CPU`
struct and `guest_*` helpers (`runtime/rt.c`, `runtime/cpu.h`), not platform
ABI. `build_game.py` reuses `build/<module>/gen/chunk*.c` and
`build/gen_all/table.c` unchanged for Android.

### Stage 3 — Android game artifact (`tools/android/build_game.py`)

`NOITADROID_TARGET=android` is forced at the top of the script. Then:

1. **Bridge generation** (`generate_bridges()`): `tools/gen_sdl.py` and
   `tools/gen_gl.py` regenerate `build/android/gen/{sdl2_gen.c, gl_gen.c}` for
   Android (SDL2's arm64 struct layouts; gl4es's GL function set). Replaces a
   file only when it changed.
2. **LuaJIT** built for Android (`build/android/luajit/src/libluajit.a`, static,
   PIC throughout, `TARGET_SYS=Linux`, cross-compiled with the NDK clang).
3. **Compile** (`compile_one`, `mp.Pool`): every chunk + runtime file +
   generated bridge → `build/android/obj/*.o`, with
   `--target=aarch64-linux-android29 -march=armv8.2-a+rcpc -O2 -fPIC
   -flto=thin` (+ PGO flags when `--pgo`). Incremental: an object is rebuilt
   only when its source or the shared dependency mtime (`deps_mtime`) is newer;
   a flags change rebuilds all.
4. **Link** (`link()`): `libmain.so` from all objects + LuaJIT + gl4es (static
   `libGL.a`) + `-lSDL2 -lGLESv3 -lEGL` + `-lm -ldl -llog -landroid`, with a
   version script `{ global: SDL_main; Java_io_github_zhouwuqi_noitadroid_*;
   local: *; }`, `--gc-sections`, `--no-undefined`,
   `-Wl,-z,max-page-size=16384`. ThinLTO cache in `build/android/lto_cache`.
5. **Stage** (`stage()`): copies `libmain.so`, `libSDL2.so`, (when present)
   `libfmod.so`/`libfmodstudio.so`, and `libc++_shared.so` (when a NEEDED entry
   requires it) into `build/android/jniLibs/arm64-v8a/`.
6. **Build info** (`write_build_info()`): `assets/noitadroid.properties` with
   `noita.exe.sha256`, `msvcp120.dll.sha256`, `data.wak.size`, and `fmod`
   version (when staged).
7. **Icon** (`make_icon()`): from the game's `data/icon.bmp`.
8. **APK** (unless `--no-apk`): `./gradlew assembleDebug` →
   `build/android/noitadroid.apk` (with the game baked in).

### The new `--library` mode

`build_game.py` already has `--no-apk` (stop after `libmain.so` + staging +
properties + icon). The `--library` mode adds, on top of `--no-apk`:

- renames the output concept to a **standalone distributable package**:
  `dist/noita-android-arm64/{libnoita.so, manifest.json}` (the `.so` is the same
  `libmain.so` content; `libnoita.so` is the distribution name);
- writes a **versioned manifest** (format, game version, arch, platform,
  minimum API, library filename, NATIVE_ABI, source hashes);
- optionally emits a `sha256` sidecar (not required for install);
- packs the package as `dist/noita-android-arm64.tar.zst`.

See `architecture/library-format.md` for the manifest schema and why the
package carries only the code (the game DATA stays separate — see
`storage-layout.md`).

## What does NOT run on the device (lightweight flow)

With `--library`, the device never runs: Python, the recompiler (`lift.py`),
capstone, pefile, LLVM/clang/lld, innoextract, or the discovery step. It only
`System.load`s the produced `libnoita.so` and runs SDL's `SDL_main`. The NDK
clang/lld still run **on Linux** to produce the `.so`; they are not shipped.

## Pinned versions

| Component | Version | Source |
|---|---|---|
| NDK | 29.0.14206865 | `tools/android/deps.sh`, `target.ANDROID_API=29` |
| Android API (compile) | 29 | `target.ANDROID_API` |
| LLVM (toolchain only) | 21.1.8 | `build_toolchain.py:LLVM_VERSION` |
| Python (toolchain only) | 3.14.9 | `build_toolchain.py:PYTHON_VERSION` |
| SDL2 | 2.32.10 | `deps.sh:SDL2_TAG` |
| gl4es | bc4314d (2026-10-30) | `deps.sh:GL4ES_REV` |
| LuaJIT | v2.1 (submodule) | `.gitmodules` |
| capstone (toolchain only) | 5.0.9 | `build_toolchain.py` |
| GOG Noita build | 20250125-1640 | `device_build.EXPECTED`, `GameCheck.GOG_BUILD` |

The "toolchain only" rows are excluded from the lightweight APK.
