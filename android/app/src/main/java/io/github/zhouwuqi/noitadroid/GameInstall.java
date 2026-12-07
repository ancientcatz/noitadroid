package io.github.zhouwuqi.noitadroid;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

/**
 * Versioned game-code installations imported from a standalone package
 * (tools/android/build_game.py --library), and the active one the app runs.
 *
 * Each installation lives in the app's own storage, no permissions needed:
 *   files/Game/<version>/libnoita.so      the recompiled ARM64 game code
 *   files/Game/<version>/manifest.json    the package manifest (library-format.md)
 *
 * The active installation is a string in SharedPreferences("game"), key
 * "active_install": a version string, "device" (the on-device-built code at
 * files/game/libmain.so, developerRelease), or absent (use the APK's libmain.so,
 * the dev build with the game baked in). No symlinks: switching only changes
 * which path GameInstall.activeLib(c) returns; the next NoitaActivity start loads
 * it (NoitaActivity.loadLibraries System.load's the path, and getMainSharedObject
 * points SDL's SDL_main at it -- the same path the device-built code uses).
 */
final class GameInstall {
    /** The active-install pref value for the on-device-built code. */
    static final String DEVICE = "device";
    private static final String PREF_ACTIVE = "active_install";

    private GameInstall() {
    }

    static File dir(Context c) {
        return new File(c.getFilesDir(), "Game");
    }

    static File install(Context c, String version) {
        return new File(dir(c), version);
    }

    static File lib(Context c, String version) {
        return new File(install(c, version), "libnoita.so");
    }

    static File manifest(Context c, String version) {
        return new File(install(c, version), "manifest.json");
    }

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("game", Context.MODE_PRIVATE);
    }

    /** The active installation's key: a version, "device", or null (none chosen). */
    static String activeKey(Context c) {
        return prefs(c).getString(PREF_ACTIVE, null);
    }

    static void setActive(Context c, String key) {
        prefs(c).edit().putString(PREF_ACTIVE, key).apply();
    }

    static void clearActive(Context c) {
        prefs(c).edit().remove(PREF_ACTIVE).apply();
    }

    /** Installed versions whose libnoita.so + manifest.json both exist, newest first. */
    static List<String> list(Context c) {
        List<String> out = new ArrayList<>();
        File d = dir(c);
        File[] kids = d.listFiles();
        if (kids != null) {
            for (File k : kids) {
                if (k.isDirectory() && lib(c, k.getName()).isFile() && manifest(c, k.getName()).isFile()) {
                    out.add(k.getName());
                }
            }
        }
        out.sort((a, b) -> b.compareTo(a));
        return out;
    }

    /** The manifest of an installation, or null. */
    static JSONObject manifestOf(Context c, String version) {
        try {
            return new JSONObject(new String(Files.readAllBytes(manifest(c, version).toPath()), StandardCharsets.UTF_8));
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * The library to load: the active imported installation, else the device-built
     * code if present, else a non-existent File (so NoitaActivity.getLibraries adds
     * "main" and SDL loads the APK's libmain.so -- the dev build with the game inside).
     */
    static File activeLib(Context c) {
        String key = activeKey(c);
        if (key != null && !DEVICE.equals(key)) {
            File lib = lib(c, key);
            if (lib.isFile()) return lib;
        }
        File device = NativeBuild.gameLib(c);
        if (device.isFile()) return device;
        return new File(c.getFilesDir(), "game/libnoita.so");  // absent: falls back to APK's libmain.so
    }

    /** True when an imported installation is the active library (not the device-built or APK one). */
    static boolean importedActive(Context c) {
        String key = activeKey(c);
        return key != null && !DEVICE.equals(key) && lib(c, key).isFile();
    }

    /** The active installation's version (the imported one), or null. */
    static String activeVersion(Context c) {
        String key = activeKey(c);
        if (key == null || DEVICE.equals(key) || !lib(c, key).isFile()) return null;
        return key;
    }

    /** Removes an imported installation; clears active if it was the active one. */
    static void remove(Context c, String version) {
        if (DEVICE.equals(version)) return;
        NativeBuild.delete(install(c, version));
        if (version.equals(activeKey(c))) clearActive(c);
    }

    /** True when the APK is the lightweight variant that imports its game code (native=imported). */
    static boolean importsNative(Context c) {
        return NativeBuild.imported(NativeBuild.properties(c));
    }
}
