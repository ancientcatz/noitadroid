# syntax=docker/dockerfile:1.6
# Reproducible build image for noitadroid: Linux recompilation (PE -> C -> ARM64) and the Android APK build.
# Carries NO game data. Large components (the NDK) ship as .tar.zst and are extracted by docker/entrypoint.sh
# on first run. gl4es + SDL2 are pre-built (tools/android/deps.sh) and auto-linked into a mounted repo, and
# `noitadroid-build` runs the whole pipeline in one command.
#
# Build: docker build -t ghcr.io/ancientcatz/noitadroid:latest .
# Run:   docker run --rm -v "$PWD:/workspace" -w /workspace ghcr.io/ancientcatz/noitadroid:latest noitadroid-build
ARG NDK_VERSION=29.0.14206865
ARG SDK_PLATFORM=android-36
ARG BUILD_TOOLS=36.0.0

# --- stage 1: the Android SDK + NDK + pre-built gl4es/SDL2 ---
FROM ubuntu:24.04 AS sdk
ARG NDK_VERSION
ARG SDK_PLATFORM
ARG BUILD_TOOLS
ENV DEBIAN_FRONTEND=noninteractive
# deps.sh needs git/cmake/ninja/clang + the GLES/EGL dev libs (for gl4es-linux); the NDK provides ndk-build.
RUN apt-get update && apt-get install -y --no-install-recommends \
        wget unzip ca-certificates xz-utils tar zstd openjdk-17-jre-headless \
        git cmake ninja-build clang \
        libsdl2-dev libgles-dev libegl-dev libgl1-mesa-dev && \
    rm -rf /var/lib/apt/lists/*
WORKDIR /opt
# Android cmdline-tools -> SDK (the zip extracts cmdline-tools/{bin,lib,...}; move the whole tree into
# cmdline-tools/latest, the layout sdkmanager expects).
RUN wget -q https://dl.google.com/android/repository/commandlinetools-linux-11076708_latest.zip -O cmdtools.zip && \
    unzip -q cmdtools.zip -d /opt/android-sdk && \
    mv /opt/android-sdk/cmdline-tools /opt/android-sdk/cmdline-tools-tmp && \
    mkdir -p /opt/android-sdk/cmdline-tools/latest && \
    mv /opt/android-sdk/cmdline-tools-tmp/* /opt/android-sdk/cmdline-tools/latest/ && \
    rmdir /opt/android-sdk/cmdline-tools-tmp && rm cmdtools.zip
ENV ANDROID_SDK_ROOT=/opt/android-sdk
ENV ANDROID_HOME=/opt/android-sdk
ENV PATH="${PATH}:/opt/android-sdk/cmdline-tools/latest/bin:/opt/android-sdk/platform-tools"
RUN yes | sdkmanager --licenses >/dev/null 2>&1 || true && \
    sdkmanager "platform-tools" "platforms;${SDK_PLATFORM}" "build-tools;${BUILD_TOOLS}"
RUN yes | sdkmanager "ndk;${NDK_VERSION}" >/dev/null 2>&1
# Pre-build gl4es + SDL2 (tools/android/deps.sh, copied from the build context) while the NDK is extracted.
# deps.sh cd's to its repo root (dirname/../..), so place it in a minimal tree at /opt/deps-build.
COPY tools/android/deps.sh /opt/deps-build/tools/android/deps.sh
RUN mkdir -p /opt/deps-build/.local-deps && \
    ln -s /opt/android-sdk/ndk/${NDK_VERSION} /opt/deps-build/.local-deps/ndk && \
    cd /opt/deps-build && tools/android/deps.sh
# Repackage the NDK as .tar.zst and remove the extracted copy (one compressed copy in the image).
# zstd is far faster than xz for both compression and the entrypoint's first-run extraction.
RUN NDK_DIR="/opt/android-sdk/ndk/${NDK_VERSION}" && \
    mkdir -p /opt/archives && \
    tar --zstd -cf /opt/archives/ndk.tar.zst \
        -C "$(dirname "$NDK_DIR")" "$(basename "$NDK_DIR")" && \
    rm -rf "$NDK_DIR"

# --- stage 2: the final image ---
FROM ubuntu:24.04 AS runtime
ARG NDK_VERSION
LABEL org.opencontainers.image.title="noitadroid build image" \
      org.opencontainers.image.description="Reproducible environment for Noita recompilation (Linux -> Android ARM64) and the noitadroid APK build." \
      org.opencontainers.image.source="https://github.com/ancientcatz/noitadroid"
ENV DEBIAN_FRONTEND=noninteractive
RUN apt-get update && apt-get install -y --no-install-recommends \
        clang lld cmake ninja-build make git innoextract zstd xz-utils unzip zip ca-certificates curl wget \
        libsdl2-dev libgles-dev libegl-dev libgl1-mesa-dev rsync \
        build-essential \
        openjdk-17-jdk-headless \
        python3 python3-pip python3-venv && \
    rm -rf /var/lib/apt/lists/*
# uv (manages Python 3.13, which the project requires: pyproject requires-python >=3.13)
RUN curl -LsSf https://astral.sh/uv/install.sh | sh && \
    /root/.local/bin/uv python install 3.13
ENV PATH="/root/.local/bin:${PATH}"
# Android SDK from stage 1
COPY --from=sdk /opt/android-sdk /opt/android-sdk
ENV ANDROID_SDK_ROOT=/opt/android-sdk
ENV ANDROID_HOME=/opt/android-sdk
# The NDK lives at its sdkmanager path; the entrypoint extracts ndk.tar.xz here on first run.
ENV ANDROID_NDK_HOME=/opt/android-sdk/ndk/${NDK_VERSION}
ENV PATH="${PATH}:/opt/android-sdk/cmdline-tools/latest/bin:/opt/android-sdk/platform-tools"
# Pre-built gl4es + SDL2 (auto-linked into a mounted repo by the entrypoint).
COPY --from=sdk /opt/deps-build/.local-deps/src /opt/deps/src
COPY --from=sdk /opt/deps-build/.local-deps/build /opt/deps/build
# The NDK as a .tar.zst -- the entrypoint extracts it on first run.
COPY --from=sdk /opt/archives/ndk.tar.zst /opt/archives/ndk.tar.zst
# The single-build convenience script (noitadroid-build) + the entrypoint.
COPY docker/build.sh /usr/local/bin/noitadroid-build
COPY docker/entrypoint.sh /entrypoint.sh
RUN chmod +x /usr/local/bin/noitadroid-build /entrypoint.sh
ENTRYPOINT ["/entrypoint.sh"]
CMD ["bash"]
