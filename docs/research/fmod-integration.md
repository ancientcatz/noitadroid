# FMOD integration

FMOD is the game's audio engine (FMOD Studio 2.01). It is **optional** at every
stage: recompilation, the lightweight APK, and runtime.

## How the runtime handles FMOD

`runtime/fmod.c` bridges the game's 42 `fmodstudio.dll`/`fmod.dll` imports to a
**backend table** selected by `MINA4MAC_AUDIO`:

- `MINA4MAC_AUDIO=fmod`: dlopen the native `libfmod.so`/`libfmodstudio.so` from
  `$MINA4MAC_FMOD` (or `<launcher dir>/fmod_api/lib`). **Exits if they fail to
  load.**
- `MINA4MAC_AUDIO=stub`: the silent backend (`fmod_stub.c`).
- **unset (the default): the native dylibs if they load, otherwise the stub.**

So with `MINA4MAC_AUDIO` unset (the app's case), **the game runs silent when
FMOD is absent, with no crash.** `build_game.py:stage()` confirms: *"no FMOD in
.local-deps/fmod: the game runs silent (runtime/fmod_stub.c)"*. The stub reports
version `2.01.05` (the game rejects older), returns empty banks, and every call
succeeds with no audio.

`MINA4MAC_FMOD` is set in `NoitaActivity.getArguments()` to the APK's native
library directory (when FMOD is in the APK) or `FmodImport.dir()` (when
imported). `fmod.c` dlopens `libfmod.so`/`libfmodstudio.so` from there.

## FMOD import (`FmodImport.java`)

The user downloads "FMOD Engine 2.01.x for Android"
(`fmodstudioapi20123android.tar.gz`) themselves (FMOD's license forbids
redistribution). The import:

1. Reads the gzip tar (a plain ustar reader; `untar()`).
2. Extracts `api/core/lib/arm64-v8a/libfmod.so`,
   `api/studio/lib/arm64-v8a/libfmodstudio.so`, `api/core/lib/fmod.jar`,
   `api/core/inc/fmod_common.h`, `doc/LICENSE.TXT` into `files/fmod.tmp`.
3. Parses `FMOD_VERSION` from `fmod_common.h`; refuses anything not `2.01`.
4. **Dexes `fmod.jar` → `fmod-dex.jar` with D8** (loaded from the toolchain's
   `assets/toolchain.zip`, extracted to `files/toolchain/d8.jar`).
5. Atomically renames `files/fmod.tmp` → `files/fmod`.

`AppFactory` (the `AppComponentFactory`) then injects `files/fmod/fmod-dex.jar`
into the app's class loader (`PathClassLoader`) from the next process start, so
`libfmod.so`'s `JNI_OnLoad` can find `org.fmod.*`. `NoitaActivity.onCreate`
reflectively calls `org.fmod.FMOD.init(Context)`. `NoitaActivity.loadLibraries`
`System.load`s the imported `libfmod.so`/`libfmodstudio.so` before the game lib.

## Why D8 matters for the lightweight variant

The FMOD import's step 4 needs D8. In the existing app, D8 comes from the full
toolchain (`assets/toolchain.zip`). The lightweight variant **excludes the full
toolchain**, so to preserve FMOD import it bundles a **small standalone
`d8.jar`** as a separate asset (`assets/d8.jar`), produced by the same
`build_toolchain.py:step_d8()` logic but packaged independently. This is ~the
only toolchain-derived asset the lightweight variant keeps, because FMOD import
depends on it.

`FmodImport.d8()` is updated to look for `d8.jar` first in `files/toolchain/`
(when the full toolchain was extracted, public/developer variant) and then in
the APK's `assets/d8.jar` (lightweight variant), extracting the latter to
`files/d8/d8.jar` on first use.

## Compatibility checks preserved

- Version check: FMOD must be `2.01.x` (major.minor `0x201`). Refused otherwise.
- `GameCheck.sound` state: `OK` when FMOD libs are in the APK or imported;
  `INFO` when the app can import FMOD but hasn't yet; the launcher stays up once
  for it unless the user chose silent.
- `GameCheck.canAddSound()`: true only for the on-device-build variant with no
  FMOD yet. For the lightweight variant, FMOD import is offered the same way
  (via `pickFile` → `FmodImport.isArchive`).

## Status

- **IMPLEMENTED**: the existing FMOD path is preserved unchanged for the
  public/developer variants. The lightweight variant bundles `d8.jar` to keep
  FMOD import working.
- **HARDWARE-PENDING**: FMOD import + audio on a physical device is not tested
  in this environment (no device). The silent path (stub) is the default and is
  guaranteed safe by the runtime's fallback.
