# Linux recompilation (reproducible)

Produce the standalone Android ARM64 game package on a Linux x86_64 machine.

## One-time environment setup

```sh
# Ubuntu 24.04 (or equivalent). Versions pinned to match the project.
sudo apt install git clang lld cmake ninja-build make innoextract openjdk-17-jdk \
                 libsdl2-dev libgles-dev libegl-dev libzstd1 zstd xz-utils
curl -LsSf https://astral.sh/uv/install.sh | sh        # uv runs the build scripts

# Android SDK + NDK (pinned)
sdkmanager "platform-tools" "platforms;android-36" "build-tools;36.0.0" "ndk;29.0.14206865"
export ANDROID_HOME=<sdk root>
git clone --recursive https://github.com/ancientcatz/noitadroid
cd noitadroid
mkdir -p .local-deps
ln -s "$ANDROID_HOME/ndk/29.0.14206865" .local-deps/ndk
echo "sdk.dir=$ANDROID_HOME" > android/local.properties
tools/android/deps.sh                         # gl4es + SDL2 for arm64 (and gl4es-linux)
```

Or use the GHCR image `ghcr.io/ancientcatz/noitadroid:latest` which has all of
this preinstalled (see `github-actions.md`).

## Recompile + package

```sh
# 1. Unpack your GOG installer (your own copy; never committed)
innoextract --gog -d .local-deps/noita-gog "setup_noita_20250125-1640_(79502).exe"
export NOITA_DIR="$PWD/.local-deps/noita-gog"

# 2. (optional) FMOD for sound
tools/android/setup_fmod.sh path/to/fmodstudioapi20123android.tar.gz

# 3. Discovery (once per module; cached)
for m in noita msvcp120; do uv run tools/discover.py $m; done

# 4. Host recompilation: PE -> C
uv run tools/build_all.py

# 5. Standalone Android ARM64 game package
uv run tools/android/build_game.py --library
```

## Output

```
dist/
├── noita-android-arm64/
│   ├── manifest.json
│   └── libnoita.so
├── noita-android-arm64.tar.zst          (optional, --package)
└── noita-android-arm64.sha256           (optional, --checksum)
```

`libnoita.so` is the recompiled game code (the same `libmain.so` the dev APK
bakes in), linked for `aarch64-linux-android29` with `-march=armv8.2-a+rcpc`,
ThinLTO, exporting `SDL_main` + `Java_io_github_zhouwuqi_noitadroid_*`.

## `--library` options

```
uv run tools/android/build_game.py --library [--package] [--checksum] [--lto thin|off] [--jobs N] [--no-fmod]
```
- `--library` — produce the standalone package (implies `--no-apk`).
- `--package` — also write `dist/noita-android-arm64.tar.zst`.
- `--checksum` — also write `dist/noita-android-arm64.sha256` (convenience).
- `--lto thin|off` — ThinLTO (default) or none.
- `--jobs N` — parallel compile jobs (default `os.cpu_count()`).
- `--no-fmod` — skip FMOD staging even if `.local-deps/fmod` has it (FMOD is
  optional; the game runs silent without it).

## Incremental

`build_game.py` is incremental: objects in `build/android/obj/` are rebuilt only
when their source or shared headers are newer, or when the compile flags change
(`deps_mtime`). Re-running `--library` after a small source change re-links
quickly. Discovery (`build/<module>/discover.pkl`) and the host-generated C
(`build/<module>/gen/`) are reused across Android builds.

## Version detection

`--library` reads `noita.exe`/`msvcp120.dll` from `NOITA_DIR` and writes their
sha256 into the manifest. If they do not match `device_build.EXPECTED` (the GOG
`20250125-1640` build), the manifest's `game_version` is still recorded but the
app will reject the package at import (`game_version != GOG_BUILD`). The build
itself does not abort — the recompiler works on any PE — but the app gates on
the supported build. (A clear log line names the mismatched hashes.)

## Do not commit

`build/`, `.local-deps/`, and `dist/` are gitignored. The generated C, the
`.so`, and the GOG files are proprietary/derived and never enter Git or public
Actions artifacts.
