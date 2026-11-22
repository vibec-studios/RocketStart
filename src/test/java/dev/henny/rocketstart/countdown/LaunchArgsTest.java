package dev.henny.rocketstart.countdown;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class LaunchArgsTest {
    private static final String GAME_DIR = Path.of("instanz", "minecraft").toAbsolutePath().toString();
    // As Fabric hands them to Main.main during the pre-start.
    private static final List<String> STANDBY = List.of(
            "--username", "Platzhalter", "--version", "fabric-26.2", "--gameDir", GAME_DIR,
            "--assetsDir", "C:/assets", "--assetIndex", "30", "--accessToken", "FabricMC",
            "--versionType", "Fabric", "--width", "854", "--height", "480");

    @Test
    void replaceUsesTheSignalArgumentsWithFabricDefaults() throws Exception {
        List<String> go = List.of("--username", "Steve", "--uuid", "0123", "--accessToken", "real",
                "--userType", "msa", "--version", "fabric-26.2", "--gameDir", GAME_DIR, "--versionType", "release",
                "--assetsDir", "C:/assets", "--assetIndex", "30", "--quickPlayMultiplayer", "example.org");
        Map<String, String> result = LaunchArgs.optionMap(LaunchArgs.resolve(STANDBY, go, StandbyProtocol.Mode.REPLACE));

        assertEquals("Steve", result.get("username"));
        assertEquals("real", result.get("accessToken"));
        assertEquals("Fabric", result.get("versionType"));
        assertEquals("example.org", result.get("quickPlayMultiplayer"));
        assertFalse(result.containsKey("width"), "replace must not keep pre-start options");
    }

    @Test
    void replaceFillsWhatFabricWouldAdd() throws Exception {
        List<String> resolved = LaunchArgs.resolve(STANDBY, List.of("--username", "Steve"), StandbyProtocol.Mode.REPLACE);
        assertEquals("FabricMC", LaunchArgs.value(resolved, "accessToken"));
        assertEquals("fabric-26.2", LaunchArgs.value(resolved, "version"));
        assertEquals(GAME_DIR, LaunchArgs.value(resolved, "gameDir"));
        assertEquals("Fabric", LaunchArgs.value(resolved, "versionType"));
    }

    @Test
    void appliesFabricVersionTypeRule() {
        assertEquals("Fabric", LaunchArgs.fabricVersionType("release"));
        assertEquals("Fabric", LaunchArgs.fabricVersionType("RELEASE"));
        assertEquals("snapshot/Fabric", LaunchArgs.fabricVersionType("snapshot"));
        assertEquals("snapshot/Fabric", LaunchArgs.fabricVersionType("snapshot/Fabric"));
        assertEquals("Fabric", LaunchArgs.fabricVersionType(null));
    }

    @Test
    void mergeOverridesOnlyTheSentOptions() throws Exception {
        List<String> go = List.of("--username", "Steve", "--accessToken=real", "--width", "1920", "--fullscreen");
        List<String> resolved = LaunchArgs.resolve(STANDBY, go, StandbyProtocol.Mode.MERGE);
        Map<String, String> result = LaunchArgs.optionMap(resolved);

        assertEquals("Steve", result.get("username"));
        assertEquals("real", result.get("accessToken"));
        assertEquals("1920", result.get("width"));
        assertEquals("480", result.get("height"));
        assertEquals("C:/assets", result.get("assetsDir"));
        assertEquals("Fabric", result.get("versionType"));
        assertEquals("", result.get("fullscreen"));
        assertEquals(1, resolved.stream().filter("--username"::equals).count());
        assertFalse(resolved.contains("Platzhalter"));
    }

    @Test
    void mergeWithoutArgumentsKeepsThePreStart() throws Exception {
        assertEquals(STANDBY, LaunchArgs.resolve(STANDBY, List.of(), StandbyProtocol.Mode.MERGE));
    }

    @Test
    void rejectsValuesThatWereAlreadyConsumed() {
        LaunchArgs.Mismatch mismatch = assertThrows(LaunchArgs.Mismatch.class, () -> LaunchArgs.resolve(STANDBY,
                List.of("--gameDir", "D:/anders", "--version", "fabric-26.3", "--accessToken", "geheim"),
                StandbyProtocol.Mode.REPLACE));
        assertEquals(List.of("gameDir", "version"), mismatch.keys());
        assertFalse(mismatch.getMessage().contains("anders"));
        assertFalse(mismatch.getMessage().contains("geheim"));
    }

    @Test
    void acceptsEquivalentGameDirSpelling() throws Exception {
        String spelled = Path.of("instanz", ".", "minecraft").toString();
        List<String> resolved = LaunchArgs.resolve(STANDBY, List.of("--gameDir", spelled), StandbyProtocol.Mode.REPLACE);
        assertEquals(spelled, LaunchArgs.value(resolved, "gameDir"));
    }

    @Test
    void readsOptionForms() {
        List<String> args = List.of("--demo", "", "--a", "1", "--b=2", "--flag", "--a", "3", "extra");
        assertEquals("3", LaunchArgs.value(args, "a"));
        assertEquals("2", LaunchArgs.value(args, "b"));
        assertEquals("", LaunchArgs.value(args, "demo"));
        assertNull(LaunchArgs.value(args, "flag"));
        assertNull(LaunchArgs.value(args, "missing"));
        assertTrue(LaunchArgs.keys(args).contains("flag"));
        assertEquals(List.of("--demo", "", "--b=2", "--flag", "extra"), LaunchArgs.without(args, "a"));
        assertEquals(List.of("--b", "9", "--demo", "", "--a", "1", "--flag", "--a", "3", "extra"),
                LaunchArgs.withValue(args, "b", "9"));
    }
}
