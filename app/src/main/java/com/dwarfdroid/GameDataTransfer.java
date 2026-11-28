package com.dwarfdroid;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

/**
 * Backup / restore of Dwarf Fortress saves and settings, relative to the folder the game keeps
 * them in ({@link com.dwarfdroid.game.GameInstance#getDwarfFortressDataDir()}):
 * <ul>
 *   <li>saves: {@code save/<world>/}, one folder per world (region1, region2, ...). A world folder
 *       is recognised by {@code world.sav} (a world with a game in it) or {@code world.dat} (a
 *       freshly generated one). {@code save/current} is the game's temporary copy of the world being
 *       played and is never exported or imported;</li>
 *   <li>settings: the text files of {@code prefs/} (init.txt, d_init.txt, announcements.txt,
 *       interface.txt, ...), except {@code portable.txt}: that file decides where the game keeps its
 *       saves, so carrying it to another instance would hide that instance's saves.</li>
 * </ul>
 * Export zips are laid out as {@code save/<world>/...} and {@code prefs/<file>}. Import also takes a
 * zip of the PC's {@code save} folder, of a whole game folder, or of single world folders.
 */
public final class GameDataTransfer {

    /** The two kinds of data, as the transfer screen names them. */
    public static final String SAVES  = "saves";
    public static final String CONFIG = "settings";

    private static final String SAVE_DIR  = "save";
    private static final String PREFS_DIR = "prefs";
    private static final String CURRENT   = "current";
    private static final String PORTABLE  = "portable.txt";
    private static final List<String> WORLD_MARKERS = Arrays.asList("world.sav", "world.dat");

    public static final class Result {
        /** Worlds (saves) or files (settings) that were handled. */
        public final List<String> items = new ArrayList<>();
        public String error;
        public long bytes;
        public boolean ok() { return error == null && !items.isEmpty(); }
    }

    private GameDataTransfer() {}

    // ---- export ----

    /**
     * @param dataDir the game's data folder (holds save/ and prefs/)
     * @param part    {@link #SAVES} or {@link #CONFIG}
     */
    public static Result export(File dataDir, OutputStream rawOut, String part) {
        Result r = new Result();
        try (ZipOutputStream zos = new ZipOutputStream(new BufferedOutputStream(rawOut))) {
            byte[] buf = new byte[1 << 16];
            if (SAVES.equals(part)) {
                File[] worlds = new File(dataDir, SAVE_DIR).listFiles(File::isDirectory);
                if (worlds != null) {
                    Arrays.sort(worlds);
                    for (File w : worlds) {
                        // current = the game's temporary copy; dot folders = an import in progress
                        if (w.getName().equals(CURRENT) || w.getName().startsWith(".") || !isWorld(w)) continue;
                        zipDir(w, SAVE_DIR + "/" + w.getName(), zos, buf, r);
                        r.items.add(w.getName());
                    }
                }
                if (r.items.isEmpty())
                    r.error = "Nothing to export: no saved worlds in " + new File(dataDir, SAVE_DIR);
            } else if (CONFIG.equals(part)) {
                File[] files = new File(dataDir, PREFS_DIR).listFiles(File::isFile);
                if (files != null) {
                    Arrays.sort(files);
                    for (File f : files) {
                        if (!isSettingsFile(f.getName())) continue;
                        zipFile(f, PREFS_DIR + "/" + f.getName(), zos, buf, r);
                        r.items.add(f.getName());
                    }
                }
                if (r.items.isEmpty())
                    r.error = "Nothing to export: no game settings in " + new File(dataDir, PREFS_DIR)
                            + " yet (the game writes them on its first start)";
            } else {
                r.error = "Unknown data kind: " + part;
            }
        } catch (IOException e) {
            r.error = msg(e);
        }
        return r;
    }

    private static boolean isWorld(File dir) {
        for (String m : WORLD_MARKERS) if (new File(dir, m).isFile()) return true;
        return false;
    }

    private static void zipDir(File dir, String prefix, ZipOutputStream zos, byte[] buf, Result r)
            throws IOException {
        File[] kids = dir.listFiles();
        if (kids == null) return;
        Arrays.sort(kids);
        for (File f : kids) {
            String name = prefix + "/" + f.getName();
            if (f.isDirectory()) zipDir(f, name, zos, buf, r);
            else zipFile(f, name, zos, buf, r);
        }
    }

    private static void zipFile(File file, String name, ZipOutputStream zos, byte[] buf, Result r)
            throws IOException {
        zos.putNextEntry(new ZipEntry(name));
        try (InputStream in = new BufferedInputStream(new FileInputStream(file))) {
            int n;
            while ((n = in.read(buf)) != -1) {
                zos.write(buf, 0, n);
                r.bytes += n;
            }
        }
        zos.closeEntry();
    }

    // ---- import ----

    /**
     * @param dataDir the game's data folder (holds save/ and prefs/)
     * @param part    {@link #SAVES} or {@link #CONFIG}
     */
    public static Result importZip(File zipFile, File dataDir, String part) {
        Result r = new Result();
        try (ZipFile zip = new ZipFile(zipFile)) {
            if (SAVES.equals(part)) importSaves(zip, new File(dataDir, SAVE_DIR), r);
            else if (CONFIG.equals(part)) importSettings(zip, new File(dataDir, PREFS_DIR), r);
            else r.error = "Unknown data kind: " + part;
        } catch (IOException e) {
            r.error = msg(e);
        }
        return r;
    }

    /**
     * Each folder holding world.sav or world.dat becomes save/&lt;its name&gt;; a world whose
     * files sit at the top of the zip, or whose name is already taken by another world of the same
     * zip, gets the first free regionN. Worlds are unpacked into temporary folders first; only when
     * all of them are complete does each replace the world of the same name, so a failed import
     * leaves the instance's saves as they were, and old and new files never mix.
     */
    private static void importSaves(ZipFile zip, File saveDir, Result r) throws IOException {
        // Pass 1: the world folders in the zip ("" = files at the top level), and their names here.
        Map<String, String> worlds = new LinkedHashMap<>();
        for (Enumeration<? extends ZipEntry> en = zip.entries(); en.hasMoreElements(); ) {
            ZipEntry e = en.nextElement();
            String name = clean(e.getName());
            if (name == null || e.isDirectory()) continue;
            int slash = name.lastIndexOf('/');
            String base = name.substring(slash + 1).toLowerCase(Locale.US);
            if (!WORLD_MARKERS.contains(base)) continue;
            String root = slash < 0 ? "" : name.substring(0, slash);
            if (worlds.containsKey(root)) continue;
            String world = root.isEmpty() ? null : root.substring(root.lastIndexOf('/') + 1);
            if (CURRENT.equalsIgnoreCase(world)) continue;   // the game's temporary copy
            worlds.put(root, world);
        }
        if (worlds.isEmpty()) {
            r.error = "No Dwarf Fortress worlds in this zip (a world folder has world.sav or world.dat)";
            return;
        }
        if (!saveDir.isDirectory() && !saveDir.mkdirs()) {
            r.error = "Cannot create " + saveDir;
            return;
        }
        List<String> used = new ArrayList<>();
        for (Map.Entry<String, String> w : worlds.entrySet()) {
            String n = w.getValue();
            if (n == null || n.startsWith(".") || used.contains(n)) n = freeRegionName(saveDir, used);
            w.setValue(n);
            used.add(n);
        }

        final String saveCanon = saveDir.getCanonicalPath();
        Map<String, File> staging = new LinkedHashMap<>();
        for (String world : worlds.values()) {
            if (!inside(new File(saveDir, world), saveCanon)) { r.error = "Bad world name: " + world; return; }
            File tmp = new File(saveDir, "." + world + ".dwarfdroid-import");
            deleteTree(tmp);
            staging.put(world, tmp);
        }

        try {
            // Pass 2: every file under a world folder (the deepest one that contains it).
            byte[] buf = new byte[1 << 16];
            for (Enumeration<? extends ZipEntry> en = zip.entries(); en.hasMoreElements(); ) {
                ZipEntry e = en.nextElement();
                String name = clean(e.getName());
                if (name == null || e.isDirectory()) continue;
                String root = null;
                for (String candidate : worlds.keySet()) {
                    boolean under = candidate.isEmpty()
                            ? name.indexOf('/') < 0
                            : name.startsWith(candidate + "/");
                    if (under && (root == null || candidate.length() > root.length())) root = candidate;
                }
                if (root == null) continue;
                String rel = root.isEmpty() ? name : name.substring(root.length() + 1);
                File out = new File(staging.get(worlds.get(root)), rel);
                if (!inside(out, saveCanon)) continue;
                write(zip, e, out, buf, r);
            }
            // All unpacked: now replace.
            for (Map.Entry<String, File> s : staging.entrySet()) {
                File dst = new File(saveDir, s.getKey());
                deleteTree(dst);
                if (!s.getValue().renameTo(dst)) throw new IOException("cannot move " + s.getValue() + " to " + dst);
                r.items.add(s.getKey());
            }
        } finally {
            for (File tmp : staging.values()) {
                try { deleteTree(tmp); } catch (IOException ignored) {}
            }
        }
    }

    /** Text files from a prefs/ folder anywhere in the zip, or loose at its top level. */
    private static void importSettings(ZipFile zip, File prefsDir, Result r) throws IOException {
        if (!prefsDir.isDirectory() && !prefsDir.mkdirs()) {
            r.error = "Cannot create " + prefsDir;
            return;
        }
        final String prefsCanon = prefsDir.getCanonicalPath();
        byte[] buf = new byte[1 << 16];
        for (Enumeration<? extends ZipEntry> en = zip.entries(); en.hasMoreElements(); ) {
            ZipEntry e = en.nextElement();
            String name = clean(e.getName());
            if (name == null || e.isDirectory()) continue;
            String lower = name.toLowerCase(Locale.US);
            String base;
            int at = lower.lastIndexOf(PREFS_DIR + "/");
            if (at >= 0 && (at == 0 || lower.charAt(at - 1) == '/')) base = name.substring(at + PREFS_DIR.length() + 1);
            else if (name.indexOf('/') < 0) base = name;
            else continue;
            if (base.indexOf('/') >= 0 || !isSettingsFile(base)) continue;
            File out = new File(prefsDir, base);
            if (!inside(out, prefsCanon)) continue;
            write(zip, e, out, buf, r);
            if (!r.items.contains(base)) r.items.add(base);
        }
        if (r.items.isEmpty())
            r.error = "No Dwarf Fortress settings in this zip (the .txt files of the prefs folder)";
    }

    private static boolean isSettingsFile(String name) {
        String lower = name.toLowerCase(Locale.US);
        return lower.endsWith(".txt") && !lower.equals(PORTABLE);
    }

    private static String freeRegionName(File saveDir, List<String> taken) {
        for (int i = 1; ; i++) {
            String n = "region" + i;
            if (!new File(saveDir, n).exists() && !taken.contains(n)) return n;
        }
    }

    /** Zip entry name with forward slashes and no leading slash; null if unusable or escaping. */
    private static String clean(String raw) {
        String name = raw.replace('\\', '/');
        while (name.startsWith("/")) name = name.substring(1);
        if (name.isEmpty()) return null;
        for (String seg : name.split("/")) if (seg.equals("..")) return null;
        return name;
    }

    private static boolean inside(File f, String dirCanon) throws IOException {
        String c = f.getCanonicalPath();
        return c.startsWith(dirCanon + File.separator);
    }

    private static void write(ZipFile zip, ZipEntry e, File out, byte[] buf, Result r) throws IOException {
        File parent = out.getParentFile();
        if (parent != null && !parent.isDirectory() && !parent.mkdirs())
            throw new IOException("cannot create " + parent);
        try (InputStream in = zip.getInputStream(e);
             OutputStream os = new BufferedOutputStream(new FileOutputStream(out))) {
            int n;
            while ((n = in.read(buf)) != -1) { os.write(buf, 0, n); r.bytes += n; }
        }
    }

    private static void deleteTree(File f) throws IOException {
        if (!f.exists()) return;
        java.nio.file.Files.walkFileTree(f.toPath(), new java.nio.file.SimpleFileVisitor<java.nio.file.Path>() {
            @Override
            public java.nio.file.FileVisitResult visitFile(java.nio.file.Path p,
                    java.nio.file.attribute.BasicFileAttributes a) throws IOException {
                java.nio.file.Files.delete(p);
                return java.nio.file.FileVisitResult.CONTINUE;
            }
            @Override
            public java.nio.file.FileVisitResult postVisitDirectory(java.nio.file.Path d, IOException exc)
                    throws IOException {
                if (exc != null) throw exc;
                java.nio.file.Files.delete(d);
                return java.nio.file.FileVisitResult.CONTINUE;
            }
        });
    }

    private static String msg(Exception e) { return e.getMessage() != null ? e.getMessage() : "I/O error"; }
}
