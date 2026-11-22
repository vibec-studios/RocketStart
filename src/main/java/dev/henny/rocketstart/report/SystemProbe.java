package dev.henny.rocketstart.report;

import java.io.IOException;
import java.io.InputStream;
import java.lang.management.ClassLoadingMXBean;
import java.lang.management.CompilationMXBean;
import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryUsage;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileStore;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.ModContainer;

/** Cheap environment probes for the start report. Everything except {@link #runtimeCounters()} runs off-thread. */
final class SystemProbe {
    private static final long MB = 1024L * 1024L;
    private static final List<String> RELEVANT_PREFIXES = List.of(
            "-Xmx", "-Xms", "-Xss", "-Xshare", "-XX:AOT", "-XX:SharedArchiveFile", "-XX:+AutoCreateSharedArchive",
            "-XX:ArchiveClassesAtExit", "-XX:+Use", "-XX:-Use", "-XX:TieredStopAtLevel", "-XX:+TieredCompilation",
            "-XX:-TieredCompilation", "-XX:CICompilerCount", "-XX:ActiveProcessorCount", "-XX:+AlwaysPreTouch",
            "-XX:MaxGCPauseMillis", "-XX:ParallelGCThreads", "-XX:ConcGCThreads", "-XX:MaxRAMPercentage",
            "-XX:InitialRAMPercentage", "-XX:+UnlockExperimentalVMOptions", "-XX:+UnlockDiagnosticVMOptions",
            "-XX:StartFlightRecording", "-javaagent", "-agentlib", "-agentpath", "-Drocketstart.", "-Drocketstar.",
            "-Dfabric.", "-Dmixin.");

    private SystemProbe() {}

    static Map<String, Object> versions() {
        Map<String, Object> versions = new LinkedHashMap<>();
        versions.put("minecraft", modVersion("minecraft"));
        versions.put("fabricLoader", modVersion("fabricloader"));
        versions.put("rocketstart", modVersion("rocketstart"));
        return versions;
    }

    private static String modVersion(String id) {
        return FabricLoader.getInstance().getModContainer(id)
                .map(mod -> mod.getMetadata().getVersion().getFriendlyString()).orElse(null);
    }

    static Map<String, Object> java() {
        Map<String, Object> java = new LinkedHashMap<>();
        java.put("vendor", System.getProperty("java.vendor"));
        java.put("version", System.getProperty("java.runtime.version", System.getProperty("java.version")));
        java.put("vm", System.getProperty("java.vm.name"));
        java.put("vmInfo", System.getProperty("java.vm.info"));
        return java;
    }

    static Map<String, Object> os() {
        Map<String, Object> os = new LinkedHashMap<>();
        os.put("name", System.getProperty("os.name"));
        os.put("version", System.getProperty("os.version"));
        os.put("arch", System.getProperty("os.arch"));
        return os;
    }

    static Map<String, Object> hardware() {
        Map<String, Object> hardware = new LinkedHashMap<>();
        hardware.put("cpu", cpuName());
        hardware.put("cores", Runtime.getRuntime().availableProcessors());
        hardware.put("maxHeapMb", Runtime.getRuntime().maxMemory() / MB);
        if (ManagementFactory.getOperatingSystemMXBean() instanceof com.sun.management.OperatingSystemMXBean os) {
            hardware.put("ramMb", os.getTotalMemorySize() / MB);
        }
        return hardware;
    }

    static Map<String, Object> mods() {
        int total = 0;
        int topLevel = 0;
        for (ModContainer mod : FabricLoader.getInstance().getAllMods()) {
            total++;
            if (mod.getContainingMod().isEmpty() && !"builtin".equals(mod.getMetadata().getType())) topLevel++;
        }
        Map<String, Object> mods = new LinkedHashMap<>();
        mods.put("total", total);
        mods.put("topLevel", topLevel);
        return mods;
    }

    static Map<String, Object> jvm() {
        List<String> arguments = ManagementFactory.getRuntimeMXBean().getInputArguments();
        return jvm(arguments, System.getProperty("java.vm.info", ""));
    }

    static Map<String, Object> jvm(List<String> arguments, String vmInfo) {
        List<String> relevant = new ArrayList<>();
        for (String argument : arguments) {
            for (String prefix : RELEVANT_PREFIXES) {
                if (argument.startsWith(prefix)) {
                    relevant.add(argument);
                    break;
                }
            }
        }
        Map<String, Object> aot = new LinkedHashMap<>();
        String cache = lastValue(arguments, "-XX:AOTCache=");
        aot.put("cache", cache);
        aot.put("cacheExists", cache == null ? null : Files.isRegularFile(Path.of(cache)));
        String mode = lastValue(arguments, "-XX:AOTMode=");
        aot.put("mode", mode);
        aot.put("recording", lastValue(arguments, "-XX:AOTCacheOutput=") != null || "record".equals(mode));
        // "sharing" is also reported for the JDK's default CDS archive, so it only proves that some archive is mapped.
        aot.put("sharingActive", vmInfo.contains("sharing"));

        Map<String, Object> jvm = new LinkedHashMap<>();
        jvm.put("xmx", lastValue(arguments, "-Xmx"));
        jvm.put("xms", lastValue(arguments, "-Xms"));
        jvm.put("aot", aot);
        jvm.put("arguments", relevant);
        return jvm;
    }

    private static String lastValue(List<String> arguments, String prefix) {
        String value = null;
        for (String argument : arguments) {
            if (argument.startsWith(prefix)) value = argument.substring(prefix.length());
        }
        return value;
    }

    static Map<String, Object> runtimeCounters() {
        Map<String, Object> runtime = new LinkedHashMap<>();
        runtime.put("uptimeMs", ManagementFactory.getRuntimeMXBean().getUptime());

        ClassLoadingMXBean classes = ManagementFactory.getClassLoadingMXBean();
        Map<String, Object> loading = new LinkedHashMap<>();
        loading.put("loaded", classes.getLoadedClassCount());
        loading.put("totalLoaded", classes.getTotalLoadedClassCount());
        loading.put("unloaded", classes.getUnloadedClassCount());
        runtime.put("classes", loading);

        long gcCount = 0;
        long gcMillis = 0;
        Map<String, Object> collectors = new LinkedHashMap<>();
        for (GarbageCollectorMXBean gc : ManagementFactory.getGarbageCollectorMXBeans()) {
            long count = Math.max(0, gc.getCollectionCount());
            long time = Math.max(0, gc.getCollectionTime());
            gcCount += count;
            gcMillis += time;
            collectors.put(gc.getName(), Map.of("count", count, "ms", time));
        }
        Map<String, Object> gc = new LinkedHashMap<>();
        gc.put("count", gcCount);
        gc.put("ms", gcMillis);
        gc.put("collectors", collectors);
        runtime.put("gc", gc);

        CompilationMXBean jit = ManagementFactory.getCompilationMXBean();
        if (jit != null) {
            Map<String, Object> compiler = new LinkedHashMap<>();
            compiler.put("name", jit.getName());
            compiler.put("ms", jit.isCompilationTimeMonitoringSupported() ? jit.getTotalCompilationTime() : null);
            runtime.put("jit", compiler);
        }

        MemoryUsage heap = ManagementFactory.getMemoryMXBean().getHeapMemoryUsage();
        runtime.put("heapUsedMb", heap.getUsed() / MB);
        runtime.put("heapCommittedMb", heap.getCommitted() / MB);
        return runtime;
    }

    static Map<String, Object> disk(Path gameDir) {
        Map<String, Object> disk = new LinkedHashMap<>();
        try {
            FileStore store = Files.getFileStore(gameDir);
            disk.put("fileSystem", store.type());
            disk.put("freeGb", store.getUsableSpace() / (MB * 1024L));
            String type = linuxDiskType(store.name());
            if (type != null) disk.put("type", type);
        } catch (IOException error) {
            disk.put("error", error.toString());
        }
        return disk;
    }

    /** Uses the kernel's rotational flag; other platforms would need slow external tools, so they are skipped. */
    private static String linuxDiskType(String device) {
        if (!System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("linux") || !device.startsWith("/dev/")) {
            return null;
        }
        try {
            Path block = Path.of("/sys/class/block").resolve(Path.of(device).getFileName().toString()).toRealPath();
            Path flag = block.resolve("queue/rotational");
            if (!Files.isRegularFile(flag)) flag = block.getParent().resolve("queue/rotational");
            if (!Files.isRegularFile(flag)) return null;
            return Files.readString(flag).trim().equals("0") ? "SSD" : "HDD";
        } catch (IOException | RuntimeException error) {
            return null;
        }
    }

    static String cpuName() {
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        String name = null;
        try {
            if (os.contains("win")) {
                name = registryValue(run("reg", "query", "HKLM\\HARDWARE\\DESCRIPTION\\System\\CentralProcessor\\0",
                        "/v", "ProcessorNameString"), "ProcessorNameString");
                if (name == null) name = System.getenv("PROCESSOR_IDENTIFIER");
            } else if (os.contains("mac")) {
                name = run("sysctl", "-n", "machdep.cpu.brand_string");
            } else {
                name = cpuInfoModel(Files.readString(Path.of("/proc/cpuinfo")));
            }
        } catch (IOException | RuntimeException error) {
            StartReport.LOGGER.debug("[RocketStart] CPU-Name nicht ermittelbar", error);
        }
        return name == null || name.isBlank() ? null : name.trim();
    }

    static String registryValue(String output, String key) {
        if (output == null) return null;
        for (String line : output.split("\\R")) {
            String trimmed = line.trim();
            if (!trimmed.startsWith(key)) continue;
            int type = trimmed.indexOf("REG_SZ");
            if (type >= 0) return trimmed.substring(type + "REG_SZ".length()).trim();
        }
        return null;
    }

    static String cpuInfoModel(String cpuinfo) {
        for (String line : cpuinfo.split("\\R")) {
            int colon = line.indexOf(':');
            if (colon < 0) continue;
            String key = line.substring(0, colon).trim();
            if (key.equals("model name") || key.equals("Hardware") || key.equals("Processor")) {
                return line.substring(colon + 1).trim();
            }
        }
        return null;
    }

    private static String run(String... command) throws IOException {
        Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
        try (InputStream in = process.getInputStream()) {
            process.getOutputStream().close();
            // The output is a single short line, far below the pipe buffer, so waiting first cannot dead-lock.
            if (!process.waitFor(2, TimeUnit.SECONDS) || process.exitValue() != 0) return null;
            return new String(in.readNBytes(16 * 1024), StandardCharsets.UTF_8).trim();
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            return null;
        } finally {
            process.destroy();
        }
    }
}
