package dev.henny.rocketstart.countdown;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Manual test client for the Countdown standby protocol. Has no dependencies, so it runs as a
 * single source file:
 *
 * <pre>
 * java StandbyClientTool.java status  &lt;handshake.json&gt;
 * java StandbyClientTool.java wait    &lt;handshake.json&gt; [sekunden]
 * java StandbyClientTool.java go      &lt;handshake.json&gt; [--merge] [-- spielargumente...]
 * java StandbyClientTool.java abort   &lt;handshake.json&gt;
 * java StandbyClientTool.java launch  &lt;handshake.json&gt; [--auto] -- &lt;java&gt; &lt;jvm-argumente...&gt; &lt;hauptklasse&gt; &lt;spielargumente...&gt;
 * </pre>
 *
 * {@code launch} inserts {@code -Drocketstart.standby} and {@code -Drocketstart.standbyParentPid} after the
 * Java executable, waits for {@code ready} and sends GO in merge mode without arguments after Enter
 * (immediately with {@code --auto}), so the game starts with the arguments of the pre-start.
 */
public final class StandbyClientTool {
    private static final Pattern PORT = Pattern.compile("\"port\"\\s*:\\s*(\\d+)");
    private static final Pattern TOKEN = Pattern.compile("\"token\"\\s*:\\s*\"([^\"]+)\"");
    private static final Pattern PHASE = Pattern.compile("\"phase\"\\s*:\\s*\"([^\"]+)\"");

    private StandbyClientTool() {}

    public static void main(String[] args) throws Exception {
        if (args.length < 2) {
            usage();
            System.exit(2);
        }
        Path handshake = Path.of(args[1]).toAbsolutePath();
        List<String> rest = Arrays.asList(args).subList(2, args.length);
        switch (args[0]) {
            case "status" -> System.out.println(request(handshake, "status", null, false));
            case "wait" -> waitReady(handshake, rest.isEmpty() ? 600 : Integer.parseInt(rest.get(0)));
            case "abort" -> System.out.println(request(handshake, "abort", null, false));
            case "go" -> {
                boolean merge = rest.contains("--merge");
                int separator = rest.indexOf("--");
                List<String> gameArgs = separator < 0 ? List.of() : rest.subList(separator + 1, rest.size());
                long start = System.nanoTime();
                String reply = request(handshake, "go", gameArgs, merge);
                System.out.println(reply);
                System.out.printf("Antwort nach %d ms%n", (System.nanoTime() - start) / 1_000_000L);
            }
            case "launch" -> launch(handshake, rest);
            default -> {
                usage();
                System.exit(2);
            }
        }
    }

    private static void usage() {
        System.err.println("""
                Aufruf:
                  status <handshake.json>
                  wait   <handshake.json> [sekunden]
                  go     <handshake.json> [--merge] [-- spielargumente...]
                  abort  <handshake.json>
                  launch <handshake.json> [--auto] -- <java> <jvm-argumente...> <hauptklasse> <spielargumente...>""");
    }

    private static void launch(Path handshake, List<String> rest) throws Exception {
        int separator = rest.indexOf("--");
        if (separator < 0 || separator + 1 >= rest.size()) {
            usage();
            System.exit(2);
        }
        boolean auto = rest.subList(0, separator).contains("--auto");
        List<String> command = new ArrayList<>(rest.subList(separator + 1, rest.size()));
        command.add(1, "-Drocketstart.standby=" + handshake);
        command.add(2, "-Drocketstart.standbyParentPid=" + ProcessHandle.current().pid());
        Files.deleteIfExists(handshake);
        Path log = handshake.resolveSibling(handshake.getFileName() + ".log");

        long start = System.nanoTime();
        Process process = new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(log.toFile()).start();
        System.out.println("Instanz gestartet (PID " + process.pid() + "), Ausgabe in " + log);
        while (!"ready".equals(phase(handshake))) {
            if (!process.isAlive()) {
                System.out.println("Instanz hat sich beendet, Exit-Code " + process.exitValue());
                System.exit(1);
            }
            Thread.sleep(100);
        }
        System.out.printf("Bereit nach %d ms ab Prozessstart%n", (System.nanoTime() - start) / 1_000_000L);
        if (!auto) {
            System.out.println("Enter sendet das Startsignal (Merge ohne Argumente), 'a' + Enter bricht ab.");
            String input = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8)).readLine();
            if (input != null && input.trim().equalsIgnoreCase("a")) {
                System.out.println(request(handshake, "abort", null, false));
                System.out.println("Exit-Code " + process.waitFor());
                return;
            }
        }
        long go = System.nanoTime();
        System.out.println(request(handshake, "go", List.of(), true));
        System.out.printf("Antwort nach %d ms. Im Log nach 'ab Startsignal' suchen.%n", (System.nanoTime() - go) / 1_000_000L);
    }

    private static void waitReady(Path handshake, int seconds) throws Exception {
        long deadline = System.nanoTime() + seconds * 1_000_000_000L;
        String last = null;
        while (System.nanoTime() < deadline) {
            String phase = phase(handshake);
            if (phase != null && !phase.equals(last)) {
                System.out.println("Phase: " + phase);
                last = phase;
            }
            if ("ready".equals(phase)) {
                System.out.println(request(handshake, "status", null, false));
                return;
            }
            if ("failed".equals(phase) || "disabled".equals(phase)) System.exit(1);
            Thread.sleep(100);
        }
        System.out.println("Zeitüberschreitung");
        System.exit(1);
    }

    private static String phase(Path handshake) {
        try {
            Matcher matcher = PHASE.matcher(Files.readString(handshake, StandardCharsets.UTF_8));
            return matcher.find() ? matcher.group(1) : null;
        } catch (NoSuchFileException missing) {
            return null;
        } catch (IOException busy) {
            return null;
        }
    }

    private static String request(Path handshake, String action, List<String> gameArgs, boolean merge) throws IOException {
        String content = Files.readString(handshake, StandardCharsets.UTF_8);
        Matcher port = PORT.matcher(content);
        Matcher token = TOKEN.matcher(content);
        if (!port.find() || !token.find()) throw new IOException("Handshake-Datei ohne Port/Token (Phase " + phase(handshake) + ")");

        StringBuilder line = new StringBuilder("{\"token\":").append(quote(token.group(1)))
                .append(",\"action\":").append(quote(action));
        if (merge) line.append(",\"mode\":\"merge\"");
        if (gameArgs != null) {
            line.append(",\"args\":[");
            for (int i = 0; i < gameArgs.size(); i++) {
                if (i > 0) line.append(',');
                line.append(quote(gameArgs.get(i)));
            }
            line.append(']');
        }
        line.append("}\n");

        try (Socket socket = new Socket(InetAddress.getByAddress(new byte[] {127, 0, 0, 1}), Integer.parseInt(port.group(1)))) {
            OutputStream out = socket.getOutputStream();
            out.write(line.toString().getBytes(StandardCharsets.UTF_8));
            out.flush();
            String reply = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8)).readLine();
            return reply == null ? "(keine Antwort)" : reply;
        }
    }

    private static String quote(String value) {
        StringBuilder out = new StringBuilder(value.length() + 2).append('"');
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                default -> {
                    if (c < 0x20) out.append(String.format("\\u%04x", (int) c));
                    else out.append(c);
                }
            }
        }
        return out.append('"').toString();
    }
}
