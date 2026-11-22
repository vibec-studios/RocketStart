package dev.henny.rocketstart.countdown;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.LongSupplier;

/** Loopback server that holds the instance until the launcher sends the start signal. */
final class StandbyServer {
    static final int MAX_CONNECTIONS = 8;
    static final int IDLE_TIMEOUT_MS = 30_000;

    enum Phase {
        LOADING("loading"), READY("ready"), STARTED("started"), CLOSED("closed");

        final String wire;

        Phase(String wire) {
            this.wire = wire;
        }
    }

    interface Exit {
        void exit(String reason);
    }

    /** A start signal waiting for the main thread. Never prints its arguments. */
    static final class GoRequest {
        final List<String> args;
        final StandbyProtocol.Mode mode;
        final long receivedNanos;
        final Connection origin;
        final CompletableFuture<Map<String, Object>> reply = new CompletableFuture<>();

        GoRequest(List<String> args, StandbyProtocol.Mode mode, long receivedNanos, Connection origin) {
            this.args = List.copyOf(args);
            this.mode = mode;
            this.receivedNanos = receivedNanos;
            this.origin = origin;
        }

        @Override
        public String toString() {
            return "GoRequest[mode=" + mode + ", args=" + args.size() + "]";
        }
    }

    private final Path handshake;
    private final String token;
    private final long pid;
    private final Exit exit;
    private final LongSupplier uptime;
    private final AtomicReference<Phase> phase = new AtomicReference<>(Phase.LOADING);
    private final LinkedBlockingQueue<GoRequest> pending = new LinkedBlockingQueue<>();
    private final Set<Connection> connections = ConcurrentHashMap.newKeySet();
    private final Semaphore slots = new Semaphore(MAX_CONNECTIONS);
    private volatile long readyUptimeMs = -1L;
    private ServerSocket serverSocket;

    StandbyServer(Path handshake, String token, long pid, Exit exit, LongSupplier uptime) {
        this.handshake = handshake;
        this.token = token;
        this.pid = pid;
        this.exit = exit;
        this.uptime = uptime;
    }

    void start() throws IOException {
        serverSocket = new ServerSocket(0, 16, InetAddress.getByAddress(new byte[] {127, 0, 0, 1}));
        try {
            writeHandshake();
        } catch (IOException error) {
            serverSocket.close();
            throw error;
        }
        Thread acceptor = new Thread(this::acceptLoop, "RocketStart-Countdown");
        acceptor.setDaemon(true);
        acceptor.start();
    }

    int port() {
        return serverSocket.getLocalPort();
    }

    Phase phase() {
        return phase.get();
    }

    long readyUptimeMs() {
        return readyUptimeMs;
    }

    boolean hasPendingGo() {
        return !pending.isEmpty();
    }

    GoRequest takeGo() throws InterruptedException {
        return pending.take();
    }

    void markReady() {
        if (phase.compareAndSet(Phase.LOADING, Phase.READY)) {
            readyUptimeMs = uptime.getAsLong();
            writeHandshakeQuietly();
        }
    }

    /** Claims the start; false when the instance is already shutting down. */
    boolean tryStart() {
        return phase.compareAndSet(Phase.READY, Phase.STARTED) || phase.compareAndSet(Phase.LOADING, Phase.STARTED);
    }

    void finishStart(GoRequest accepted, Map<String, Object> reply) {
        accepted.reply.complete(reply);
        GoRequest other;
        while ((other = pending.poll()) != null) other.reply.complete(error("already_started", "Instanz startet bereits"));
        writeHandshakeQuietly();
        closeSocket();
        Map<String, Object> event = status();
        event.put("event", "started");
        for (Connection connection : connections) {
            if (connection == accepted.origin) continue;
            if (connection.attached) connection.sendQuietly(event);
            connection.close();
        }
    }

    /** Ends a waiting instance. Does nothing once the game is starting. */
    boolean terminate(String reason) {
        Phase current;
        do {
            current = phase.get();
            if (current == Phase.STARTED || current == Phase.CLOSED) return false;
        } while (!phase.compareAndSet(current, Phase.CLOSED));
        HandshakeFile.deleteQuietly(handshake);
        closeSocket();
        for (Connection connection : connections) connection.close();
        exit.exit(reason);
        return true;
    }

    Map<String, Object> status() {
        Map<String, Object> status = new LinkedHashMap<>();
        status.put("ok", true);
        status.put("protocol", StandbyProtocol.VERSION);
        status.put("phase", phase.get().wire);
        status.put("pid", pid);
        status.put("uptimeMs", uptime.getAsLong());
        long ready = readyUptimeMs;
        status.put("readyAfterMs", ready < 0 ? null : ready);
        return status;
    }

    static Map<String, Object> error(String code, String detail) {
        Map<String, Object> error = new LinkedHashMap<>();
        error.put("ok", false);
        error.put("error", code);
        error.put("detail", detail);
        return error;
    }

    private void writeHandshake() throws IOException {
        Map<String, Object> content = new LinkedHashMap<>();
        Phase current = phase.get();
        content.put("protocol", StandbyProtocol.VERSION);
        content.put("pid", pid);
        content.put("phase", current.wire);
        if (current == Phase.LOADING || current == Phase.READY) {
            content.put("port", serverSocket.getLocalPort());
            content.put("token", token);
        }
        HandshakeFile.write(handshake, content);
    }

    private void writeHandshakeQuietly() {
        try {
            writeHandshake();
        } catch (IOException error) {
            Countdown.warnOnce("Handshake-Datei konnte nicht aktualisiert werden", error);
        }
    }

    private void closeSocket() {
        try {
            if (serverSocket != null) serverSocket.close();
        } catch (IOException ignored) {
            // Already closed.
        }
    }

    private void acceptLoop() {
        while (!serverSocket.isClosed()) {
            Socket socket;
            try {
                socket = serverSocket.accept();
            } catch (IOException closed) {
                return;
            }
            if (!socket.getInetAddress().isLoopbackAddress() || !slots.tryAcquire()) {
                closeQuietly(socket);
                continue;
            }
            Connection connection = new Connection(socket);
            connections.add(connection);
            Thread handler = new Thread(() -> {
                try {
                    connection.run();
                } finally {
                    connections.remove(connection);
                    connection.close();
                    slots.release();
                }
            }, "RocketStart-Countdown-Verbindung");
            handler.setDaemon(true);
            handler.start();
        }
    }

    private static void closeQuietly(Socket socket) {
        try {
            socket.close();
        } catch (IOException ignored) {
            // Nothing to release.
        }
    }

    final class Connection {
        private final Socket socket;
        private volatile boolean attached;

        Connection(Socket socket) {
            this.socket = socket;
        }

        void run() {
            boolean lost = true;
            try {
                socket.setSoTimeout(IDLE_TIMEOUT_MS);
                InputStream in = new BufferedInputStream(socket.getInputStream());
                while (true) {
                    String line;
                    try {
                        line = readLine(in);
                    } catch (LineTooLongException tooLong) {
                        send(error("bad_request", "Zeile zu lang"));
                        return;
                    }
                    if (line == null) return;
                    if (line.isBlank()) continue;
                    if (!handle(line)) {
                        lost = false;
                        return;
                    }
                }
            } catch (IOException | RuntimeException disconnected) {
                // Treated as a lost connection below.
            } finally {
                if (attached && lost) terminate("Launcher-Verbindung getrennt");
            }
        }

        /** Returns false when the connection should end without counting as lost. */
        private boolean handle(String line) throws IOException {
            StandbyProtocol.Request request;
            try {
                request = StandbyProtocol.parse(line);
            } catch (StandbyProtocol.ProtocolException invalid) {
                send(error(invalid.code(), invalid.getMessage()));
                return attached;
            }
            if (!StandbyProtocol.tokenMatches(token, request.token())) {
                send(error("unauthorized", "Token ungültig"));
                return false;
            }
            switch (request.action()) {
                case STATUS -> send(status());
                case ATTACH -> {
                    attached = true;
                    socket.setSoTimeout(0);
                    send(status());
                }
                case ABORT -> {
                    Map<String, Object> reply = status();
                    reply.put("phase", Phase.CLOSED.wire);
                    send(reply);
                    attached = false;
                    terminate("Abbruch durch den Launcher");
                    return false;
                }
                case GO -> {
                    Phase current = phase.get();
                    if (current != Phase.LOADING && current != Phase.READY) {
                        send(error("already_started", "Instanz startet bereits"));
                        return false;
                    }
                    GoRequest go = new GoRequest(request.args(), request.mode(), System.nanoTime(), this);
                    pending.add(go);
                    Phase after = phase.get();
                    if ((after == Phase.STARTED || after == Phase.CLOSED) && pending.remove(go)) {
                        go.reply.complete(after == Phase.CLOSED
                                ? error("closed", "Instanz wird beendet")
                                : error("already_started", "Instanz startet bereits"));
                    }
                    Map<String, Object> reply;
                    try {
                        reply = go.reply.get();
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        return false;
                    } catch (ExecutionException impossible) {
                        reply = error("internal", "interner Fehler");
                    }
                    send(reply);
                    if (Boolean.TRUE.equals(reply.get("ok"))) {
                        attached = false;
                        return false;
                    }
                }
            }
            return true;
        }

        synchronized void send(Map<String, Object> message) throws IOException {
            OutputStream out = socket.getOutputStream();
            out.write((StandbyProtocol.json(message) + "\n").getBytes(StandardCharsets.UTF_8));
            out.flush();
        }

        void sendQuietly(Map<String, Object> message) {
            try {
                send(message);
            } catch (IOException ignored) {
                // The launcher is gone; the game starts regardless.
            }
        }

        void close() {
            closeQuietly(socket);
        }
    }

    static final class LineTooLongException extends IOException {
        LineTooLongException() {
            super("line too long", null);
        }
    }

    /** Reads one UTF-8 line without the terminator; null at end of stream. */
    static String readLine(InputStream in) throws IOException {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream(256);
        while (true) {
            int next;
            try {
                next = in.read();
            } catch (SocketException closed) {
                if (buffer.size() == 0) return null;
                throw closed;
            }
            if (next < 0) return buffer.size() == 0 ? null : buffer.toString(StandardCharsets.UTF_8);
            if (next == '\n') {
                byte[] bytes = buffer.toByteArray();
                int length = bytes.length;
                if (length > 0 && bytes[length - 1] == '\r') length--;
                return new String(bytes, 0, length, StandardCharsets.UTF_8);
            }
            if (buffer.size() >= StandbyProtocol.MAX_LINE_BYTES) throw new LineTooLongException();
            buffer.write(next);
        }
    }
}
