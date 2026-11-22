package dev.henny.rocketstart;

/** Version switch for {@code GLX._getCpuInfo()}, which only exists up to 26.2. */
public final class GlxCpuInfo {
    private GlxCpuInfo() {}

    /** Starts the background computation where the method exists. */
    public static void prefetch() {
        //? if <26.3 {
        /*CpuInfoPrefetch.start(com.mojang.blaze3d.platform.GLX::_getCpuInfo);
        *///?}
    }
}
