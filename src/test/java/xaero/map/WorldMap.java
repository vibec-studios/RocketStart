package xaero.map;

import java.io.File;
import xaero.lib.patreon.Patreon;
import xaero.lib.patreon.PatreonMod;

/** Test double shaped like Xaero's World Map main class (1.47.x). */
public abstract class WorldMap {
    public static int newestUpdateID;
    public static boolean isOutdated;
    public static String latestVersion;
    public static String latestVersionMD5;
    public static File modJAR = new File("xaeroworldmap.jar");
    public int ignoredUpdate = -1;

    protected abstract String getFileLayoutID();

    public String getVersionID() {
        return "26.2_1.47.2";
    }

    public void loadLater() {
        if (isOutdated) {
            PatreonMod patreon = (PatreonMod) Patreon.getMods().get(getFileLayoutID());
            if (patreon != null) {
                patreon.modJar = modJAR;
                patreon.currentVersion = getVersionID();
                patreon.latestVersion = latestVersion;
                patreon.md5 = latestVersionMD5;
                patreon.onVersionIgnore = () -> ignoredUpdate = newestUpdateID;
                Patreon.addOutdatedMod(patreon);
            }
        }
    }
}
