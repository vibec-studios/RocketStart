package dev.henny.rocketstart.net;

import dev.henny.rocketstart.RocketStart;
import dev.henny.rocketstart.report.StartReport;
import java.net.ProxySelector;
import java.util.LinkedHashMap;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Detects network connections opened by the main/render thread before the main menu. It only observes:
 * the installed {@link ProxySelector} forwards every lookup unchanged to the previous default.
 */
public final class NetworkGuard {
    private static final Logger LOGGER = LoggerFactory.getLogger("RocketStart");
    private static final NetworkLog LOG = new NetworkLog(NetworkGuard::warn);
    private static volatile GuardedProxySelector installed;
    private static volatile boolean sectionRegistered;

    private NetworkGuard() {}

    public static boolean enabled() {
        return RocketStart.enabled() && !"false".equalsIgnoreCase(System.getProperty("rocketstart.networkGuard"));
    }

    /** Called at the head of {@code Main.main} on the thread that later becomes the render thread. */
    public static synchronized void install() {
        if (!RocketStart.enabled()) return;
        if (!sectionRegistered) {
            sectionRegistered = true;
            StartReport.section("network", NetworkGuard::reportSection);
        }
        if (installed != null || !enabled()) return;
        try {
            GuardedProxySelector guard = new GuardedProxySelector(ProxySelector.getDefault(), Thread.currentThread(),
                    RocketStart::beforeMenu, LOG);
            ProxySelector.setDefault(guard);
            installed = guard;
        } catch (Throwable error) {
            LOGGER.warn("[RocketStart] Netzwerk-Wächter konnte nicht installiert werden", error);
        }
    }

    private static void warn(String host, String caller) {
        LOGGER.warn("[RocketStart] Netzwerkzugriff auf dem Main-Thread vor dem Hauptmenü: {} (Aufrufer: {})", host, caller);
    }

    public static Map<String, Object> reportSection() {
        Map<String, Object> section = new LinkedHashMap<>();
        GuardedProxySelector guard = installed;
        section.put("guard", guard == null ? (enabled() ? "nicht installiert" : "deaktiviert") : "aktiv");
        if (guard != null) {
            ProxySelector current = ProxySelector.getDefault();
            if (current != guard) section.put("replacedBy", current == null ? null : current.getClass().getName());
            section.put("delegate", guard.delegate() == null ? null : guard.delegate().getClass().getName());
        }
        section.put("mainThreadHosts", LOG.snapshot());
        section.put("xaero", XaeroNetwork.reportSection());
        section.put("hintergrund", BackgroundCalls.reportSection());
        return section;
    }
}
