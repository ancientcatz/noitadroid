package io.github.zhouwuqi.noitadroid;

import android.content.Context;
import android.os.Build;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipInputStream;

/**
 * Imports a standalone game package (tools/android/build_game.py --library) chosen through
 * Android's Storage Access Framework, into a versioned installation (GameInstall).
 *
 * The package is a zip whose top entry is noita-android-arm64/{manifest.json, libnoita.so}
 * (the build also writes a .tar.zst for host distribution; the on-device import reads the
 * .zip to avoid a native zstd dependency -- see docs/decisions/architecture-decisions.md ADR-4).
 *
 * The import validates the manifest and the library's ELF header before it installs anything,
 * extracts with streaming I/O (the .so is tens of MB, never held in memory), stages into a
 * .tmp directory, and atomically renames it into place -- so a failed or interrupted import
 * leaves every existing installation intact.
 */
final class GameImport {
    /** A short, user-facing reason an import failed (null on success). */
    static class Result {
        final String version;
        final String error;
        Result(String version, String error) {
            this.version = version;
            this.error = error;
        }
    }

    private GameImport() {
    }

    /**
     * Imports the package from a SAF stream. Copies it to a temp file first (a SAF stream is
     * one pass; ZipFile gives random access to read the manifest before extracting), validates,
     * extracts to files/Game/<version>.tmp, then atomically renames to files/Game/<version>.
     */
    static Result importFrom(Context c, InputStream in) {
        File tmpPkg = new File(c.getFilesDir(), "import.tmp.pkg");
        try {
            try (OutputStream out = new BufferedOutputStream(new FileOutputStream(tmpPkg))) {
                byte[] buf = new byte[1 << 16];
                for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
            }
            return importFromZipFile(c, tmpPkg);
        } catch (IOException e) {
            return new Result(null, e.getMessage() != null ? e.getMessage() : e.toString());
        } finally {
            tmpPkg.delete();
        }
    }

    private static Result importFromZipFile(Context c, File pkg) {
        String error;
        try (ZipFile zip = new ZipFile(pkg)) {
            // Locate the manifest and the library, allowing a top folder (noita-android-arm64/).
            ZipEntry manifestEntry = null, libEntry = null;
            java.util.Enumeration<? extends ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) {
                ZipEntry e = entries.nextElement();
                String name = leafName(e.getName());
                if ("manifest.json".equals(name)) manifestEntry = e;
                else if ("libnoita.so".equals(name)) libEntry = e;
            }
            if (manifestEntry == null) return fail(c, R.string.gamepkg_no_manifest);
            if (libEntry == null) return fail(c, R.string.gamepkg_no_lib);

            JSONObject manifest;
            try (InputStream mi = zip.getInputStream(manifestEntry)) {
                manifest = new JSONObject(readAll(mi));
            } catch (JSONException e) {
                return fail(c, R.string.gamepkg_bad_manifest);
            }
            error = validate(c, manifest);
            if (error != null) return new Result(null, error);
            String version = manifest.optString("game_version", "unknown");
            String libraryName = leafName(libEntry.getName());

            // Stage into files/Game/<version>.tmp, streaming.
            File staging = new File(GameInstall.dir(c), version + ".tmp");
            NativeBuild.delete(staging);
            if (!staging.mkdirs()) return fail(c, R.string.gamepkg_stage_fail);
            File libOut = new File(staging, "libnoita.so");
            try (InputStream li = zip.getInputStream(libEntry);
                 OutputStream out = new BufferedOutputStream(new FileOutputStream(libOut))) {
                byte[] buf = new byte[1 << 16];
                for (int n; (n = li.read(buf)) > 0; ) out.write(buf, 0, n);
            }
            // ELF check: AArch64 shared object.
            String elf = elfCheck(libOut);
            if (elf != null) {
                NativeBuild.delete(staging);
                return new Result(null, c.getString(R.string.gamepkg_bad_elf, elf));
            }
            if (!libOut.setReadOnly()) {  // Android 14: no code from a writable file
                NativeBuild.delete(staging);
                return fail(c, R.string.gamepkg_stage_fail);
            }
            // Also write the manifest into the installation, for the setup screen.
            try (OutputStream out = new FileOutputStream(new File(staging, "manifest.json"))) {
                out.write(manifest.toString().getBytes(StandardCharsets.UTF_8));
            }

            // Atomic install: remove an existing installation of the same version, then rename.
            File dest = GameInstall.install(c, version);
            if (dest.isDirectory()) {
                if (version.equals(GameInstall.activeKey(c))) GameInstall.clearActive(c);
                NativeBuild.delete(dest);
            }
            if (!staging.renameTo(dest)) {
                NativeBuild.delete(staging);
                return fail(c, R.string.gamepkg_stage_fail);
            }
            GameInstall.setActive(c, version);
            return new Result(version, null);
        } catch (IOException e) {
            return new Result(null, e.getMessage() != null ? e.getMessage() : e.toString());
        }
    }

    /** The compatibility checks from docs/architecture/library-format.md. */
    private static String validate(Context c, JSONObject m) {
        int fmt = m.optInt("format_version", 0);
        if (fmt != 1) return c.getString(R.string.gamepkg_bad_format, fmt);
        String platform = m.optString("platform", "");
        if (!"android".equals(platform)) return c.getString(R.string.gamepkg_wrong_platform, platform);
        String arch = m.optString("architecture", "");
        if (!"arm64-v8a".equals(arch)) return c.getString(R.string.gamepkg_wrong_arch, arch);
        int minApi = m.optInt("minimum_api", 0);
        if (minApi > Build.VERSION.SDK_INT)
            return c.getString(R.string.gamepkg_min_api, minApi, Build.VERSION.SDK_INT);
        int nativeAbi = m.optInt("native_abi", 0);
        if (nativeAbi != NativeBuild.nativeAbi(c))
            return c.getString(R.string.gamepkg_abi_mismatch, nativeAbi, NativeBuild.nativeAbi(c));
        String gameVersion = m.optString("game_version", "");
        if (!gameVersion.equals(GameCheck.GOG_BUILD))
            return c.getString(R.string.gamepkg_wrong_version, gameVersion, GameCheck.GOG_BUILD);
        return null;
    }

    /** Returns null for a valid AArch64 ELF, else a short reason. */
    private static String elfCheck(File f) throws IOException {
        if (f.length() < 64) return "too small (" + f.length() + " bytes)";
        byte[] h = new byte[20];
        try (FileInputStream in = new FileInputStream(f)) {
            if (in.read(h) != h.length) return "short read";
        }
        if (h[0] != 0x7f || h[1] != 'E' || h[2] != 'L' || h[3] != 'F') return "not an ELF";
        if (h[4] != 2) return "not 64-bit";
        int machine = (h[19] & 0xff) << 8 | (h[18] & 0xff);
        if (machine != 0xB7) return "not AArch64 (e_machine=" + machine + ")";
        return null;
    }

    private static String leafName(String entry) {
        int i = entry.lastIndexOf('/');
        return i < 0 ? entry : entry.substring(i + 1);
    }

    private static String readAll(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream(1 << 14);
        byte[] buf = new byte[1 << 14];
        for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
        return out.toString(StandardCharsets.UTF_8.name());
    }

    private static Result fail(Context c, int msg) {
        return new Result(null, c.getString(msg));
    }

    /** A name the package picker would give: a zip (import) or tar.zst (host distribution). */
    static boolean isPackage(String name) {
        String n = name.toLowerCase(java.util.Locale.ROOT);
        return n.endsWith(".zip") || n.endsWith(".tar.zst") || n.endsWith(".tzst");
    }
}
