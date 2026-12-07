#!/usr/bin/env bash
# noitadroid-build: one command to recompile Noita (GOG 20250125-1640) into a standalone Android ARM64
# game package, and optionally the lightweight runtime APK. Run inside ghcr.io/ancientcatz/noitadroid
# (or on a Linux host with the deps installed), with the repo mounted/checked out.
#
#   noitadroid-build                                       # auto-find installer, no FMOD, package only
#   noitadroid-build --installer setup_noita_20250125-1640_(79502).exe
#   noitadroid-build --fmod fmodstudioapi20123android.tar.gz   # stage FMOD (sound) and link it in
#   noitadroid-build --apk                                 # also build the lightweight runtime APK
#   noitadroid-build --lto off --jobs 8
#
# Idempotent: discovery and the recompiled C are reused; re-running after a small change re-links quickly.
set -euo pipefail

show_help() {
    sed -n '2,12p' "$0" | sed 's/^# \?//'
    exit 0
}

# --- parse args first, so --help works anywhere ---
INSTALLER=""; FMOD=""; APK=0; LTO=thin; JOBS=0
while [ $# -gt 0 ]; do
    case "$1" in
        --installer) INSTALLER="$2"; shift 2 ;;
        --fmod) FMOD="$2"; shift 2 ;;
        --apk) APK=1; shift ;;
        --lto) LTO="$2"; shift 2 ;;
        --jobs) JOBS="$2"; shift 2 ;;
        -h|--help) show_help ;;
        *) echo "unknown arg: $1 (try --help)" >&2; exit 1 ;;
    esac
done

# --- find the repo root ---
root=""
for d in "$PWD" "/workspace" "$(dirname "$(readlink -f "$0")")/.."; do
    [ -f "$d/tools/build_all.py" ] && { root="$(cd "$d" && pwd)"; break; }
done
[ -n "$root" ] || { echo "no noitadroid repo found (run from the repo, or mount it at /workspace)" >&2; exit 1; }
cd "$root"
echo "[noitadroid-build] repo: $root"

# --- NOITA_DIR: env, an existing unpack, or unpack the installer ---
if [ -z "${NOITA_DIR:-}" ] && [ -f .local-deps/noita-gog/noita.exe ]; then
    export NOITA_DIR="$PWD/.local-deps/noita-gog"
fi
if [ -z "${NOITA_DIR:-}" ]; then
    if [ -z "$INSTALLER" ]; then
        INSTALLER=$(ls -t setup_noita_20250125-1640*.exe \
                    "$PWD"/setup_noita_20250125-1640*.exe \
                    "$HOME"/Downloads/setup_noita_20250125-1640*.exe 2>/dev/null | head -1) || true
    fi
    if [ -z "$INSTALLER" ]; then
        echo "no GOG installer found. Pass --installer <setup_noita_20250125-1640_(79502).exe> or set NOITA_DIR." >&2
        exit 1
    fi
    case "$INSTALLER" in /*) ;; *) INSTALLER="$PWD/$INSTALLER" ;; esac
    echo "[noitadroid-build] unpacking GOG installer: $INSTALLER"
    innoextract --gog -d .local-deps/noita-gog "$INSTALLER"
    export NOITA_DIR="$PWD/.local-deps/noita-gog"
fi
[ -f "$NOITA_DIR/noita.exe" ] || { echo "no noita.exe in NOITA_DIR=$NOITA_DIR" >&2; exit 1; }
echo "[noitadroid-build] NOITA_DIR=$NOITA_DIR"

# --- FMOD (optional) ---
FMOD_FLAG="--no-fmod"
if [ -n "$FMOD" ]; then
    case "$FMOD" in /*) ;; *) FMOD="$PWD/$FMOD" ;; esac
    echo "[noitadroid-build] staging FMOD: $FMOD"
    tools/android/setup_fmod.sh "$FMOD"
    FMOD_FLAG=""   # don't pass --no-fmod: link FMOD into the game code
fi

JOBS_FLAG=""; [ "$JOBS" -gt 0 ] && JOBS_FLAG="--jobs $JOBS"

echo "== discovery (PE analysis; once per module) =="
for m in noita msvcp120; do uv run tools/discover.py "$m"; done

echo "== build_all (PE -> C, host recompilation) =="
uv run tools/build_all.py --lto "$LTO"

echo "== build_game --library (standalone Android ARM64 package) =="
uv run tools/android/build_game.py --library --package --checksum $FMOD_FLAG --lto "$LTO" $JOBS_FLAG

echo
echo "done. Package:"
echo "  dist/noita-android-arm64/libnoita.so"
echo "  dist/noita-android-arm64/manifest.json"
echo "  dist/noita-android-arm64.zip   (import this into the app on the device)"
echo "  dist/noita-android-arm64.tar.zst   (host distribution)"
if [ "$APK" -eq 1 ]; then
    echo
    echo "== build_runtime (lightweight runtime APK) =="
    uv run tools/android/build_runtime.py --release
    echo "APK: build/android-runtime/noitadroid-*.apk"
fi
