#!/usr/bin/env bash
# GHCR image entrypoint: extracts large packaged dependencies (.tar.xz) on first run, configures the
# Android SDK/NDK + Java environment, then runs the supplied command.
#
# A component is extracted only when its target dir is not already valid (a .installed marker), so a
# long-running container doesn't re-extract. The archive is deleted after a successful extraction.
set -euo pipefail

NDK_VERSION="${NDK_VERSION:-29.0.14206865}"
NDK_HOME="${ANDROID_NDK_HOME:-/opt/android-sdk/ndk/${NDK_VERSION}}"
NDK_ARCHIVE="/opt/archives/ndk.tar.xz"

extract_if_needed() {
    local archive="$1" dest="$2" marker="$2/.installed"
    if [ -f "$marker" ] && [ -d "$dest" ]; then
        return 0  # already extracted in a persistent container layer
    fi
    if [ ! -f "$archive" ]; then
        echo "[entrypoint] missing $archive" >&2
        return 0  # nothing to extract (e.g. a custom image without it)
    fi
    echo "[entrypoint] extracting $(basename "$archive") -> $dest" >&2
    mkdir -p "$(dirname "$dest")"
    tar -xJf "$archive" -C "$(dirname "$dest")"
    if [ ! -d "$dest" ]; then
        echo "[entrypoint] ERROR: extraction did not produce $dest" >&2
        exit 1
    fi
    touch "$marker"
    rm -f "$archive"
    echo "[entrypoint] extracted and removed the archive" >&2
}

extract_if_needed "$NDK_ARCHIVE" "$NDK_HOME"

export ANDROID_NDK_HOME="$NDK_HOME"
export JAVA_HOME="$(dirname "$(dirname "$(readlink -f "$(command -v javac)")")")"
export PATH="$JAVA_HOME/bin:$ANDROID_SDK_ROOT/cmdline-tools/latest/bin:$ANDROID_SDK_ROOT/platform-tools:$PATH"

# If we are in a noitadroid repo (tools/android/deps.sh present), link the image's pre-built gl4es + SDL2
# and the NDK into its .local-deps, and write android/local.properties -- so `uv run tools/build_all.py`
# works without a manual tools/android/deps.sh. Only links what isn't already there: a user who ran deps.sh
# (or staged their own gl4es/SDL2) keeps theirs.
link_repo_deps() {
    [ -f "tools/android/deps.sh" ] || return 0
    mkdir -p .local-deps
    [ -e .local-deps/ndk ] || ln -s "$NDK_HOME" .local-deps/ndk
    if [ ! -e .local-deps/src/gl4es ] && [ -d /opt/deps/src/gl4es ]; then
        [ -e .local-deps/src ] || ln -s /opt/deps/src .local-deps/src
    fi
    if [ ! -e .local-deps/build/SDL2 ] && [ -d /opt/deps/build/SDL2 ]; then
        [ -e .local-deps/build ] || ln -s /opt/deps/build .local-deps/build
    fi
    if [ ! -f android/local.properties ]; then
        mkdir -p android
        echo "sdk.dir=$ANDROID_SDK_ROOT" > android/local.properties
    fi
    echo "[entrypoint] linked gl4es/SDL2/NDK into $(pwd)/.local-deps (tools/android/deps.sh present)" >&2
}
link_repo_deps

# Run the supplied command (default bash, per the Dockerfile CMD).
exec "$@"
