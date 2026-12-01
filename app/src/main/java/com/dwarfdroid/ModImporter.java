package com.dwarfdroid;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Dwarf Fortress mod importer. A mod root is identified by {@code info.txt} (the file that names
 * the mod's ID, version and title, beside {@code objects/}, {@code graphics/} and so on). Wrapping
 * archive folders are stripped and each root is extracted into the game's {@code mods} folder,
 * where the game lists it for a new world. A root inside another root is part of that mod.
 */
public final class ModImporter {

    private static final String MARKER = "info.txt"; // matched case-insensitively

    public static final class Result {
        public final List<String> imported = new ArrayList<>();
        public final List<String> errors = new ArrayList<>();
        public boolean ok() { return errors.isEmpty() && !imported.isEmpty(); }
    }

    private ModImporter() {}

    /**
     * @param zipFile      local .zip file
     * @param modsDir      destination Mods folder (created if missing)
     * @param fallbackName name to use if a mod sits at the zip root (no wrapping folder)
     */
    public static Result importZip(File zipFile, File modsDir, String fallbackName) {
        Result r = new Result();
        ZipFile zf = null;
        try {
            zf = new ZipFile(zipFile);

            // 1. Find every mod root: the prefix before a manifest.txt entry.
            List<String> roots = new ArrayList<>();
            Enumeration<? extends ZipEntry> e = zf.entries();
            while (e.hasMoreElements()) {
                String name = e.nextElement().getName().replace('\\', '/');
                String lower = name.toLowerCase();
                if (lower.equals(MARKER) || lower.endsWith("/" + MARKER)) {
                    String prefix = name.substring(0, lower.length() - MARKER.length()); // keeps original case, ends with '/' or ""
                    if (!roots.contains(prefix)) roots.add(prefix);
                }
            }
            // A root inside another root is a file of that mod, not a mod of its own.
            List<String> nested = new ArrayList<>();
            for (String a : roots)
                for (String b : roots)
                    if (!a.equals(b) && a.startsWith(b)) nested.add(a);
            roots.removeAll(nested);
            if (roots.isEmpty()) {
                r.errors.add("No Dwarf Fortress mod found (missing info.txt).");
                return r;
            }

            if (!modsDir.exists() && !modsDir.mkdirs()) {
                r.errors.add("Cannot create the game's mods folder: " + modsDir);
                return r;
            }

            // 2. Extract each mod root into mods/<folderName>.
            for (String prefix : roots) {
                String destName = sanitize(lastSegment(prefix));
                if (destName.isEmpty()) destName = sanitize(fallbackName);
                if (destName.isEmpty()) destName = "mod";

                File destDir = new File(modsDir, destName);
                deleteRecursive(destDir);
                if (!destDir.mkdirs()) { r.errors.add("Cannot create " + destName); continue; }
                String destCanon = destDir.getCanonicalPath();

                Enumeration<? extends ZipEntry> e2 = zf.entries();
                while (e2.hasMoreElements()) {
                    ZipEntry ze = e2.nextElement();
                    String name = ze.getName().replace('\\', '/');
                    if (!prefix.isEmpty() && !name.startsWith(prefix)) continue;
                    String rel = prefix.isEmpty() ? name : name.substring(prefix.length());
                    if (rel.isEmpty()) continue;

                    File out = new File(destDir, rel);
                    // zip-slip guard
                    String outCanon = out.getCanonicalPath();
                    if (!outCanon.equals(destCanon) && !outCanon.startsWith(destCanon + File.separator)) continue;

                    if (ze.isDirectory()) {
                        out.mkdirs();
                    } else {
                        File parent = out.getParentFile();
                        if (parent != null) parent.mkdirs();
                        try (InputStream in = zf.getInputStream(ze)) {
                            copy(in, out);
                        }
                    }
                }
                r.imported.add(destName);
            }
        } catch (IOException ex) {
            r.errors.add(ex.getMessage() != null ? ex.getMessage() : "I/O error");
        } finally {
            if (zf != null) try { zf.close(); } catch (IOException ignored) {}
        }
        return r;
    }

    private static String lastSegment(String prefix) {
        // prefix ends with '/' (folder) or is ""
        String p = prefix;
        while (p.endsWith("/")) p = p.substring(0, p.length() - 1);
        int slash = p.lastIndexOf('/');
        return slash >= 0 ? p.substring(slash + 1) : p;
    }

    private static String sanitize(String s) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (Character.isLetterOrDigit(c) || c == ' ' || c == '_' || c == '-' || c == '.'
                    || c == '(' || c == ')') sb.append(c);
        }
        return sb.toString().trim();
    }

    private static void copy(InputStream in, File out) throws IOException {
        try (OutputStream os = new FileOutputStream(out)) {
            byte[] buf = new byte[65536];
            int n;
            // Stop only on EOF (-1). read() may legally return 0 without meaning EOF; the old ">0"
            // check truncated entries (a 132 KB Patches/Audio.xml landed as 0 bytes inside a large
            // pack), silently breaking patch mods.
            while ((n = in.read(buf)) != -1) os.write(buf, 0, n);
        }
    }

    private static void deleteRecursive(File f) {
        if (f == null || !f.exists()) return;
        File[] kids = f.listFiles();
        if (kids != null) for (File k : kids) deleteRecursive(k);
        //noinspection ResultOfMethodCallIgnored
        f.delete();
    }
}
