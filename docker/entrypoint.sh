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
# Make the NDK visible to the build scripts the way they expect (.local-deps/ndk symlink or ANDROID_NDK_HOME).
export JAVA_HOME="$(dirname "$(dirname "$(readlink -f "$(command -v javac)")")")"
export PATH="$JAVA_HOME/bin:$ANDROID_SDK_ROOT/cmdline-tools/latest/bin:$ANDROID_SDK_ROOT/platform-tools:$PATH"

# Run the supplied command (default bash, per the Dockerfile CMD).
exec "$@"
