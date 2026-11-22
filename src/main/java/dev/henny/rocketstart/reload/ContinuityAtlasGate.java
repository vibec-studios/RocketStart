package dev.henny.rocketstart.reload;

import dev.henny.rocketstart.RocketStart;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.resources.Identifier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Continuity adds the sprites of its CTM properties to every atlas. Its source list task joins the future of
 * Continuity's CTM properties loading on a worker. All atlases of a reload start at once, so they can block every
 * worker of Minecraft's pool (it keeps only one thread runnable), and the CTM loading waits behind all other queued
 * preparation tasks on that last thread. This gate submits the source list task only after that future is done,
 * so the task never blocks. The task itself, its executor and its result stay unchanged.
 */
public final class ContinuityAtlasGate {
    private static final Logger LOGGER = LoggerFactory.getLogger("RocketStart");
    private static final boolean SWITCH = !"false".equalsIgnoreCase(System.getProperty("rocketstart.continuityGate"));
    private static final String CONTEXT_CLASS = "me.pepperbell.continuity.client.resource.SpriteLoaderLoadContext";
    private static final AtomicInteger GATED = new AtomicInteger();
    private static final AtomicInteger OPEN = new AtomicInteger();

    private static volatile boolean resolved;
    private static volatile boolean broken;
    private static volatile String status = "nicht benötigt";
    private static ThreadLocal<?> contextThreadLocal;
    private static Method extraIdsFuture;

    private ContinuityAtlasGate() {}

    /**
     * Called on the thread that starts the atlas load (inside {@code PreparableReloadListener.reload}, where
     * Continuity's thread local context is set). Returns the executor for the source list task.
     */
    public static Executor gate(Identifier atlas, Executor executor) {
        if (!SWITCH || !RocketStart.enabled() || broken) return executor;
        CompletableFuture<?> pending = pendingExtraIds(atlas);
        if (pending == null) return executor;
        if (pending.isDone()) {
            OPEN.incrementAndGet();
            return executor;
        }
        if (GATED.getAndIncrement() == 0) {
            LOGGER.info("[RocketStart] Continuity-Atlas-Sperre: Atlas-Aufgaben warten auf die CTM-Daten, statt Worker zu blockieren");
        }
        return task -> pending.whenComplete((ignored, failure) -> {
            // A failed future is joined by Continuity's task itself, exactly as without the gate.
            try {
                executor.execute(task);
            } catch (Throwable rejected) {
                // Without the gate supplyAsync would have thrown to the caller; never leave the future pending.
                task.run();
            }
        });
    }

    private static CompletableFuture<?> pendingExtraIds(Identifier atlas) {
        try {
            if (!resolved) resolve();
            if (contextThreadLocal == null) return null;
            Object context = contextThreadLocal.get();
            if (context == null) return null;
            // Same memoized future Continuity's own supplier joins (computeIfAbsent per atlas, called on this thread).
            Object future = extraIdsFuture.invoke(context, atlas);
            return future instanceof CompletableFuture<?> completable ? completable : null;
        } catch (Throwable failure) {
            broken = true;
            status = "Fehler: " + failure;
            LOGGER.warn("[RocketStart] Continuity-Atlas-Sperre abgeschaltet, Atlanten laden wie ohne RocketStart", failure);
            return null;
        }
    }

    private static synchronized void resolve() throws ReflectiveOperationException {
        if (resolved) return;
        try {
            Class<?> type = Class.forName(CONTEXT_CLASS, false, ContinuityAtlasGate.class.getClassLoader());
            Field field = type.getField("THREAD_LOCAL");
            Method method = type.getMethod("getExtraIdsFuture", Identifier.class);
            if (field.get(null) instanceof ThreadLocal<?> threadLocal
                    && CompletableFuture.class.isAssignableFrom(method.getReturnType())) {
                contextThreadLocal = threadLocal;
                extraIdsFuture = method;
                status = "aktiv";
            } else {
                status = "unbekannte Continuity-Version";
            }
        } catch (ClassNotFoundException absent) {
            status = "Continuity nicht installiert";
        } catch (NoSuchFieldException | NoSuchMethodException changed) {
            status = "unbekannte Continuity-Version";
            LOGGER.info("[RocketStart] Continuity-Atlas-Sperre: unbekannte Continuity-Version ({})", changed.getMessage());
        } finally {
            resolved = true;
        }
    }

    public static Map<String, Object> reportSection() {
        var section = new LinkedHashMap<String, Object>();
        section.put("status", SWITCH ? status : "aus (-Drocketstart.continuityGate=false)");
        section.put("verzögerteAtlasAufgaben", GATED.get());
        section.put("sofortBereit", OPEN.get());
        return section;
    }

    public static int gatedCount() {
        return GATED.get();
    }
}
