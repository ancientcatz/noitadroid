# Runtime design (external library)

How the Android app loads an externally-imported game library, reusing the
existing loading mechanism.

## Components added

### `GameInstall.java` — versioned installations + active selection

```
files/Game/<version>/libnoita.so     imported installations
files/Game/<version>/manifest.json
files/game/libmain.so                device-built code (existing, developerRelease)
SharedPreferences("game"):
   active_install = <version> | "device" | (absent)
```

`GameInstall`:
- `dir(c)` = `files/Game`.
- `lib(c, version)` / `manifest(c, version)` / `install(c, version)`.
- `list(c)` = installed version strings (from `files/Game/*/manifest.json`).
- `active(c)` = the pref value (`"device"`, a version, or `null`).
- `setActive(c, version)` / `clearActive(c)`.
- `activeLib(c)` = the `File` to load:
  1. if `active == "device"` → `NativeBuild.gameLib(c)` (device-built).
  2. else if `active` is a version and `lib(c, active)` exists → that.
  3. else if `NativeBuild.gameLib(c)` exists → that (fallback to device-built).
  4. else a non-existent `File` (so SDL loads the APK's `libmain.so` — dev).
- `activeInfo(c)` = the manifest json (for the setup screen).

### `GameImport.java` — SAF package import

Mirrors `FmodImport`'s atomic-staging pattern:
1. `importFrom(c, InputStream)` reads the package (tar.zst via zstd-jni or a
   pre-zstd zip; for the initial implementation the package is a **zip** to avoid
   a new native dependency, with tar.zst as a documented option — see decisions).
2. Reads `manifest.json` from the stream, runs all compatibility checks
   (`library-format.md`).
3. Extracts `libnoita.so` (and `extras`) to `files/Game/<version>.tmp/` with
   streaming I/O (never loads the whole `.so` into memory).
4. Verifies the ELF header of the extracted `.so`.
5. `setReadOnly()` on the `.so` (Android 14).
6. Atomically renames `files/Game/<version>.tmp` → `files/Game/<version>/`
   (renaming over an existing one deletes it first).
7. Sets it active.
8. On any failure, deletes the staging dir and leaves existing installs intact.

### Wiring into existing classes

- **`NoitaActivity.localGame(c)`** → `GameInstall.activeLib(c)` (was
  `NativeBuild.gameLib(c)`). `getLibraries()`, `loadLibraries()`, and
  `getMainSharedObject()` are unchanged — they already key off `localGame()`.
- **`GameCheck`**: add `native=imported` recognition. `NativeBuild.onDevice(p)`
  stays `"device"`; a new `NativeBuild.imported(p)` returns
  `"imported".equals(p.get("native"))`. In the imported mode, `nativeCode` state
  is `OK` when `GameInstall.activeLib(c)` exists, else `MISSING` (with an
  "Import game package" action). The `access`/`files`/`version` checks remain
  (game data still needed).
- **`SetupActivity`**: in imported mode, the native-code row offers
  "Import package" (`pickFile` → if the name ends in `.zip`/`.tar.zst` and is
  not an FMOD archive, route to `GameImport`). A long-press / second row lists
  installed versions and lets the user switch the active one.

## Loading sequence at `NoitaActivity` start (imported mode)

1. `AppFactory.instantiateClassLoader` — injects FMOD dex if present (unchanged).
2. `NoitaActivity.onCreate` — reflectively `FMOD.init` if `org.fmod.FMOD` is in
   the class loader (unchanged).
3. SDL's `SDLActivity` startup calls `getLibraries()` → `["SDL2", ("fmod",
   "fmodstudio")]` (no `"main"`, because `localGame()` exists). `super.loadLibraries`
   `System.loadLibrary`s them.
4. `NoitaActivity.loadLibraries()` — `super.loadLibraries()`; if imported FMOD,
   `System.load` its two `.so`s; then `System.load(activeLib().getPath())` —
   the imported `libnoita.so`. Its NEEDED `libSDL2.so` (and `libc++_shared.so`,
   loaded as a transitive dep of SDL2) resolve.
5. SDL's native thread calls `getMainSharedObject()` → `activeLib().getPath()`,
   dlsym's `SDL_main`, and runs it.
6. `SDL_main` (`runtime/android_main.c`) reads `--home/--game/--fmod-dir`,
   checks `NOITA_DIR/noita.exe`, sets up logging, calls `noitadroid_main`.

No native runtime change is required for the imported library to load and run.

## What can fail (and how it's handled)

- **Wrong arch / corrupted `.so`**: caught by the ELF header check at import,
  or `UnsatisfiedLinkError` at `System.load` → reported in the setup screen.
- **Missing `libSDL2.so` in the APK**: cannot happen in the lightweight variant
  (it ships it); CI verifies.
- **`minimum_api` > device API**: rejected at import with a clear message.
- **`native_abi` mismatch**: rejected at import; the user re-imports a package
  built for the current app version.
- **Import interrupted**: the staging dir (`.tmp`) is cleaned on next import;
  the existing active installation is untouched.
