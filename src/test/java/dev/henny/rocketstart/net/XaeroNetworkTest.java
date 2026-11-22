package dev.henny.rocketstart.net;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import xaero.common.HudMod;
import xaero.lib.patreon.Patreon;
import xaero.lib.patreon.PatreonMod;
import xaero.map.WorldMap;

class XaeroNetworkTest {
    static final class Minimap extends HudMod {
        @Override
        protected String getFileLayoutID() {
            return "minimap_fabric";
        }
    }

    static final class FullscreenMap extends WorldMap {
        @Override
        protected String getFileLayoutID() {
            return "worldmap_fabric";
        }
    }

    @AfterEach
    void reset() {
        Patreon.reset();
        WorldMap.isOutdated = false;
    }

    @Test
    void replaysMinimapRegistrationLikeLoadLater() throws Exception {
        Minimap original = new Minimap();
        Minimap deferred = new Minimap();
        Patreon.getMods().put("minimap_fabric", new PatreonMod("minimap_fabric"));

        XaeroNetwork.Step registration = XaeroNetwork.minimapRegistration(deferred);
        registration.run();
        assertTrue(Patreon.getOutdatedMods().isEmpty(), "up to date: nothing to register");

        original.simulateUpdate(7, "26.7.0", "abc");
        original.loadLater();
        PatreonMod expected = (PatreonMod) Patreon.getOutdatedMods().remove(0);
        String expectedVersion = expected.currentVersion;
        String expectedLatest = expected.latestVersion;

        deferred.simulateUpdate(7, "26.7.0", "abc");
        registration.run();
        PatreonMod replayed = (PatreonMod) Patreon.getOutdatedMods().get(0);
        assertSame(deferred.getModJAR(), replayed.modJar);
        assertEquals(expectedVersion, replayed.currentVersion);
        assertEquals(expectedLatest, replayed.latestVersion);
        assertEquals("abc", replayed.md5);
        replayed.onVersionIgnore.run();
        assertEquals(7, deferred.ignoredUpdate);
    }

    @Test
    void replaysWorldMapRegistrationLikeLoadLater() throws Exception {
        FullscreenMap map = new FullscreenMap();
        Patreon.getMods().put("worldmap_fabric", new PatreonMod("worldmap_fabric"));
        XaeroNetwork.Step registration = XaeroNetwork.worldMapRegistration(map);

        WorldMap.isOutdated = true;
        WorldMap.newestUpdateID = 3;
        WorldMap.latestVersion = "1.48.0";
        WorldMap.latestVersionMD5 = "def";
        registration.run();

        PatreonMod replayed = (PatreonMod) Patreon.getOutdatedMods().get(0);
        assertEquals("26.2_1.47.2", replayed.currentVersion);
        assertEquals("1.48.0", replayed.latestVersion);
        assertEquals("def", replayed.md5);
        assertSame(WorldMap.modJAR, replayed.modJar);
        replayed.onVersionIgnore.run();
        assertEquals(3, map.ignoredUpdate);
    }

    @Test
    void refusesUnknownShapes() {
        assertThrows(ReflectiveOperationException.class, () -> XaeroNetwork.minimapRegistration(new Object()));
        assertThrows(ReflectiveOperationException.class, () -> XaeroNetwork.worldMapRegistration(new Minimap()));
    }
}
