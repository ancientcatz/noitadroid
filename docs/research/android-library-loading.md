# Android native library loading (the key finding)

This is the most important research file for the external-library effort. It
answers the task's explicit question: *"Do not assume that a generated .so can
simply be loaded using dlopen() or System.load()."* — and confirms that, for
this codebase, **it can**, because the app already does exactly that for the
device-built game code.

## How the game code is loaded today

`NoitaActivity` extends SDL2's `SDLActivity`. SDL2's Java side, on
`nativeInit`, loads the "main" library and dlsym's `SDL_main` from it. noitadroid
overrides three SDL2 hooks to choose **which** library that is:

### `NoitaActivity.getLibraries()` (the `System.loadLibrary` list)

```java
protected String[] getLibraries() {
    List<String> libs = new ArrayList<>(Collections.singletonList("SDL2"));
    if (new File(nativeLibraryDir, "libfmodstudio.so").exists()) {
        libs.add("fmod"); libs.add("fmodstudio");
    }
    if (!localGame(this).exists()) libs.add("main");   // <-- the APK's libmain.so
    return libs.toArray(new String[0]);
}
```
- `SDL2` is always loaded (the bridge + GLES context).
- FMOD libs are loaded from the APK's native lib dir when present (so
  `libfmod.so`'s `JNI_OnLoad` captures the Java VM).
- **`main` is added ONLY when there is no local (device-built) game lib.** When
  a local game lib exists, the APK's `libmain.so` is deliberately NOT loaded —
  the local one is loaded separately instead (below).

### `NoitaActivity.loadLibraries()` (after SDL's own loading)

```java
public void loadLibraries() {
    super.loadLibraries();                          // loads SDL2, fmod, [main]
    if (importedFmod() != null) {                   // FMOD imported via SAF
        File fmod = FmodImport.dir(this);
        System.load(new File(fmod, "libfmod.so").getPath());
        System.load(new File(fmod, "libfmodstudio.so").getPath());
    }
    File local = localGame(this);
    if (local.exists()) {
        local.setReadOnly();                        // Android 14: no code from writable files
        System.load(local.getPath());               // <-- the device-built game code
    }
}
```

### `NoitaActivity.getMainSharedObject()` (where SDL finds `SDL_main`)

```java
protected String getMainSharedObject() {
    File local = localGame(this);
    return local.exists() ? local.getPath() : super.getMainSharedObject();
}
```

### `localGame(this)` = `NativeBuild.gameLib(c)` = `getFilesDir()/game/libmain.so`

```java
static File gameLib(Context c) { return new File(c.getFilesDir(), "game/libmain.so"); }
static File gameInfo(Context c){ return new File(c.getFilesDir(), "game/libmain.json"); }
```
`libmain.json` holds `{"abi": <NATIVE_ABI>, "noita.exe": "<sha256>"}`;
`NativeBuild.need()` returns `MISSING`/`OLD`/`OTHER_GAME`/`NONE`.

## What this means for the external-library feature

The architecture **already supports loading the game code from app-private
storage via `System.load(absolutePath)`**, with SDL finding `SDL_main` in that
loaded library. The on-device build produces exactly this:
`files/game/libmain.so`. The only thing the external-library path adds is a
**different producer** of that file (a Linux build + SAF import) and
**versioned installations** instead of a single file.

### Android linker constraints (verified from the code)

1. **`System.load(absolutePath)` works for a `.so` in app-private storage.**
   `getFilesDir()` is the app's private dir; no broad permission needed. The
   existing code loads `files/game/libmain.so` and `files/fmod/libfmod.so` this
   way. Confirmed working in the shipped app.
2. **Dependencies must already be loaded.** `libmain.so` `NEEDED libSDL2.so`
   (and `libc++_shared.so`, optionally `libfmod.so`/`libfmodstudio.so`).
   `getLibraries()` loads `SDL2` (and FMOD) first via `System.loadLibrary`, so
   by the time `System.load(localGame)` runs, the NEEDED entries resolve against
   already-loaded libraries. **The lightweight APK must therefore ship
   `libSDL2.so` and `libc++_shared.so` in its jniLibs** (it does — see
   `android-build-configuration.md`).
3. **Android 14 refuses to load code from a writable file.** The existing code
   calls `local.setReadOnly()` before `System.load`. The import path must do the
   same.
4. **`System.load` requires an absolute path** to a file in a directory the
   linker accepts. App-private storage (`getFilesDir()`) is fine. Shared storage
   (`/sdcard/...`) is **not** reliably loadable (exec permission, scoped storage,
   and the linker's `LD_LIBRARY_PATH` restrictions) — which is why the task says
   *"avoid loading libraries directly from arbitrary shared-storage paths"*.
   The import path copies into `getFilesDir()`.
5. **`JNI_OnLoad` of loaded libraries runs.** This is why FMOD's `libfmod.so`
   must be loaded before the game lib when FMOD is present (it is —
   `getLibraries()`/`loadLibraries()` order it).

### The minimal change to support an imported library

Replace the single `NativeBuild.gameLib(c)` resolution with a
**`GameInstall.activeLib(c)`** that returns, in priority order:

1. the **active imported installation** (`files/Game/<version>/libnoita.so`),
   if one is selected and exists;
2. else the **device-built** `files/game/libmain.so`, if it exists
   (developerRelease variant);
3. else a non-existent `File` (so `getLibraries()` adds `main` and SDL loads the
   APK's baked-in `libmain.so` — developerRelease with game in the APK).

`NoitaActivity.localGame()` then calls `GameInstall.activeLib(c)`. All three
existing modes (APK-baked, device-built, imported) coexist through the same
`System.load` + `getMainSharedObject` path. **No change to SDL2's loading or to
the native runtime is required for the imported library to load.**

## FMOD interaction with loading

`runtime/fmod.c`: when `MINA4MAC_AUDIO` is unset, it dlopens the native
`libfmod.so`/`libfmodstudio.so` from `$MINA4MAC_FMOD`; if that fails, it falls
back to the **silent stub** (`fmod_stub.c`). So the game runs without FMOD.
`MINA4MAC_FMOD` is set (in `NoitaActivity.getArguments()`) to either the APK's
native lib dir (FMOD in the APK) or `FmodImport.dir()` (imported FMOD). The
imported FMOD libs are `System.load`ed in `loadLibraries()` *before* the game
lib so their `JNI_OnLoad` runs and `AppFactory` has already injected their dex
into the class loader.

For the lightweight variant, FMOD import (which dexes `fmod.jar` with D8) needs
D8. The full toolchain's `d8.jar` is excluded, so the lightweight variant bundles
a **small standalone `d8.jar`** asset to preserve FMOD import. See
`fmod-integration.md`.
