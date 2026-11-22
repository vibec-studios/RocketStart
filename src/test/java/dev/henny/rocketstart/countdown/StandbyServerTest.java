package dev.henny.rocketstart.countdown;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.ConnectException;
import java.net.InetAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import joptsimple.OptionException;
import joptsimple.OptionParser;
import joptsimple.OptionSet;
import joptsimple.OptionSpec;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

@Timeout(30)
class StandbyServerTest {
    private static final String TOKEN = "a".repeat(64);

    @TempDir
    Path directory;

    private Path handshake;
    private StandbyServer server;
    private final LinkedBlockingQueue<String> exits = new LinkedBlockingQueue<>();
    private List<String> standbyArgs;

    // Mirrors the vanilla options that matter here.
    private final OptionParser parser = new OptionParser();
    private final OptionSpec<String> username = parser.accepts("username").withRequiredArg().defaultsTo("Player");
    private final OptionSpec<String> accessToken = parser.accepts("accessToken").withRequiredArg().required();
    private final OptionSpec<String> version = parser.accepts("version").withRequiredArg().required();
    private final OptionSpec<Integer> width = parser.accepts("width").withRequiredArg().ofType(Integer.class).defaultsTo(854);
    private final OptionSpec<File> gameDir = parser.accepts("gameDir").withRequiredArg().ofType(File.class);

    @BeforeEach
    void start() throws IOException {
        parser.allowsUnrecognizedOptions();
        parser.nonOptions();
        handshake = directory.resolve("standby.json");
        standbyArgs = List.of("--username", "Platzhalter", "--version", "fabric-26.2",
                "--gameDir", directory.toString(), "--accessToken", "FabricMC", "--versionType", "Fabric");
        server = new StandbyServer(handshake, TOKEN, 4711L, exits::add, () -> 1000L);
        server.start();
    }

    @AfterEach
    void stop() {
        server.terminate("Testende");
    }

    @Test
    void reportsLoadingThenReady() throws Exception {
        Map<String, Object> file = HandshakeFile.read(handshake);
        assertEquals("loading", file.get("phase"));
        assertEquals(4711.0, file.get("pid"));
        assertEquals(TOKEN, file.get("token"));
        assertEquals((double) server.port(), file.get("port"));

        try (Client client = new Client()) {
            assertEquals("loading", client.request(request("status", null)).get("phase"));
            server.markReady();
            Map<String, Object> status = client.request(request("status", null));
            assertEquals("ready", status.get("phase"));
            assertEquals(1000.0, status.get("readyAfterMs"));
        }
        assertEquals("ready", HandshakeFile.read(handshake).get("phase"));
    }

    @Test
    void refusesWrongTokens() throws Exception {
        try (Client client = new Client()) {
            Map<String, Object> reply = client.request("{\"token\":\"" + "b".repeat(64) + "\",\"action\":\"status\"}");
            assertEquals(false, reply.get("ok"));
            assertEquals("unauthorized", reply.get("error"));
            assertNull(client.readLine(), "connection must be closed");
        }
        try (Client client = new Client()) {
            assertEquals("bad_request", client.request("{nonsense").get("error"));
        }
    }

    @Test
    void earlySignalReplacesTheArgumentsOnceReady() throws Exception {
        CompletableFuture<Map<String, Object>> reply = CompletableFuture.supplyAsync(() -> {
            try (Client client = new Client()) {
                return client.request(request("go", "[\"--username\",\"Steve\",\"--accessToken\",\"echt\",\"--width\",\"1920\"]"));
            } catch (IOException error) {
                throw new RuntimeException(error);
            }
        });
        waitUntil(server::hasPendingGo);

        StandbySession session = new StandbySession(server, standbyArgs);
        OptionSet options = session.await(this::parse, false);

        assertEquals("Steve", options.valueOf(username));
        assertEquals("echt", options.valueOf(accessToken));
        assertEquals("fabric-26.2", options.valueOf(version));
        assertEquals(1920, options.valueOf(width));
        assertEquals(directory.toFile(), options.valueOf(gameDir));
        assertTrue(session.earlyGo());
        assertEquals(0L, session.waitMs());

        Map<String, Object> answer = reply.get(10, TimeUnit.SECONDS);
        assertEquals(true, answer.get("ok"));
        assertEquals("started", answer.get("phase"));

        Map<String, Object> file = HandshakeFile.read(handshake);
        assertEquals("started", file.get("phase"));
        assertFalse(file.containsKey("token"));
        assertThrows(ConnectException.class, () -> new Socket(InetAddress.getLoopbackAddress(), server.port()).close());
        assertFalse(server.terminate("zu spät"), "a started game must not be ended");
        assertTrue(exits.isEmpty());
    }

    @Test
    void rejectedSignalsKeepTheInstanceWaiting() throws Exception {
        StandbySession session = new StandbySession(server, standbyArgs);
        CompletableFuture<OptionSet> started = CompletableFuture.supplyAsync(() -> {
            try {
                return session.await(this::parse, false);
            } catch (InterruptedException error) {
                throw new RuntimeException(error);
            }
        });
        waitUntil(() -> server.phase() == StandbyServer.Phase.READY);

        try (Client client = new Client()) {
            Map<String, Object> invalid = client.request(request("go", "[\"--accessToken\",\"geheim\",\"--username\"]"));
            assertEquals("invalid_args", invalid.get("error"));
            assertEquals("username", invalid.get("detail"));

            Map<String, Object> mismatch = client.request(request("go", "[\"--version\",\"anders\"]"));
            assertEquals("mismatch", mismatch.get("error"));
            assertEquals("version", mismatch.get("detail"));
            assertFalse(started.isDone());

            Map<String, Object> ok = client.request("{\"token\":\"" + TOKEN + "\",\"action\":\"go\",\"mode\":\"merge\","
                    + "\"args\":[\"--username\",\"Alex\"]}");
            assertEquals(true, ok.get("ok"));
        }
        OptionSet options = started.get(10, TimeUnit.SECONDS);
        assertEquals("Alex", options.valueOf(username));
        assertEquals("FabricMC", options.valueOf(accessToken));
        assertEquals(2, session.rejected());
        assertEquals(StandbyProtocol.Mode.MERGE, session.mode());
        assertFalse(session.earlyGo());
        assertTrue(session.waitMs() >= 0);
        assertTrue(session.takeResolvedArgs().contains("Alex"));
        assertTrue(session.takeResolvedArgs().isEmpty(), "arguments are handed out once");
    }

    @Test
    void abortEndsTheWaitingInstance() throws Exception {
        try (Client client = new Client()) {
            Map<String, Object> reply = client.request(request("abort", null));
            assertEquals(true, reply.get("ok"));
            assertEquals("closed", reply.get("phase"));
        }
        assertEquals("Abbruch durch den Launcher", exits.poll(10, TimeUnit.SECONDS));
        assertTrue(Files.notExists(handshake));
    }

    @Test
    void losingTheAttachedLauncherEndsTheInstance() throws Exception {
        try (Client client = new Client()) {
            assertEquals("loading", client.request(request("attach", null)).get("phase"));
            assertEquals("loading", client.request(request("status", null)).get("phase"));
        }
        assertEquals("Launcher-Verbindung getrennt", exits.poll(10, TimeUnit.SECONDS));
    }

    @Test
    void plainConnectionsMayCloseWithoutEffect() throws Exception {
        try (Client client = new Client()) {
            client.request(request("status", null));
        }
        Thread.sleep(200);
        assertTrue(exits.isEmpty());
        assertEquals(StandbyServer.Phase.LOADING, server.phase());
    }

    @Test
    void limitsLineLength() throws Exception {
        try (Client client = new Client()) {
            // Exactly as many bytes as the server reads before refusing, so the close stays graceful.
            client.out.write(new byte[StandbyProtocol.MAX_LINE_BYTES + 1]);
            client.out.flush();
            assertEquals("bad_request", StandbyProtocol.readObject(client.readLine()).get("error"));
        }
    }

    private OptionSet parse(List<String> args) throws Countdown.Rejection {
        try {
            return parser.parse(args.toArray(String[]::new));
        } catch (OptionException invalid) {
            throw new Countdown.Rejection("invalid_args", String.join(",", invalid.options()));
        }
    }

    private static String request(String action, String args) {
        return "{\"token\":\"" + TOKEN + "\",\"action\":\"" + action + "\"" + (args == null ? "" : ",\"args\":" + args) + "}";
    }

    private static void waitUntil(java.util.function.BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() > deadline) throw new AssertionError("Bedingung nicht erreicht");
            Thread.sleep(10);
        }
    }

    private final class Client implements AutoCloseable {
        final Socket socket = new Socket(InetAddress.getLoopbackAddress(), server.port());
        final OutputStream out = socket.getOutputStream();
        final BufferedReader in = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));

        Client() throws IOException {}

        Map<String, Object> request(String line) throws IOException {
            out.write((line + "\n").getBytes(StandardCharsets.UTF_8));
            out.flush();
            String reply = readLine();
            if (reply == null) throw new IOException("keine Antwort");
            return StandbyProtocol.readObject(reply);
        }

        String readLine() throws IOException {
            try {
                return in.readLine();
            } catch (java.net.SocketException reset) {
                return null;
            }
        }

        @Override
        public void close() throws IOException {
            socket.close();
        }
    }
}
