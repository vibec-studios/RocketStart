package dev.henny.rocketstart.net;

import java.lang.management.ManagementFactory;
import java.net.URI;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.BiConsumer;

/** Per-host counters for connections observed by {@link GuardedProxySelector}. */
final class NetworkLog {
    private static final int MAX_CALLERS = 5;
    private static final StackWalker WALKER = StackWalker.getInstance();

    private final Map<String, Host> hosts = new LinkedHashMap<>();
    private final BiConsumer<String, String> onNewHost;

    NetworkLog(BiConsumer<String, String> onNewHost) {
        this.onNewHost = onNewHost;
    }

    private static final class Host {
        final long firstSeenMs;
        int requests;
        int sockets;
        final Set<String> callers = new LinkedHashSet<>();

        Host(long firstSeenMs) {
            this.firstSeenMs = firstSeenMs;
        }
    }

    void record(URI uri) {
        String host = uri.getHost() != null ? uri.getHost() : String.valueOf(uri.getAuthority());
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        String caller = firstForeignCaller();
        boolean added;
        synchronized (this) {
            Host stats = hosts.get(host);
            added = stats == null;
            if (added) {
                stats = new Host(ManagementFactory.getRuntimeMXBean().getUptime());
                hosts.put(host, stats);
            }
            // Plain sockets are looked up as socket://host:port; HttpURLConnection does both for one request.
            if (scheme.equals("socket")) stats.sockets++;
            else stats.requests++;
            if (stats.callers.size() < MAX_CALLERS) stats.callers.add(caller);
        }
        if (added) onNewHost.accept(host, caller);
    }

    synchronized List<Map<String, Object>> snapshot() {
        List<Map<String, Object>> list = new ArrayList<>();
        for (var entry : hosts.entrySet()) {
            Host stats = entry.getValue();
            Map<String, Object> host = new LinkedHashMap<>();
            host.put("host", entry.getKey());
            host.put("requests", stats.requests);
            host.put("socketConnects", stats.sockets);
            host.put("firstSeenMs", stats.firstSeenMs);
            host.put("callers", new ArrayList<>(stats.callers));
            list.add(host);
        }
        return list;
    }

    static String firstForeignCaller() {
        return WALKER.walk(frames -> frames
                .filter(frame -> !isInternal(frame.getClassName()))
                .map(frame -> frame.getClassName() + "." + frame.getMethodName())
                .findFirst()).orElse("?");
    }

    static boolean isInternal(String className) {
        return className.startsWith("java.") || className.startsWith("javax.") || className.startsWith("jdk.")
                || className.startsWith("sun.") || className.startsWith("com.sun.")
                || className.equals(NetworkLog.class.getName()) || className.equals(GuardedProxySelector.class.getName());
    }
}
