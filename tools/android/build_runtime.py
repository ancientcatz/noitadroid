"""Builds the lightweight APK: build/android-runtime/noitadroid[-<version>].apk. It carries the Android
runtime (SDL2, the app, gl4es and LuaJIT are statically linked into the imported libnoita.so) and the game-
package import, but NO on-device compiler toolchain: no LLVM, no Python, no innoextract, no capstone, no
pefile, no kit.zip. The game's code is imported separately (tools/android/build_game.py --library) and FMOD
is imported separately (FmodImport, dexed with the small bundled d8.jar).

Staged in build/android-runtime (android/app's Gradle build with -Pnoitadroid.runtime):
  jniLibs/arm64-v8a/libSDL2.so, libc++_shared.so   the runtime's native deps (libnoita.so is imported)
  assets/d8.jar                                     D8, for FMOD import (the only toolchain-derived asset)
  assets/noitadroid.properties                      native=imported, native.abi, the game build's facts

  uv run tools/android/build_runtime.py [--no-apk] [--release]
"""
import argparse
import hashlib
import os
import shutil
import subprocess
import sys
from pathlib import Path

os.environ["NOITADROID_TARGET"] = "android"  # before the build modules read it
sys.path.insert(0, str(Path(__file__).resolve().parent.parent))
sys.path.insert(0, str(Path(__file__).resolve().parent))
import target  # noqa: E402
import device_build  # noqa: E402  -- EXPECTED, NATIVE_ABI

ROOT = target.ROOT
OUT = ROOT / "build/android-runtime"
JNI = OUT / "jniLibs/arm64-v8a"
ASSETS = OUT / "assets"
SDL2 = target.DEPS / "build/SDL2/libSDL2.so"
LIBCXX = target.NDK / "toolchains/llvm/prebuilt/linux-x86_64/sysroot/usr/lib/aarch64-linux-android/libc++_shared.so"
D8_JAR = target.DEPS / "toolchain/assets/toolchain/d8.jar"  # build_toolchain.ASSETS = OUT/"assets/toolchain"
DATA_WAK_SIZE = 42467033  # GOG 20250125-1640's data/data.wak (mirrors build_app.py)


def stage_d8():
    """assets/d8.jar: from the toolchain if present, else built with build_toolchain's d8 step (needs only the
    SDK build-tools + java, not the full LLVM build)."""
    if D8_JAR.is_file():
        return D8_JAR
    import build_toolchain  # noqa: E402
    build_toolchain.step_d8()
    if D8_JAR.is_file():
        return D8_JAR
    sys.exit(f"no d8.jar: run 'uv run tools/android/build_toolchain.py d8' first (needs the SDK build-tools)")


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--no-apk", action="store_true", help="stage build/android-runtime only")
    ap.add_argument("--release", action="store_true",
                    help="a clean release build, signed with .local-deps/keys/release.properties' key when there is one")
    args = ap.parse_args()
    if not SDL2.is_file():
        sys.exit(f"{SDL2} is missing: run tools/android/deps.sh")
    if not LIBCXX.is_file():
        sys.exit(f"{LIBCXX} is missing: set ANDROID_NDK_HOME / .local-deps/ndk")
    for d in (JNI, ASSETS):
        shutil.rmtree(d, ignore_errors=True)
        d.mkdir(parents=True)

    shutil.copy2(SDL2, JNI / "libSDL2.so")
    shutil.copy2(LIBCXX, JNI / "libc++_shared.so")  # libSDL2.so and the imported libnoita.so may need it
    d8 = stage_d8()
    shutil.copy2(d8, ASSETS / "d8.jar")

    # noitadroid.properties: native=imported, the app<->libnoita.so interface version, and the GOG build's facts
    # (the same expected hashes and data.wak size the on-device build checks against, so GameCheck works).
    props = {f"{name}.sha256": want for name, want in device_build.EXPECTED.items()}
    props.update({"data.wak.size": DATA_WAK_SIZE, "native": "imported", "native.abi": device_build.NATIVE_ABI})
    (ASSETS / "noitadroid.properties").write_text("".join(f"{k}={v}\n" for k, v in props.items()))

    size = lambda p: f"{p.stat().st_size / 1e6:.1f} MB"  # noqa: E731
    print(f"jniLibs: {', '.join(sorted(p.name for p in JNI.iterdir()))}; "
          f"assets/d8.jar {size(ASSETS / 'd8.jar')}; native=imported, native.abi={device_build.NATIVE_ABI}")
    if args.no_apk:
        return
    kind = "release" if args.release else "debug"
    subprocess.run(["./gradlew", "-q", "-Pnoitadroid.runtime", "clean" if args.release else "help",
                    f"assemble{kind.capitalize()}"], cwd=ROOT / "android", check=True)
    import re
    version = re.search(r'versionName = "([^"]+)"', (ROOT / "android/app/build.gradle.kts").read_text()).group(1)
    apk = OUT / (f"noitadroid-{version}.apk" if args.release else "noitadroid.apk")
    shutil.copy2(ROOT / f"android/app/build/outputs/apk/{kind}/app-{kind}.apk", apk)
    print(f"{apk.relative_to(ROOT)}: {size(apk)}, sha256 {hashlib.sha256(apk.read_bytes()).hexdigest()}")


if __name__ == "__main__":
    main()
