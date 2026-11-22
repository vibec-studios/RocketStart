package dev.henny.rocketstart.countdown;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class HandshakeFileTest {
    @TempDir
    Path directory;

    @Test
    void writesAndReplacesAtomically() throws Exception {
        Path file = directory.resolve("neu").resolve("standby.json");
        HandshakeFile.write(file, content("loading", 1234));
        HandshakeFile.write(file, content("ready", 1234));

        Map<String, Object> read = HandshakeFile.read(file);
        assertEquals("ready", read.get("phase"));
        assertEquals(1234.0, read.get("port"));
        assertEquals("t".repeat(64), read.get("token"));
        try (Stream<Path> files = Files.list(file.getParent())) {
            assertEquals(List.of(file), files.toList(), "no temporary files may remain");
        }
    }

    @Test
    void restrictsTheFileToItsOwner() throws Exception {
        Path file = directory.resolve("standby.json");
        HandshakeFile.write(file, content("ready", 1));

        PosixFileAttributeView posix = Files.getFileAttributeView(file, PosixFileAttributeView.class);
        if (posix != null) {
            assertEquals(PosixFilePermissions.fromString("rw-------"), posix.readAttributes().permissions());
            return;
        }
        AclFileAttributeView acl = Files.getFileAttributeView(file, AclFileAttributeView.class);
        if (acl == null) return;
        List<AclEntry> entries = acl.getAcl();
        assertFalse(entries.isEmpty());
        for (AclEntry entry : entries) {
            assertEquals(acl.getOwner(), entry.principal(), "only the owner may have access");
            assertEquals(AclEntryType.ALLOW, entry.type());
        }
    }

    @Test
    void deleteQuietlyToleratesMissingFiles() {
        Path file = directory.resolve("fehlt.json");
        HandshakeFile.deleteQuietly(file);
        assertTrue(Files.notExists(file));
    }

    private static Map<String, Object> content(String phase, int port) {
        Map<String, Object> content = new LinkedHashMap<>();
        content.put("protocol", 1);
        content.put("pid", 42L);
        content.put("phase", phase);
        content.put("port", port);
        content.put("token", "t".repeat(64));
        return content;
    }
}
