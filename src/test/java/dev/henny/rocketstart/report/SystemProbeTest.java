package dev.henny.rocketstart.report;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class SystemProbeTest {
    @Test
    void picksStartupRelevantJvmArguments() {
        Map<String, Object> jvm = SystemProbe.jvm(List.of("-Xms512m", "-Xmx8G", "-Xmx12G", "-XX:AOTCache=does-not-exist.aot",
                "-XX:+UseZGC", "-Dlog4j.configurationFile=C:/secret/log4j.xml", "-Drocketstart.report=true",
                "-XX:HeapDumpPath=dump"), "mixed mode, sharing");

        assertEquals("12G", jvm.get("xmx"));
        assertEquals("512m", jvm.get("xms"));
        assertEquals(List.of("-Xms512m", "-Xmx8G", "-Xmx12G", "-XX:AOTCache=does-not-exist.aot", "-XX:+UseZGC",
                "-Drocketstart.report=true"), jvm.get("arguments"));
        Map<?, ?> aot = (Map<?, ?>) jvm.get("aot");
        assertEquals("does-not-exist.aot", aot.get("cache"));
        assertEquals(false, aot.get("cacheExists"));
        assertEquals(false, aot.get("recording"));
        assertEquals(true, aot.get("sharingActive"));
    }

    @Test
    void detectsAotTraining() {
        Map<?, ?> aot = (Map<?, ?>) SystemProbe.jvm(List.of("-XX:AOTCacheOutput=app.aot"), "mixed mode").get("aot");
        assertEquals(true, aot.get("recording"));
        assertNull(aot.get("cache"));
        assertEquals(false, aot.get("sharingActive"));
    }

    @Test
    void parsesCpuNames() {
        String reg = """

                HKEY_LOCAL_MACHINE\\HARDWARE\\DESCRIPTION\\System\\CentralProcessor\\0
                    ProcessorNameString    REG_SZ    12th Gen Intel(R) Core(TM) i5-12600K

                """;
        assertEquals("12th Gen Intel(R) Core(TM) i5-12600K", SystemProbe.registryValue(reg, "ProcessorNameString"));
        assertEquals("AMD Ryzen 7 7800X3D 8-Core Processor",
                SystemProbe.cpuInfoModel("processor\t: 0\nvendor_id\t: AuthenticAMD\nmodel name\t: AMD Ryzen 7 7800X3D 8-Core Processor\n"));
        assertNull(SystemProbe.registryValue("ERROR", "ProcessorNameString"));
    }

    @Test
    void probesHostWithoutFailing(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir) {
        Map<String, Object> hardware = SystemProbe.hardware();
        Map<String, Object> disk = SystemProbe.disk(dir);
        System.out.println("hardware=" + hardware + " disk=" + disk);
        assertTrue((Integer) hardware.get("cores") > 0);
        assertTrue(disk.containsKey("fileSystem"));
    }

    @Test
    void runtimeCountersAreCheapAndComplete() {
        Map<String, Object> runtime = SystemProbe.runtimeCounters();
        assertTrue(((Map<?, ?>) runtime.get("classes")).get("loaded") instanceof Integer);
        assertTrue(runtime.containsKey("gc"));
    }
}
