# GitHub Actions + GHCR

CI, the public APK build, and the GHCR container image. **Proprietary game data
never enters public Actions artifacts or releases.**

## Workflows

```
.github/workflows/
├── ci.yml                 formatting + the runtime's host tests + lightweight APK build + toolchain-absence assertions
├── android-build.yml      public APK build (runtimeRelease) + standalone package format checks (no game data)
└── container.yml          build + publish ghcr.io/ancientcatz/noitadroid
```

### `ci.yml`

- Linux x86_64 GitHub-hosted runner.
- Sets up uv, Python 3.13, JDK 17, Android SDK 36, NDK 29.0.14206865.
- `tools/android/deps.sh` (gl4es + SDL2), cached.
- `tools/check.sh` (the runtime's host test build, `NOITADROID_TARGET=linux`).
- Builds the lightweight APK: `uv run tools/android/build_runtime.py` (no GOG
  files needed — the APK carries no game code).
- **Asserts the toolchain is absent** from the APK (no `libnd_*`, no
  `toolchain.zip`, no `kit.zip`).
- **Asserts ABI filtering**: only `arm64-v8a` in `lib/`.
- Uploads the public APK artifact.

### `android-build.yml`

- Same setup; builds `runtimeRelease` and (on the dev path) the dev APK structure
  without game data.
- Does **not** run the recompiler (no GOG installer in CI). Instead it validates
  the `--library` code path with a **stub**: `build_game.py --library` is run
  only when a GOG install is present (a repo secret `NOITA_DIR` path or a
  manually-triggered run with a mounted installer); otherwise the workflow
  validates the script's argument parsing and the manifest writer with a tiny
  fake.
- Never uploads game-derived artifacts publicly.

### `container.yml`

- Linux x86_64 runner with Docker BuildKit.
- Multi-stage `Dockerfile` (see below).
- Authenticates to GHCR with `GITHUB_TOKEN` (`packages: write` permission).
- Tags: `latest` (dev branch success), `main` (main branch success),
  `sha-<commit>`, and version tags.
- Builds from `feat/external-game-library` (and `main`); **not** from PRs.
- Uses GitHub Actions build cache (`actions/cache@v4` with `type=gha`).
- Verifies the image can run `uv run tools/discover.py --help` and
  `./gradlew --version` (no GOG data needed).

## GHCR image (`ghcr.io/ancientcatz/noitadroid`)

### Contents (pinned)

Android SDK 36, NDK 29.0.14206865, build-tools 36.0.0, OpenJDK 17, clang+lld
(host, for the Linux dev target), CMake, Ninja, make, Python 3.13 + uv,
innoextract, git, SDL2/gl4es/EGL dev libs, zstd, xz. Plus everything
`build_toolchain.py` and `deps.sh` need.

### Large-dependency packaging (task §18)

Components >500 MB (the NDK; large SDK components) are stored as `.tar.xz`
**inside** the image and extracted by the entrypoint on first run into their
expected dirs, then the archive is deleted. This keeps the published compressed
image small (one copy, compressed) instead of carrying both compressed and
extracted copies.

Entrypoint (`/entrypoint.sh`):
1. For each packaged `.tar.xz` in `/opt/archives/`: if the target dir is not
   already valid, extract into place, verify, delete the archive. If extraction
   fails, exit non-zero with a clear message.
2. Export `ANDROID_HOME`, `ANDROID_NDK_HOME`, `JAVA_HOME`, `PATH`.
3. `exec "$@"` (run the supplied command, e.g. `bash` or the build commands).

A marker file (`<dir>/.installed`) avoids re-extraction on subsequent runs when
the container's writable layer persists (e.g. a long-running dev container).

### Usage

```sh
docker run --rm -v "$PWD:/workspace" -w /workspace \
    ghcr.io/ancientcatz/noitadroid:latest bash
# inside:
innoextract --gog -d .local-deps/noita-gog setup_noita_20250125-1640_(79502).exe
export NOITA_DIR=$PWD/.local-deps/noita-gog
for m in noita msvcp120; do uv run tools/discover.py $m; done
uv run tools/build_all.py
uv run tools/android/build_game.py --library --package
uv run tools/android/build_runtime.py --release
```

Mount the GOG installer from the host (it is proprietary and not in the image).
Outputs (`dist/`, `build/android-runtime/`) are in `/workspace` and visible to
the host.

### Verification (CI)

The `container.yml` job, after publishing, pulls the image and checks:
`adb`/`sdkmanager` absent-not-required; `ndk-build` present; `clang --version`;
`lld --version`; `cmake --version`; `ninja --version`; `python3 --version`;
`uv --version`; `innoextract --version`; `java -version`. Then runs
`uv run tools/discover.py --help` and `./gradlew --version`. Full recompilation
is verified only when a GOG installer is mounted (a separate, manually-triggered
workflow).
