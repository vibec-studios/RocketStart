package dev.henny.rocketstart;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;

class LaunchpadTest {
    private static final String HASH = "0123456789abcdef0123456789abcdef01234567";

    @Test
    void roundTripsTheVanillaIndexInOrder() throws IOException {
        byte[] index = index("minecraft/sounds/a.ogg", "minecraft/lang/de_de.json");
        byte[] stamp = Launchpad.digest(index);
        List<Launchpad.Entry> entries = Launchpad.parse(index);

        assertEquals(List.of(new Launchpad.Entry("minecraft/sounds/a.ogg", HASH),
                new Launchpad.Entry("minecraft/lang/de_de.json", HASH)), entries);
        assertEquals(entries, Launchpad.decode(Launchpad.encode(entries, stamp), stamp));
    }

    @Test
    void rejectsChangedSourceAndCorruptCache() throws IOException {
        byte[] index = index("minecraft/lang/de_de.json", "minecraft/lang/en_us.json");
        byte[] stamp = Launchpad.digest(index);
        byte[] cache = Launchpad.encode(Launchpad.parse(index), stamp);
        byte[] newStamp = Launchpad.digest(index("minecraft/lang/de_de.json", "minecraft/lang/fr_fr.json"));

        assertThrows(IOException.class, () -> Launchpad.decode(cache, newStamp));
        cache[cache.length - 6] ^= 1;
        assertThrows(IOException.class, () -> Launchpad.decode(cache, stamp));
    }

    private static byte[] index(String first, String second) {
        return """
                {"objects": {
                    "%s": {"hash": "%s", "size": 10},
                    "%s": {"hash": "%s", "size": 20}
                }}
                """.formatted(first, HASH, second, HASH).getBytes(StandardCharsets.UTF_8);
    }
}