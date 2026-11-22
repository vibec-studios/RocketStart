package dev.henny.rocketstart.classcache;

import dev.henny.rocketstart.classcache.CacheFile.Fingerprint;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.function.ToLongFunction;
import java.util.stream.Stream;
import java.util.zip.CRC32;
import java.util.zip.CRC32C;

/**
 * Global validity: a key (versions, mod list, code source list) plus content fingerprints of every code source.
 * Fingerprints compare size and modification time first and fall back to a content hash when only the time differs.
 */
final class CacheKey {
    /** Size marker for directories; their "modified" field holds a hash of the file listing. */
    static final long DIRECTORY = -1;

    private CacheKey() {}

    static List<String> lines(List<String> environment, Collection<String> mods, Collection<String> sources) {
        List<String> lines = new ArrayList<>(environment.size() + mods.size() + sources.size() + 1);
        lines.add("format=" + CacheFile.VERSION);
        lines.addAll(environment);
        for (String mod : new TreeSet<>(mods)) lines.add("mod=" + mod);
        for (String source : new TreeSet<>(sources)) lines.add("source=" + source);
        return lines;
    }

    static byte[] digest(List<String> lines) {
        return Hashing.sha256(lines);
    }

    /** First line that differs between the stored and the current key, for the log. */
    static String firstDifference(List<String> stored, List<String> current) {
        TreeSet<String> before = new TreeSet<>(stored);
        TreeSet<String> now = new TreeSet<>(current);
        for (String line : now) {
            if (!before.contains(line)) return "neu: " + line;
        }
        for (String line : before) {
            if (!now.contains(line)) return "entfernt: " + line;
        }
        return "unbekannt";
    }

    static List<Fingerprint> capture(Collection<Path> paths) {
        List<Fingerprint> result = new ArrayList<>(paths.size());
        for (Path path : new TreeSet<>(paths)) {
            Fingerprint fingerprint = capture(path);
            if (fingerprint != null) result.add(fingerprint);
        }
        return result;
    }

    static Fingerprint capture(Path path) {
        if (path.getFileSystem() != FileSystems.getDefault()) return null;
        try {
            BasicFileAttributes attributes = Files.readAttributes(path, BasicFileAttributes.class);
            if (attributes.isDirectory()) return new Fingerprint(path.toString(), DIRECTORY, listingHash(path), 0);
            return new Fingerprint(path.toString(), attributes.size(), attributes.lastModifiedTime().toMillis(), 0);
        } catch (IOException | RuntimeException error) {
            return null;
        }
    }

    /**
     * Compares current against stored fingerprints. Returns null when everything matches, otherwise a short reason.
     */
    static String check(List<Fingerprint> stored, List<Fingerprint> current, ToLongFunction<String> hasher) {
        Map<String, Fingerprint> before = new HashMap<>();
        for (Fingerprint fingerprint : stored) before.put(fingerprint.path(), fingerprint);
        for (Fingerprint now : current) {
            Fingerprint then = before.remove(now.path());
            if (then == null) return "neue Datei " + now.path();
            if (now.size() != then.size()) return "geänderte Datei " + now.path();
            if (now.modified() == then.modified()) continue;
            if (now.size() == DIRECTORY || then.hash() == 0 || hasher.applyAsLong(now.path()) != then.hash()) {
                return "geänderte Datei " + now.path();
            }
        }
        if (!before.isEmpty()) return "entfernte Datei " + before.keySet().iterator().next();
        return null;
    }

    /** Adds content hashes, reusing those of unchanged previous fingerprints. */
    static List<Fingerprint> withHashes(List<Fingerprint> current, List<Fingerprint> previous, ToLongFunction<String> hasher) {
        Map<String, Fingerprint> before = new HashMap<>();
        for (Fingerprint fingerprint : previous) before.put(fingerprint.path(), fingerprint);
        List<Fingerprint> result = new ArrayList<>(current.size());
        for (Fingerprint now : current) {
            if (now.size() == DIRECTORY) {
                result.add(now);
                continue;
            }
            Fingerprint then = before.get(now.path());
            long hash = then != null && then.size() == now.size() && then.modified() == now.modified() && then.hash() != 0
                    ? then.hash() : hasher.applyAsLong(now.path());
            result.add(new Fingerprint(now.path(), now.size(), now.modified(), hash));
        }
        return result;
    }

    static long hashFile(String path) {
        try (InputStream in = Files.newInputStream(Path.of(path))) {
            CRC32C c = new CRC32C();
            CRC32 d = new CRC32();
            byte[] buffer = new byte[1 << 16];
            int read;
            while ((read = in.read(buffer)) > 0) {
                c.update(buffer, 0, read);
                d.update(buffer, 0, read);
            }
            long hash = (c.getValue() << 32) | d.getValue();
            return hash == 0 ? 1 : hash;
        } catch (IOException | RuntimeException error) {
            return 0;
        }
    }

    private static long listingHash(Path directory) throws IOException {
        List<String> parts = new ArrayList<>();
        try (Stream<Path> files = Files.walk(directory)) {
            files.filter(Files::isRegularFile).forEach(file -> {
                try {
                    BasicFileAttributes attributes = Files.readAttributes(file, BasicFileAttributes.class);
                    parts.add(directory.relativize(file) + "|" + attributes.size() + "|"
                            + attributes.lastModifiedTime().toMillis());
                } catch (IOException ignored) {
                    parts.add(directory.relativize(file) + "|?");
                }
            });
        }
        parts.sort(null);
        return Hashing.strings(parts);
    }
}
