package dev.henny.rocketstart.reload;

import static dev.henny.rocketstart.reload.MenuFirstPlan.Kind.MENU;
import static dev.henny.rocketstart.reload.MenuFirstPlan.Kind.UNKNOWN;
import static dev.henny.rocketstart.reload.MenuFirstPlan.Kind.WORLD;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class MenuFirstPlanTest {
    private record Fake(String name, MenuFirstPlan.Kind kind) {}

    private static Fake menu(String name) {
        return new Fake(name, MENU);
    }

    private static Fake world(String name) {
        return new Fake(name, WORLD);
    }

    private static Fake mod(String name) {
        return new Fake(name, UNKNOWN);
    }

    private static MenuFirstPlan.Result<Fake> plan(Fake... listeners) {
        return MenuFirstPlan.partition(List.of(listeners), Fake::kind);
    }

    private static List<String> names(List<Fake> listeners) {
        var names = new ArrayList<String>();
        for (Fake listener : listeners) names.add(listener.name());
        return names;
    }

    @Test
    void vanilla26_3OrderDefersModelsAndItsDependents() {
        var result = plan(menu("Language"), menu("Texture"), menu("Shader"), menu("Sound"), menu("Atlas"),
                menu("Font"), menu("Grass"), menu("Foliage"), menu("DryFoliage"), world("Models"),
                world("Equipment"), world("Paletted"), world("EntityRenderers"), world("BlockEntityRenderers"),
                world("Particles"), menu("GameRenderer"), mod("MoreCulling"), menu("LevelExtractor"),
                menu("Clouds"), menu("GpuWarnlist"), menu("Notifications"), menu("Splash"), menu("Waypoints"),
                mod("Continuity"), mod("ImmediatelyFast"));

        assertTrue(result.defers());
        assertEquals(List.of("Language", "Texture", "Shader", "Sound", "Atlas", "Font", "Grass", "Foliage",
                "DryFoliage", "GameRenderer", "LevelExtractor", "Clouds", "GpuWarnlist", "Notifications", "Splash",
                "Waypoints"), names(result.essential()));
        assertEquals(List.of("Models", "Equipment", "Paletted", "EntityRenderers", "BlockEntityRenderers",
                "Particles", "MoreCulling", "Continuity", "ImmediatelyFast"), names(result.deferred()));
    }

    @Test
    void modListenersBeforeTheFirstWorldListenerStayEssential() {
        var result = plan(menu("Texture"), mod("EarlyMod"), menu("Atlas"), mod("AfterAtlas"), world("Models"), mod("Late"));

        assertEquals(List.of("Texture", "EarlyMod", "Atlas", "AfterAtlas"), names(result.essential()));
        assertEquals(List.of("Models", "Late"), names(result.deferred()));
    }

    @Test
    void knownMenuListenersAfterModelsStayEssentialButModsDoNot() {
        var result = plan(menu("Atlas"), world("Models"), mod("ModA"), menu("Splash"), mod("ModB"), world("Particles"));

        assertEquals(List.of("Atlas", "Splash"), names(result.essential()));
        assertEquals(List.of("Models", "ModA", "ModB", "Particles"), names(result.deferred()));
    }

    @Test
    void nothingIsDeferredWithoutAWorldListener() {
        var result = plan(menu("Texture"), mod("Mod"), menu("Font"));

        assertFalse(result.defers());
        assertTrue(result.deferred().isEmpty());
        assertEquals(List.of("Texture", "Mod", "Font"), names(result.essential()));
    }

    @Test
    void doesNotSplitWhenNothingWouldBeLeftForTheMenu() {
        var result = plan(world("Models"), mod("Mod"));

        assertFalse(result.defers());
    }

    @Test
    void everyListenerEndsUpExactlyOnce() {
        var input = List.of(menu("A"), mod("B"), world("C"), menu("D"), mod("E"), world("F"), mod("G"));
        var result = MenuFirstPlan.partition(input, Fake::kind);

        assertEquals(input.size(), result.essential().size() + result.deferred().size());
        var all = new ArrayList<Fake>(result.essential());
        all.addAll(result.deferred());
        assertTrue(all.containsAll(input));
    }
}
