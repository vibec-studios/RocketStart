package dev.henny.rocketstart.reload;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;

/**
 * Remembers that "menu first" broke an assumption for the current mod set. The marker is ignored (and
 * removed) as soon as the mod set changes. A pending file exists while the background reload runs; if a
 * start ends before it finished, the next start turns it into a marker.
 */
final class MenuFirstMarker {
    static final String DISABLED_FILE = "menu-first.disabled";
    static final String PENDING_FILE = "menu-first.pending";
    static final String INTERRUPTED = "vorheriger Start endete während des Hintergrund-Ladens";

    private final Path disabledFile;
    private final Path pendingFile;

    MenuFirstMarker(Path dir) {
        this.disabledFile = dir.resolve(DISABLED_FILE);
        this.pendingFile = dir.resolve(PENDING_FILE);
    }

    /** Returns why the feature is off for this mod set, or {@code null} if it may run. */
    String disabledReason(String fingerprint) throws IOException {
        if (Files.exists(pendingFile)) {
            disable(fingerprint, INTERRUPTED);
            Files.deleteIfExists(pendingFile);
        }
        if (!Files.isRegularFile(disabledFile)) return null;
        List<String> lines = Files.readAllLines(disabledFile, StandardCharsets.UTF_8);
        if (lines.size() >= 2 && lines.get(0).equals(fingerprint)) return lines.get(1);
        Files.deleteIfExists(disabledFile);
        return null;
    }

    void disable(String fingerprint, String reason) throws IOException {
        Files.createDirectories(disabledFile.getParent());
        Files.writeString(disabledFile, fingerprint + "\n" + reason.replace('\n', ' ') + "\n", StandardCharsets.UTF_8);
    }

    void pending(boolean pending) throws IOException {
        if (pending) {
            Files.createDirectories(pendingFile.getParent());
            Files.writeString(pendingFile, Long.toString(System.currentTimeMillis()), StandardCharsets.UTF_8);
        } else {
            Files.deleteIfExists(pendingFile);
        }
    }

    /** Order-independent hash of the loaded mods ("id@version"). */
    static String fingerprintOf(List<String> mods) throws NoSuchAlgorithmException {
        List<String> sorted = new ArrayList<>(mods);
        sorted.sort(null);
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        digest.update(String.join("\n", sorted).getBytes(StandardCharsets.UTF_8));
        return HexFormat.of().formatHex(digest.digest());
    }
}
