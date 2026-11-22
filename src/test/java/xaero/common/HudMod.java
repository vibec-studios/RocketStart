package xaero.common;

import java.io.File;
import xaero.lib.patreon.Patreon;
import xaero.lib.patreon.PatreonMod;

/** Test double shaped like Xaero's Minimap HudMod (26.6.x). */
public abstract class HudMod {
    private File modJAR = new File("xaerominimap.jar");
    private boolean isOutdated;
    private String latestVersion;
    private String latestVersionMD5;
    private int newestUpdateID;
    public int ignoredUpdate = -1;

    protected abstract String getFileLayoutID();

    public String getVersionID() {
        return "26.2_26.6.2";
    }

    public File getModJAR() {
        return modJAR;
    }

    public boolean isOutdated() {
        return isOutdated;
    }

    public void setOutdated(boolean outdated) {
        isOutdated = outdated;
    }

    public String getLatestVersion() {
        return latestVersion;
    }

    public String getLatestVersionMD5() {
        return latestVersionMD5;
    }

    public PatreonMod getPatreon() {
        return (PatreonMod) Patreon.getMods().get(getFileLayoutID());
    }

    /** What Internet.checkModVersion leaves behind when a newer version exists. */
    public void simulateUpdate(int id, String version, String md5) {
        newestUpdateID = id;
        latestVersion = version;
        latestVersionMD5 = md5;
        isOutdated = true;
    }

    public void loadLater() {
        if (isOutdated) {
            PatreonMod patreon = getPatreon();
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
