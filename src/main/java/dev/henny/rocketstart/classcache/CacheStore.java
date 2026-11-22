package dev.henny.rocketstart.classcache;

import dev.henny.rocketstart.classcache.CacheFile.Fingerprint;
import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.ToLongFunction;

/**
 * The cache directory: generation-numbered cache files (a mapped file cannot be replaced on Windows, so every save
 * writes a new generation and older ones are deleted on the next start) and the crash marker.
 */
final class CacheStore {
    private static final String PREFIX = "classes-";
    private static final String SUFFIX = ".bin";
    private static final String MARKER = "start.marker";

    final Path directory;
    private long lastGeneration;

    CacheStore(Path directory) {
        this.directory = directory;
    }

    /** Result of loading: the usable file or the reason why there is none. */
    record Loaded(CacheFile file, String reason) {}

    /**
     * Generations kept on disk. A pack whose mod set flips between starts (two jars with the same mod id, of which
     * Fabric picks either) then finds a matching cache for each variant instead of re-recording every other start.
     */
    private static final int KEEP = 4;

    /**
     * Opens the newest cache file whose key matches (or the newest one, to report the difference) and validates it
     * against the current fingerprints. Deletes generations beyond the newest {@link #KEEP} and leftover temporary
     * files.
     */
    Loaded load(byte[] keyDigest, List<String> keyLines, List<Fingerprint> fingerprints, ToLongFunction<String> hasher) {
        List<Path> files = generations();
        Path matching = null;
        for (Path file : files) {
            if (Arrays.equals(CacheFile.peekKey(file), keyDigest)) {
                matching = file;
                break;
            }
        }
        CacheFile opened = null;
        String reason = files.isEmpty() ? "noch kein Cache vorhanden" : null;
        List<Path> candidates = new ArrayList<>(files);
        if (matching != null) {
            candidates.remove(matching);
            candidates.add(0, matching);
        }
        int kept = 0;
        for (Path file : candidates) {
            if (opened == null) {
                try {
                    opened = CacheFile.open(file);
                    kept++;
                    continue;
                } catch (IOException | RuntimeException error) {
                    reason = "Cache-Datei unlesbar (" + error.getMessage() + ")";
                    deleteQuietly(file);
                    continue;
                }
            }
            if (kept < KEEP) {
                kept++;
                continue;
            }
            deleteQuietly(file);
        }
        cleanTemporaryFiles();
        if (opened == null) return new Loaded(null, reason);
        lastGeneration = Math.max(lastGeneration, opened.meta.generation);
        if (!Arrays.equals(opened.meta.keyDigest, keyDigest)) {
            return new Loaded(null, "Umgebung geändert (" + CacheKey.firstDifference(opened.meta.keyLines, keyLines) + ")");
        }
        String changed = CacheKey.check(opened.meta.fingerprints, fingerprints, hasher);
        if (changed != null) return new Loaded(null, changed);
        return new Loaded(opened, null);
    }

    /** Writes a new generation atomically and returns it opened. */
    CacheFile write(CacheFile.Meta meta, List<CacheEntry> entries) throws IOException {
        Files.createDirectories(directory);
        long generation = Math.max(lastGeneration, highestGeneration()) + 1;
        lastGeneration = generation;
        meta.generation = generation;
        Path target = directory.resolve(PREFIX + generation + SUFFIX);
        Path staged = directory.resolve(PREFIX + generation + ".tmp");
        try {
            CacheFile.write(staged, meta, entries);
            try {
                Files.move(staged, target, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException error) {
                Files.move(staged, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            deleteQuietly(staged);
        }
        return CacheFile.open(target);
    }

    /** Deletes every cache generation; only safe before one of them is mapped by this process. */
    void deleteAll() {
        for (Path file : generations()) deleteQuietly(file);
        cleanTemporaryFiles();
    }

    boolean markerExists() {
        return Files.exists(directory.resolve(MARKER));
    }

    void createMarker() {
        try {
            Files.createDirectories(directory);
            Files.writeString(directory.resolve(MARKER), "RocketStart: Start mit Klassen-Kühlhaus läuft\n");
        } catch (IOException | RuntimeException error) {
            ClassCache.LOGGER.debug("[RocketStart] Kühlhaus-Markierung nicht schreibbar", error);
        }
    }

    void deleteMarker() {
        deleteQuietly(directory.resolve(MARKER));
    }

    List<Path> generations() {
        List<Path> files = new ArrayList<>();
        if (!Files.isDirectory(directory)) return files;
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(directory, PREFIX + "*" + SUFFIX)) {
            for (Path file : stream) {
                if (generationOf(file) > 0) files.add(file);
            }
        } catch (IOException | RuntimeException ignored) {
            return files;
        }
        files.sort((a, b) -> Long.compare(generationOf(b), generationOf(a)));
        return files;
    }

    private long highestGeneration() {
        List<Path> files = generations();
        return files.isEmpty() ? 0 : generationOf(files.get(0));
    }

    static long generationOf(Path file) {
        String name = file.getFileName().toString();
        if (!name.startsWith(PREFIX) || !name.endsWith(SUFFIX)) return -1;
        try {
            return Long.parseLong(name.substring(PREFIX.length(), name.length() - SUFFIX.length()));
        } catch (NumberFormatException error) {
            return -1;
        }
    }

    private void cleanTemporaryFiles() {
        if (!Files.isDirectory(directory)) return;
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(directory, PREFIX + "*.tmp")) {
            for (Path file : stream) deleteQuietly(file);
        } catch (IOException | RuntimeException ignored) {
            // nothing to clean
        }
    }

    private static void deleteQuietly(Path file) {
        try {
            Files.deleteIfExists(file);
        } catch (IOException | RuntimeException ignored) {
            // still mapped by an earlier process or locked; retried on the next start
        }
    }
}
