# Storage layout

Where the game's code, data, saves, FMOD, and logs live today, and how the
external-library effort changes it.

## Today (branch `android`)

All user data is in **shared storage** `/sdcard/noitadroid/` (=
`Environment.getExternalStorageDirectory()/noitadroid`), which requires
`MANAGE_EXTERNAL_STORAGE` ("All files access"):

```
/sdcard/noitadroid/                       <home>  (GameCheck.home())
├── Noita/                                NOITA_DIR (GameCheck.gameDir(): <home>/Noita)
│   ├── noita.exe                         sentinel + game data reference
│   ├── msvcp120.dll
│   ├── data/data.wak                     ~42 MB packed game data
│   ├── data/ ... locales, etc.
│   └── ...
├── save/                                 MINA4MAC_DATA
│   └── AppData/LocalLow/Nolla_Games_Noita/
│       ├── save00/                       the save
│       └── save_shared/config.xml        fullscreen/display config
├── noitadroid.log                        the game's log (also logcat -s noitadroid)
├── build.log                             the last on-device build's log
├── pgo/                                  PGO profraw (tools/android/pgo_train.sh)
└── debug_input                           optional gamepad debug
```

App-private storage (no permission needed):
```
<app>/files/game/libmain.so               device-built game CODE (NativeBuild.gameLib)
<app>/files/game/libmain.json             {abi, noita.exe sha256}
<app>/files/toolchain/                    extracted assets/toolchain.zip
<app>/files/build/                        extracted assets/kit.zip + build work
<app>/files/fmod/{libfmod.so,libfmodstudio.so,fmod-dex.jar,version}   imported FMOD
<app>/files/fmod.tmp/                     FMOD import staging
```

## With the external-library effort

### Imported game CODE (new)

Versioned installations in app-private storage (no permission needed), per the
task's §5 layout:

```
<app>/files/Game/
├── <version>/                            e.g. 20250125-1640
│   ├── manifest.json                     versioned manifest (see library-format.md)
│   └── libnoita.so                       the recompiled ARM64 game code
└── ...
```
An **active installation** reference is kept in `SharedPreferences("game")`
key `active_install` (a version string, or `"device"` for the device-built
code, or absent for "use the APK's libmain.so"). `GameInstall.activeLib(c)`
resolves this. **No symlinks** — the active reference is a string, and the lib
is `System.load`ed by absolute path.

### Game DATA

The recompiled `libnoita.so` is the game's **code**. The game **data**
(`noita.exe` sentinel, `data.wak`, locales) must still be present on the device
for `runtime/android_main.c`'s `access(NOITA_DIR/noita.exe, R_OK)` check and for
the game to load its assets.

For the **initial** lightweight flow (P0), game data stays in
`/sdcard/noitadroid/Noita` as today (the user copies the GOG Noita folder
there), so `MANAGE_EXTERNAL_STORAGE` is still required. This keeps the change
minimal and reuses the existing `GameCheck` data/version checks.

For the **permission-reduced** flow (P1, via `DocumentsProvider`), game data can
move into app-managed storage exposed by the provider, and `NOITA_DIR`/
`MINA4MAC_DATA` point there — removing the `MANAGE_EXTERNAL_STORAGE`
requirement. This is a larger change (the runtime reads paths from env, so it
works from any dir) and is documented as a follow-up; it is not required for the
primary "play without recompiling on the phone" objective.

### Saves, logs, FMOD

Unchanged: saves in `MINA4MAC_DATA` (`<home>/save`), log in `<home>/noitadroid.log`,
imported FMOD in `files/fmod/`. The `DocumentsProvider` (§7) exposes the whole
user-data tree so a file manager can reach saves/logs without `adb`.

## Why the package carries only the code

The standalone package (`libnoita.so + manifest.json`) is **only the recompiled
code**. The game data is proprietary (from the GOG installer), large (~1.5 GB
unpacked, ~42 MB `data.wak` alone), and the task forbids committing or
redistributing it. The data path is separate and unchanged.

If the existing architecture ever requires additional generated runtime files in
the package, they are listed in the manifest's `extras` and copied alongside
`libnoita.so`. Today the architecture requires only the single `.so`
(LuaJIT and gl4es are statically linked into it; SDL2 and `libc++_shared.so` ship
in the APK).
