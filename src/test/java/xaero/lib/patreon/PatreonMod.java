package xaero.lib.patreon;

import java.io.File;

/** Test double with the public fields of XaeroLib's PatreonMod. */
public class PatreonMod {
    public String fileLayoutID;
    public File modJar;
    public String currentVersion;
    public String latestVersion;
    public String md5;
    public Runnable onVersionIgnore;

    public PatreonMod(String fileLayoutID) {
        this.fileLayoutID = fileLayoutID;
    }
}
