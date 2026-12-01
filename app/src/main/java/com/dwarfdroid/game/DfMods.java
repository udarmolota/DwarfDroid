package com.dwarfdroid.game;

import androidx.annotation.Nullable;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Dwarf Fortress mods of one instance, for the Mods screen.
 *
 * The game has no list of enabled mods: it offers every folder of {@code mods/} (beside save/ and
 * prefs/, see {@link GameInstance#getDwarfFortressDataDir()}) when a new world is created, copies
 * the ones chosen into data/installed_mods and keeps them with that world. So "on" here means the
 * folder is in {@code mods/} and the game offers it; "off" means it was moved to
 * {@code mods_disabled/}, where the game does not look. Worlds made earlier keep their own copies
 * either way. A mod folder holds info.txt ([ID:], [NAME:], [AUTHOR:], [DISPLAYED_VERSION:],
 * [DESCRIPTION:], and [STEAM_FILE_ID:] for a Workshop item). The game's own mod_upload folder is
 * not a mod.
 */
public final class DfMods {

    private static final String MODS = "mods", DISABLED = "mods_disabled", UPLOAD = "mod_upload";
    private static final Pattern TOKEN = Pattern.compile("\\[([A-Z_]+):([^\\]]*)\\]");

    private DfMods() {}

    /** One installed mod. */
    public static final class Mod {
        public final File folder;
        public final String id, name, author, version, description;
        public final long workshopId;
        public final boolean active;

        Mod(File folder, String id, String name, String author, String version, String description,
            long workshopId, boolean active) {
            this.folder = folder; this.id = id; this.name = name; this.author = author;
            this.version = version; this.description = description; this.workshopId = workshopId;
            this.active = active;
        }
    }

    public static File modsDir(GameInstance gi) {
        return new File(gi.getDwarfFortressDataDir(), MODS);
    }

    public static File disabledDir(GameInstance gi) {
        return new File(gi.getDwarfFortressDataDir(), DISABLED);
    }

    /** Every mod of the instance, on and off, by name. */
    public static List<Mod> installed(GameInstance gi) {
        List<Mod> out = new ArrayList<>();
        scan(modsDir(gi), true, out);
        scan(disabledDir(gi), false, out);
        out.sort((a, b) -> a.name.compareToIgnoreCase(b.name));
        return out;
    }

    private static void scan(File dir, boolean active, List<Mod> out) {
        File[] kids = dir.listFiles(File::isDirectory);
        if (kids == null) return;
        for (File f : kids) {
            if (f.getName().equalsIgnoreCase(UPLOAD)) continue;
            Mod m = read(f, active);
            if (m != null) out.add(m);
        }
    }

    /** The mod in this folder, or null when it has no info.txt. */
    @Nullable
    public static Mod read(File dir, boolean active) {
        File info = findInfo(dir);
        if (info == null) return null;
        String id = "", name = "", author = "", version = "", description = "";
        long workshop = 0;
        try {
            // The game's text files are 8-bit (CP437); Latin-1 keeps every byte.
            String text = new String(Files.readAllBytes(info.toPath()), StandardCharsets.ISO_8859_1);
            Matcher m = TOKEN.matcher(text);
            while (m.find()) {
                String v = m.group(2).trim();
                switch (m.group(1)) {
                    case "ID": if (id.isEmpty()) id = v; break;
                    case "NAME": if (name.isEmpty()) name = v; break;
                    case "AUTHOR": if (author.isEmpty()) author = v; break;
                    case "DISPLAYED_VERSION": if (version.isEmpty()) version = v; break;
                    case "DESCRIPTION": if (description.isEmpty()) description = v; break;
                    case "STEAM_FILE_ID":
                        try { workshop = Long.parseLong(v); } catch (NumberFormatException ignored) {}
                        break;
                    default: break;
                }
            }
        } catch (IOException e) {
            return null;
        }
        if (name.isEmpty()) name = !id.isEmpty() ? id : dir.getName();
        if (id.isEmpty()) id = dir.getName();
        return new Mod(dir, id, name, author, version, description, workshop, active);
    }

    @Nullable
    private static File findInfo(File dir) {
        File[] kids = dir.listFiles(File::isFile);
        if (kids == null) return null;
        for (File f : kids) if (f.getName().equalsIgnoreCase("info.txt")) return f;
        return null;
    }

    /** Lower-case text the search field matches: name, id, author, description. */
    public static String searchText(Mod m) {
        return (m.name + "\n" + m.id + "\n" + m.author + "\n" + m.description).toLowerCase(Locale.ROOT);
    }

    /** Moves the mod's folder between mods/ and mods_disabled/. False if that did not happen. */
    public static boolean setActive(GameInstance gi, Mod m, boolean on) {
        if (m.active == on) return true;
        File destDir = on ? modsDir(gi) : disabledDir(gi);
        if (!destDir.isDirectory() && !destDir.mkdirs()) return false;
        File dest = new File(destDir, m.folder.getName());
        if (dest.exists()) return false;
        return m.folder.renameTo(dest);
    }

    /** Deletes the mod's folder. */
    public static boolean delete(Mod m) {
        try {
            Files.walkFileTree(m.folder.toPath(), new SimpleFileVisitor<Path>() {
                @Override
                public FileVisitResult visitFile(Path p, BasicFileAttributes a) throws IOException {
                    Files.delete(p);
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult postVisitDirectory(Path d, IOException exc) throws IOException {
                    if (exc != null) throw exc;
                    Files.delete(d);
                    return FileVisitResult.CONTINUE;
                }
            });
            return true;
        } catch (IOException e) {
            return false;
        }
    }
}
