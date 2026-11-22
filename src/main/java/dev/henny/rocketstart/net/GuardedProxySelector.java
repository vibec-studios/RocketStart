package dev.henny.rocketstart.net;

import java.io.IOException;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.SocketAddress;
import java.net.URI;
import java.util.List;
import java.util.function.BooleanSupplier;

/** Observes proxy lookups made by the watched thread and otherwise behaves exactly like the wrapped selector. */
public final class GuardedProxySelector extends ProxySelector {
    private static final List<Proxy> DIRECT = List.of(Proxy.NO_PROXY);

    private final ProxySelector delegate;
    private final Thread watched;
    private final BooleanSupplier active;
    private final NetworkLog log;

    GuardedProxySelector(ProxySelector delegate, Thread watched, BooleanSupplier active, NetworkLog log) {
        this.delegate = delegate;
        this.watched = watched;
        this.active = active;
        this.log = log;
    }

    @Override
    public List<Proxy> select(URI uri) {
        if (uri != null && Thread.currentThread() == watched) {
            try {
                if (active.getAsBoolean()) log.record(uri);
            } catch (Throwable ignored) {
                // Observation must never influence the connection.
            }
        }
        if (delegate == null) {
            if (uri == null) throw new IllegalArgumentException("URI can't be null.");
            return DIRECT;
        }
        return delegate.select(uri);
    }

    @Override
    public void connectFailed(URI uri, SocketAddress address, IOException error) {
        if (delegate != null) delegate.connectFailed(uri, address, error);
    }

    ProxySelector delegate() {
        return delegate;
    }
}
