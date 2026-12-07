# Library format (standalone game package)

The distributable artifact produced by `tools/android/build_game.py --library`
on Linux, imported by the Android app.

## Package layout

```
noita-android-arm64/
├── manifest.json
└── libnoita.so
```

Optionally packed as `noita-android-arm64.tar.zst` for distribution, with an
optional `noita-android-arm64.sha256` sidecar (convenience only; **not required**
for installation — the manifest + ELF compatibility checks are authoritative).

`libnoita.so` is byte-identical to the `libmain.so` that `build_game.py:link()`
produces (same objects, same version script exporting `SDL_main` +
`Java_io_github_zhouwuqi_noitadroid_*`, same NEEDED `libSDL2.so` [+ `libc++_shared.so`,
+ `libfmod.so`/`libfmodstudio.so` when FMOD was staged]). The name `libnoita.so`
is the **distribution** name; on install it is placed at
`files/Game/<version>/libnoita.so` and loaded by `System.load(absolutePath)`.

## Manifest schema (versioned)

```json
{
  "format_version": 1,
  "game": "Noita",
  "game_version": "20250125-1640",
  "architecture": "arm64-v8a",
  "platform": "android",
  "minimum_api": 29,
  "library": "libnoita.so",
  "native_abi": 4,
  "source": {
    "noita.exe": "f0f5ffd1c64558663ac7cffaf689f4899732a56494c3530b806bf3357d094363",
    "msvcp120.dll": "87c42ca155473e4e71857d03497c8cbc28fa8ff7f2c8d72e8a1f39b71078f608"
  },
  "fmod": null,
  "extras": []
}
```

| Field | Meaning |
|---|---|
| `format_version` | manifest schema version (bump on incompatible changes). |
| `game` | `"Noita"`. |
| `game_version` | the GOG build string, e.g. `"20250125-1640"`. |
| `architecture` | `"arm64-v8a"` (the only target). |
| `platform` | `"android"`. |
| `minimum_api` | the Android API the `.so` was compiled against (`target.ANDROID_API` = 29). A device below this is rejected. |
| `library` | the main native library filename inside the package. |
| `native_abi` | the app↔libmain.so native interface version (`device_build.NATIVE_ABI` = 4). Mismatch ⇒ the app asks for a rebuild/re-import. |
| `source.noita.exe`, `source.msvcp120.dll` | sha256 of the PE files this code was recompiled from (matches `device_build.EXPECTED` for the supported build). Lets the app warn if the on-device game data is a different build. |
| `fmod` | FMOD version string when FMOD was staged into the `.so`'s link, else `null`. (FMOD is still loaded at runtime from the APK/import, so this is informational.) |
| `extras` | additional generated runtime files the package carries (filenames); empty today. |

`format_version=1` is the initial schema. The app rejects `format_version` it
does not understand.

## Compatibility checks on import (`GameImport`)

When the user picks a package via SAF, the app validates **before** extracting:

1. The package is a readable tar.zst (or a zip) containing `manifest.json` +
   `library`.
2. `manifest.format_version` is supported (currently 1).
3. `manifest.platform == "android"` and `manifest.architecture == "arm64-v8a"`.
4. `manifest.minimum_api <= Build.VERSION.SDK_INT`.
5. `manifest.native_abi == NativeBuild.NATIVE_ABI` (else "this package was built
   for an older/newer app interface").
6. `manifest.game_version == GameCheck.GOG_BUILD` (else "this package is for a
   different Noita build").
7. The `.so` is a valid ELF for `EM_AARCH64` (a quick `Elf64_Ehdr` check:
   magic `\x7fELF`, `EI_CLASS=2` (64-bit), `e_machine=183`). This catches a
   corrupted or wrong-arch file before `System.load`.

Only after all checks pass does the app extract to a **staging dir**
(`files/Game/<version>.tmp/`), then atomically rename to
`files/Game/<version>/`, then set it active. A failed import leaves existing
installations untouched.

## Why no mandatory checksum

The task specifies checksums are optional. The manifest + ELF checks above are
the real compatibility gate (a bit-flipped `.so` would fail `System.load` with a
clear `UnsatisfiedLinkError` anyway). A `.sha256` sidecar may be generated for
convenience, but a mismatch is a **warning**, not an installation block.

## Multiple installations

`files/Game/<version>/` supports several versions side by side. The active one
is a string preference. Switching is instantaneous (no reinstall): it only
changes which `libnoita.so` path `GameInstall.activeLib(c)` returns; the next
`NoitaActivity` start loads it.
