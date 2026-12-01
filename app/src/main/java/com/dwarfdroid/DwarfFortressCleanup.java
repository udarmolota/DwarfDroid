package com.dwarfdroid;

import java.io.File;
import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * Removes what a Steam download (or a zip of the Steam folder) brings that the game never uses on
 * the phone. Call it only on a complete install (GameInstance.missingCoreFiles() empty): it also
 * removes DepotDownloader's state folder, without which an interrupted download cannot resume.
 *
 * What goes (checked against Dwarf Fortress 53.17 Steam Linux):
 * <ul>
 *   <li>{@code .DepotDownloader/}: the downloader's manifest and staging area;</li>
 *   <li>{@code g_src/}: C++ sources of the game's graphics layer (7.8 MB), not loaded;</li>
 *   <li>{@code libfmod_plugin.so}, {@code libsdl_mixer_plugin.so}: plugins of a build with custom
 *       sound plugins; neither dwarfort nor libg_src_lib.so references them, and the first needs a
 *       libfmod.so.13 that is not shipped;</li>
 *   <li>{@code compress_bitmaps.bat}: a Windows script;</li>
 *   <li>the text files readme, release notes, file changes and command line;</li>
 *   <li>from a zip of the Windows Steam folder with the Linux files added: Dwarf Fortress.exe and
 *       the .dll files at the top level (depot 975372).</li>
 * </ul>
 * Kept: the five binaries (libsteam_api.so is a DT_NEEDED of dwarfort), {@code licenses/} and all
 * of {@code data/}.
 */
public final class DwarfFortressCleanup {

    private static final String[] UNNEEDED = {
        ".DepotDownloader",
        "g_src",
        "libfmod_plugin.so",
        "libsdl_mixer_plugin.so",
        "compress_bitmaps.bat",
        "readme.txt",
        "release notes.txt",
        "file changes.txt",
        "command line.txt",
    };

    private DwarfFortressCleanup() {}

    /** Delete the unneeded entries of {@code gameDir}; failures are reported, never thrown. */
    public static void removeUnneeded(File gameDir, Consumer<String> progress) {
        List<String> removed = new ArrayList<>();
        long[] bytes = {0};
        for (String name : UNNEEDED) {
            Path p = new File(gameDir, name).toPath();
            if (!Files.exists(p, java.nio.file.LinkOption.NOFOLLOW_LINKS)) continue;
            try {
                deleteTree(p, bytes);
                removed.add(name);
            } catch (IOException e) {
                if (progress != null) progress.accept("Could not remove " + name + ": " + e.getMessage());
            }
        }
        // A zip of the Windows Steam folder with the Linux files added: its Windows program and
        // libraries (Dwarf Fortress.exe, SDL2.dll, fmod.dll, steam_api64.dll, ...) are not used.
        File[] windows = gameDir.listFiles((d, n) -> {
            String l = n.toLowerCase(java.util.Locale.ROOT);
            return l.endsWith(".dll") || l.equals("dwarf fortress.exe");
        });
        if (windows != null) {
            for (File f : windows) {
                if (!f.isFile()) continue;
                long size = f.length();
                if (f.delete()) { bytes[0] += size; removed.add(f.getName()); }
                else if (progress != null) progress.accept("Could not remove " + f.getName());
            }
        }
        if (progress != null && !removed.isEmpty()) {
            progress.accept("Removed files the game does not need (" + (bytes[0] / (1024 * 1024))
                    + " MB): " + String.join(", ", removed));
        }
    }

    /** Recursive delete that never follows symbolic links (walkFileTree does not by default). */
    private static void deleteTree(Path root, long[] bytes) throws IOException {
        Files.walkFileTree(root, new SimpleFileVisitor<Path>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                bytes[0] += attrs.size();
                Files.delete(file);
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult postVisitDirectory(Path dir, IOException exc) throws IOException {
                if (exc != null) throw exc;
                Files.delete(dir);
                return FileVisitResult.CONTINUE;
            }
        });
    }
}
