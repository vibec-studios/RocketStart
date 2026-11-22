package dev.henny.rocketstart.countdown;

import java.util.List;
import java.util.Map;

/** Main-thread side of the wait: picks start signals until one yields a usable argument list. */
final class StandbySession {
    private final StandbyServer server;
    private final List<String> standbyArgs;

    private volatile long waitMs = -1L;
    private volatile long goNanos;
    private volatile boolean earlyGo;
    private volatile long gcFreedBytes = -1L;
    private volatile int rejected;
    private volatile StandbyProtocol.Mode mode;
    private volatile List<String> resolvedArgs;

    StandbySession(StandbyServer server, List<String> standbyArgs) {
        this.server = server;
        this.standbyArgs = List.copyOf(standbyArgs);
    }

    <T> T await(Countdown.Preparer<T> preparer, boolean collectGarbage) throws InterruptedException {
        long readyNanos = System.nanoTime();
        if (collectGarbage && !server.hasPendingGo()) {
            Runtime runtime = Runtime.getRuntime();
            long before = runtime.totalMemory() - runtime.freeMemory();
            System.gc();
            gcFreedBytes = Math.max(0L, before - (runtime.totalMemory() - runtime.freeMemory()));
        }
        server.markReady();

        while (true) {
            StandbyServer.GoRequest go = server.takeGo();
            List<String> resolved;
            T result;
            try {
                resolved = LaunchArgs.resolve(standbyArgs, go.args, go.mode);
                result = preparer.prepare(resolved);
            } catch (LaunchArgs.Mismatch mismatch) {
                reject(go, "mismatch", String.join(",", mismatch.keys()));
                continue;
            } catch (Countdown.Rejection rejection) {
                reject(go, rejection.code(), rejection.getMessage());
                continue;
            } catch (RuntimeException failure) {
                reject(go, "invalid_args", failure.getClass().getSimpleName());
                continue;
            }

            if (!server.tryStart()) {
                go.reply.complete(StandbyServer.error("closed", "Instanz wird beendet"));
                // The exit is already running on another thread.
                while (true) Thread.sleep(Long.MAX_VALUE);
            }
            earlyGo = go.receivedNanos <= readyNanos;
            waitMs = earlyGo ? 0L : (go.receivedNanos - readyNanos) / 1_000_000L;
            goNanos = go.receivedNanos;
            mode = go.mode;
            resolvedArgs = resolved;

            Map<String, Object> reply = server.status();
            reply.put("waitedMs", waitMs);
            server.finishStart(go, reply);
            return result;
        }
    }

    private void reject(StandbyServer.GoRequest go, String code, String detail) {
        rejected++;
        Countdown.warnRejected(code, detail);
        go.reply.complete(StandbyServer.error(code, detail));
    }

    long waitMs() {
        return waitMs;
    }

    long goNanos() {
        return goNanos;
    }

    boolean earlyGo() {
        return earlyGo;
    }

    long gcFreedBytes() {
        return gcFreedBytes;
    }

    int rejected() {
        return rejected;
    }

    StandbyProtocol.Mode mode() {
        return mode;
    }

    /** Hands out the accepted arguments once; they hold the access token. */
    List<String> takeResolvedArgs() {
        List<String> args = resolvedArgs;
        resolvedArgs = null;
        return args == null ? List.of() : args;
    }
}
