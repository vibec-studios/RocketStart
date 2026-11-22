package dev.henny.rocketstart.net;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.Socket;
import java.net.SocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class GuardedProxySelectorTest {
    private final List<URI> delegated = new CopyOnWriteArrayList<>();
    private final List<String> warnings = new CopyOnWriteArrayList<>();
    private final AtomicBoolean active = new AtomicBoolean(true);
    private final NetworkLog log = new NetworkLog((host, caller) -> warnings.add(host + " " + caller));
    private ProxySelector previous;
    private HttpServer server;
    private URI uri;

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", exchange -> {
            byte[] body = "ok".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        uri = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/version");
        previous = ProxySelector.getDefault();
        ProxySelector.setDefault(new GuardedProxySelector(new ProxySelector() {
            @Override
            public List<Proxy> select(URI target) {
                delegated.add(target);
                return List.of(Proxy.NO_PROXY);
            }

            @Override
            public void connectFailed(URI target, SocketAddress address, IOException error) {}
        }, Thread.currentThread(), active::get, log));
    }

    @AfterEach
    void stop() {
        ProxySelector.setDefault(previous);
        server.stop(0);
    }

    @Test
    void countsHttpUrlConnectionFromWatchedThread() throws Exception {
        urlConnection();

        Map<String, Object> host = onlyHost();
        assertEquals("127.0.0.1", host.get("host"));
        assertEquals(1, host.get("requests"));
        assertEquals(0, host.get("socketConnects"), "HttpURLConnection opens its socket without a second lookup");
        String caller = ((List<?>) host.get("callers")).get(0).toString();
        assertTrue(caller.startsWith(GuardedProxySelectorTest.class.getName() + "."), caller);
        assertEquals(1, warnings.size());
        assertTrue(delegated.stream().anyMatch(target -> target.getScheme().equals("http")), "lookup is delegated");
    }

    @Test
    void countsHttpsUrlConnection() throws Exception {
        URI https = URI.create("https://127.0.0.1:" + server.getAddress().getPort() + "/version");
        HttpURLConnection connection = (HttpURLConnection) https.toURL().openConnection();
        connection.setConnectTimeout(2000);
        connection.setReadTimeout(300);
        try {
            connection.getResponseCode();
        } catch (IOException expected) {
            // The test server does not speak TLS; the lookup happens before the handshake.
        } finally {
            connection.disconnect();
        }
        Map<String, Object> host = onlyHost();
        assertEquals(1, host.get("requests"));
        // The TLS socket is created without an explicit proxy, so the JDK looks it up again as socket://.
        assertTrue((Integer) host.get("socketConnects") <= 1);
        assertEquals(1, warnings.size());
    }

    @Test
    void countsHttpClientCreatedAfterInstall() throws Exception {
        HttpClient client = HttpClient.newHttpClient();
        assertEquals(200, client.send(HttpRequest.newBuilder(uri).build(), HttpResponse.BodyHandlers.ofString()).statusCode());

        Map<String, Object> host = onlyHost();
        assertEquals(1, host.get("requests"));
        assertEquals(1, warnings.size());
    }

    @Test
    void countsPlainSockets() throws Exception {
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress("127.0.0.1", server.getAddress().getPort()), 2000);
        }
        assertEquals(1, onlyHost().get("socketConnects"));
    }

    @Test
    void ignoresOtherThreadsAndInactivePhase() throws Exception {
        Thread other = new Thread(() -> {
            try {
                urlConnection();
            } catch (IOException error) {
                throw new RuntimeException(error);
            }
        });
        other.start();
        other.join();
        active.set(false);
        urlConnection();

        assertTrue(log.snapshot().isEmpty());
        assertTrue(warnings.isEmpty());
        assertTrue(delegated.size() >= 2, "lookups are still delegated");
    }

    @Test
    void fallsBackToDirectWithoutDelegate() {
        GuardedProxySelector guard = new GuardedProxySelector(null, Thread.currentThread(), () -> true, log);
        assertEquals(List.of(Proxy.NO_PROXY), guard.select(URI.create("https://example.invalid/")));
        assertEquals("example.invalid", onlyHost().get("host"));
    }

    private void urlConnection() throws IOException {
        HttpURLConnection connection = (HttpURLConnection) uri.toURL().openConnection();
        try (InputStream in = connection.getInputStream()) {
            in.readAllBytes();
        } finally {
            connection.disconnect();
        }
    }

    private Map<String, Object> onlyHost() {
        List<Map<String, Object>> hosts = log.snapshot();
        assertEquals(1, hosts.size(), hosts::toString);
        return hosts.get(0);
    }
}
