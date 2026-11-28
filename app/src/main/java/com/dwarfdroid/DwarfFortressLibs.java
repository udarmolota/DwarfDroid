package com.dwarfdroid;

import android.content.Context;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.function.Consumer;

/**
 * The x86_64 libraries Dwarf Fortress needs that its Steam depots (975371 data, 975373 Linux
 * binaries) do not ship: SDL2 2.32.10 and SDL2_image 2.8.12 from Valve's Steam Linux Runtime, and
 * libpng12 1.2.57 (box64's x64lib, from Fedora), which SDL2_image loads on demand for PNG.
 *
 * They go into the instance root, the first entry of the game's box64 library path
 * ({@link com.dwarfdroid.game.GameInstance#getLdLibraryPathForEmulation()}), so they win over the
 * small libSDL2 stub in the shared libs bundle. A file already there is left alone: archives built
 * by hand carry their own copies.
 *
 * Licences: SDL2 and SDL2_image zlib, libpng the libpng licence (see NOTICE).
 */
public final class DwarfFortressLibs {

    private static final String ASSET_DIR = "df_x64";
    private static final String[] FILES = {
        "libSDL2-2.0.so.0",
        "libSDL2_image-2.0.so.0",
        "libpng12.so.0",
    };

    private DwarfFortressLibs() {}

    /** Copy every missing library from the APK assets into {@code gameDir}. */
    public static void install(Context ctx, File gameDir, Consumer<String> progress) throws IOException {
        byte[] buf = new byte[65536];
        for (String name : FILES) {
            File dst = new File(gameDir, name);
            if (dst.isFile() && dst.length() > 0) continue;
            File tmp = new File(gameDir, name + ".part");
            try (InputStream in = ctx.getAssets().open(ASSET_DIR + "/" + name);
                 OutputStream out = new FileOutputStream(tmp)) {
                int n;
                while ((n = in.read(buf)) != -1) out.write(buf, 0, n);
            }
            if (!tmp.renameTo(dst)) {
                //noinspection ResultOfMethodCallIgnored
                tmp.delete();
                throw new IOException("could not write " + dst);
            }
            if (progress != null) progress.accept("Added " + name);
        }
    }
}
