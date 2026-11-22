package xaero.lib.patreon;

import java.util.ArrayList;
import java.util.HashMap;

/** Test double with the static API of XaeroLib's Patreon. */
public class Patreon {
    private static final HashMap<String, Object> MODS = new HashMap<>();
    private static final ArrayList<Object> OUTDATED = new ArrayList<>();

    public static HashMap<String, Object> getMods() {
        return MODS;
    }

    public static ArrayList<Object> getOutdatedMods() {
        return OUTDATED;
    }

    public static void addOutdatedMod(Object mod) {
        synchronized (OUTDATED) {
            OUTDATED.add(mod);
        }
    }

    public static void reset() {
        MODS.clear();
        OUTDATED.clear();
    }
}
