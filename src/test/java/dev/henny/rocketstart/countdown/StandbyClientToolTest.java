package dev.henny.rocketstart.countdown;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

@Timeout(30)
class StandbyClientToolTest {
    @TempDir
    Path directory;

    @Test
    void toolSendsStatusAndGo() throws Exception {
        Path handshake = directory.resolve("standby.json");
        StandbyServer server = new StandbyServer(handshake, "c".repeat(64), 1L, reason -> {}, () -> 0L);
        server.start();
        try {
            StandbySession session = new StandbySession(server, List.of("--version", "v", "--username", "Platzhalter"));
            CompletableFuture<List<String>> started = CompletableFuture.supplyAsync(() -> {
                try {
                    return session.await(args -> args, false);
                } catch (InterruptedException error) {
                    throw new RuntimeException(error);
                }
            });
            StandbyClientTool.main(new String[] {"wait", handshake.toString(), "10"});
            StandbyClientTool.main(new String[] {"go", handshake.toString(), "--merge", "--", "--username", "Steve \"S\""});

            List<String> args = started.get(10, TimeUnit.SECONDS);
            assertEquals("Steve \"S\"", LaunchArgs.value(args, "username"));
            assertTrue(args.contains("v"));
            assertEquals(StandbyServer.Phase.STARTED, server.phase());
        } finally {
            server.terminate("Testende");
        }
    }
}
