package dev.henny.rocketstart.reload;

import dev.henny.rocketstart.RocketStart;
import java.nio.file.Path;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.CrashReport;
import net.minecraft.ReportedException;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.LoadingOverlay;
import net.minecraft.client.gui.screens.Overlay;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.server.packs.resources.PreparableReloadListener;
import net.minecraft.server.packs.resources.ReloadInstance;
import net.minecraft.util.Unit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * "Menu first": the first resource reload only waits for what the title screen needs. Block/item models and
 * everything that depends on them finish as a second reload in the background (prepare on the workers, apply
 * on the render thread a little per frame). Entering a world, connecting, reloading resources and opening
 * screens that might render models wait for it, showing a loading screen.
 */
public final class MenuFirst {
    private static final Logger LOGGER = LoggerFactory.getLogger("RocketStart");
    private static final boolean SWITCH = !"false".equalsIgnoreCase(System.getProperty("rocketstart.menuFirst", "true"));
    private static final long FRAME_BUDGET_NANOS = TimeUnit.MILLISECONDS.toNanos(4);
    private static final long URGENT_BUDGET_NANOS = TimeUnit.MILLISECONDS.toNanos(50);
    private static final long STALL_NANOS = TimeUnit.MINUTES.toNanos(2);
    private static final boolean HOLD_SWITCH = !"false".equalsIgnoreCase(System.getProperty("rocketstart.applyAfterMenu", "true"));
    private static final long HOLD_MAX_NANOS = TimeUnit.SECONDS.toNanos(3);

    /** Creates a {@code SimpleReloadInstance} for the given listeners. */
    @FunctionalInterface
    public interface Factory {
        ReloadInstance create(List<PreparableReloadListener> listeners, Executor mainExecutor, CompletableFuture<Unit> waitFor);
    }

    private static boolean attempted;
    private static volatile boolean armed;
    private static volatile Run run;
    private static String status = "noch nicht gestartet";
    private static MenuFirstMarker marker;
    private static String fingerprint;

    private MenuFirst() {}

    private static final class Run {
        final long startNanos = System.nanoTime();
        final ApplyQueue queue = new ApplyQueue();
        final CompletableFuture<Void> finishedFuture = new CompletableFuture<>();
        final Queue<Runnable> continuations = new ConcurrentLinkedQueue<>();
        final Set<String> waitReasons = new LinkedHashSet<>();
        final List<String> deferredNames;
        final int essentialCount;
        ReloadInstance essential;
        ReloadInstance deferred;
        CompletableFuture<Void> modelsApplied = CompletableFuture.completedFuture(null);
        volatile long essentialNanos = -1L;
        volatile long deferredNanos = -1L;
        volatile boolean finished;
        boolean urgent;
        boolean wantsOverlay;
        boolean blocking;
        boolean fullReloadRequested;
        boolean violation;
        Object overlay;
        long waitSince = -1L;
        long waitNanos;
        long holdSince = -1L;
        long holdNanos;
        int heldFrames;
        int waits;
        String failure;

        Run(List<String> deferredNames, int essentialCount) {
            this.deferredNames = deferredNames;
            this.essentialCount = essentialCount;
        }
    }

    // ---- reload hooks ----

    /** Wraps every client {@code ReloadableResourceManager.createReload}. */
    public static ReloadInstance createReload(boolean client, Supplier<ReloadInstance> original) {
        if (!client) return original.get();
        Run current = run;
        if (current != null && !current.finished) return chain(current, original);
        if (!shouldSplit()) return original.get();
        armed = true;
        try {
            return original.get();
        } finally {
            armed = false;
        }
    }

    /** True exactly once, inside the first client reload, if the listener list may be split. */
    /** True while the deferred part of the first resource load still runs after the main menu. */
    public static boolean backgroundBusy() {
        return "läuft".equals(status);
    }

    public static boolean consumeArmed() {
        if (!armed) return false;
        armed = false;
        return true;
    }

    public static ReloadInstance split(List<PreparableReloadListener> listeners, Executor mainExecutor,
            CompletableFuture<Unit> waitFor, Factory factory) {
        MenuFirstPlan.Result<PreparableReloadListener> plan;
        try {
            plan = MenuFirstPlan.partition(listeners, VanillaListeners::classify);
        } catch (RuntimeException error) {
            LOGGER.warn("[RocketStart] Menü zuerst: Listener konnten nicht eingeteilt werden", error);
            status = "Fehler bei der Einteilung";
            return factory.create(listeners, mainExecutor, waitFor);
        }
        if (!plan.defers()) {
            status = "nichts zu verschieben";
            LOGGER.info("[RocketStart] Menü zuerst: keine verschiebbaren Listener gefunden");
            return factory.create(listeners, mainExecutor, waitFor);
        }

        var wrapped = new ArrayList<DeferredListener>(plan.deferred().size());
        var names = new ArrayList<String>(plan.deferred().size());
        for (PreparableReloadListener listener : plan.deferred()) {
            wrapped.add(new DeferredListener(listener));
            names.add(name(listener));
        }
        var bridge = new SharedStateBridge(plan.deferred());
        var essentialListeners = new ArrayList<>(plan.essential());
        essentialListeners.add(bridge.capture());

        ReloadInstance essential;
        try {
            essential = factory.create(essentialListeners, mainExecutor, waitFor);
        } catch (RuntimeException | Error error) {
            LOGGER.warn("[RocketStart] Menü zuerst: Start fehlgeschlagen, lade wie Vanilla", error);
            status = "Fehler beim Start";
            return factory.create(listeners, mainExecutor, waitFor);
        }

        Run current = new Run(List.copyOf(names), plan.essential().size());
        for (DeferredListener listener : wrapped) {
            if (VanillaListeners.isModels(listener.delegate())) current.modelsApplied = listener.applied();
        }
        current.essential = essential;
        essential.done().whenComplete((ignored, failure) -> current.essentialNanos = System.nanoTime());

        var deferredListeners = new ArrayList<PreparableReloadListener>(wrapped.size() + 1);
        deferredListeners.add(bridge.restore());
        deferredListeners.addAll(wrapped);
        // The first background apply waits for the whole essential reload, so atlases are uploaded before.
        CompletableFuture<Unit> afterEssential = essential.done().thenApply(ignored -> Unit.INSTANCE);
        current.deferred = factory.create(deferredListeners, current.queue, afterEssential);
        current.deferred.done().whenComplete((ignored, failure) -> {
            current.deferredNanos = System.nanoTime();
            current.queue.wake();
        });
        run = current;
        status = "läuft";
        writePending(true);
        LOGGER.info("[RocketStart] Menü zuerst: {} von {} Listenern laden nach dem Hauptmenü weiter: {}",
                wrapped.size(), listeners.size(), String.join(", ", names));
        return essential;
    }

    private static ReloadInstance chain(Run current, Supplier<ReloadInstance> original) {
        var chained = new ChainedReload(current.deferred);
        current.fullReloadRequested = true;
        beginWait(current, "Ressourcen neu laden");
        current.continuations.add(() -> chained.start(original));
        LOGGER.info("[RocketStart] Ressourcen-Reload angefordert: wartet auf das Hintergrund-Laden");
        return chained;
    }

    // ---- per frame ----

    public static void pump(Minecraft minecraft) {
        Run current = run;
        if (current == null || current.blocking) return;
        if (!current.finished) {
            if (!holdForMenu(minecraft, current)) current.queue.run(current.urgent ? URGENT_BUDGET_NANOS : FRAME_BUDGET_NANOS);
            if (backgroundDone(current)) {
                finish(minecraft, current);
            } else if (current.wantsOverlay && current.overlay == null) {
                showOverlay(minecraft, current);
            }
        }
        if (current.finished) runContinuations(current);
    }

    /**
     * While the startup loading screen fades out over the finished essential reload, background apply tasks
     * (single tasks can take half a second, e.g. building all entity renderers) would stall those frames and
     * keep the main menu hidden. They start with the first frame after the loading screen is gone instead.
     */
    private static boolean holdForMenu(Minecraft minecraft, Run current) {
        boolean hold = HOLD_SWITCH && !current.urgent && current.essential.isDone() && RocketStart.beforeMenu()
                && overlay(minecraft) instanceof LoadingOverlay startup && current.overlay != startup;
        long now = System.nanoTime();
        if (hold && current.holdSince < 0L) current.holdSince = now;
        if (hold && now - current.holdSince > HOLD_MAX_NANOS) hold = false;
        if (hold) {
            current.heldFrames++;
        } else if (current.holdSince >= 0L && current.holdNanos == 0L) {
            current.holdNanos = Math.max(1L, now - current.holdSince);
        }
        return hold;
    }

    // ---- gates ----

    /** Defers {@code action} until the background reload is done. Returns false if it may run now. */
    public static boolean deferUntilReady(Minecraft minecraft, String what, boolean overlay, Runnable action) {
        Run current = run;
        if (current == null || current.finished) return false;
        if (!minecraft.isSameThread()) {
            awaitOffThread(current, what);
            return false;
        }
        if (current.blocking) return false;
        beginWait(current, what);
        current.continuations.add(action);
        if (overlay) {
            current.wantsOverlay = true;
            showOverlay(minecraft, current);
        }
        return true;
    }

    /** Screen gate: mod screens and vanilla screens that render items wait for the models. */
    public static boolean gateScreen(Minecraft minecraft, Screen screen) {
        Run current = run;
        if (current == null || current.finished || screen == null || !current.essential.isDone()) return false;
        if (VanillaListeners.screenAllowedEarly(screen)) return false;
        return deferUntilReady(minecraft, "Bildschirm " + screen.getClass().getSimpleName(), true, () -> setScreen(minecraft, screen));
    }

    /** Integrated server start: keeps the vanilla level loading screen up until the models are ready. */
    public static boolean worldLoadMayContinue(Minecraft minecraft, boolean serverReady) {
        Run current = run;
        if (current == null || current.finished) return serverReady;
        beginWait(current, "Einzelspielerwelt");
        pump(minecraft);
        return serverReady && current.finished;
    }

    /** Last line of defence before a client level exists. Blocks without frames if it is ever reached. */
    public static void beforeLevel(Minecraft minecraft) {
        awaitBlocking(minecraft, "Welt betreten");
    }

    /** A block/item model getter was called on the render thread. */
    public static void onModelAccess() {
        Run current = run;
        if (current == null || current.finished || current.blocking || current.modelsApplied.isDone() || current.queue.isRunning()) return;
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft == null || !minecraft.isSameThread()) return;
        if (!current.violation) {
            current.violation = true;
            LOGGER.warn("[RocketStart] Block-/Item-Modelle wurden vor dem Ende des Hintergrund-Ladens abgefragt. "
                    + "Menü zuerst bleibt für diese Mod-Zusammenstellung ab dem nächsten Start aus.", new Throwable("Modellzugriff"));
            disable("Modellzugriff vor dem Ende des Hintergrund-Ladens");
        }
        // During the essential reload the background part cannot finish first; the caller sees vanilla's
        // state before the first model reload, as it would with any mod listener that runs too early.
        if (current.essential.isDone()) awaitBlocking(minecraft, "Modellzugriff");
    }

    public static boolean isWaitOverlay(Object overlay) {
        Run current = run;
        return current != null && overlay != null && current.overlay == overlay;
    }

    public static void onStop() {
        Run current = run;
        if (current != null && !current.finished) writePending(false);
    }

    // ---- internals ----

    private static boolean shouldSplit() {
        if (attempted) return false;
        attempted = true;
        if (!SWITCH) {
            status = "aus (-Drocketstart.menuFirst=false)";
            return false;
        }
        if (!RocketStart.enabled()) {
            status = "aus (RocketStart deaktiviert)";
            return false;
        }
        if (!RocketStart.beforeMenu()) {
            status = "aus (Hauptmenü bereits erreicht)";
            return false;
        }
        try {
            String reason = marker().disabledReason(fingerprint());
            if (reason != null) {
                status = "aus (" + reason + ")";
                LOGGER.info("[RocketStart] Menü zuerst ist für diese Mod-Zusammenstellung aus: {} (Datei {} löschen zum erneuten Versuch)",
                        reason, MenuFirstMarker.DISABLED_FILE);
                return false;
            }
        } catch (Exception error) {
            LOGGER.warn("[RocketStart] Menü zuerst: Marker-Datei nicht lesbar", error);
        }
        return true;
    }

    private static void awaitBlocking(Minecraft minecraft, String what) {
        Run current = run;
        if (current == null || current.finished || current.blocking) return;
        if (!minecraft.isSameThread()) {
            awaitOffThread(current, what);
            return;
        }
        if (!current.essential.isDone()) {
            LOGGER.warn("[RocketStart] {} während des wesentlichen Reloads, Warten nicht möglich", what);
            return;
        }
        LOGGER.info("[RocketStart] {} vor dem Ende des Hintergrund-Ladens, lade den Rest sofort", what);
        beginWait(current, what);
        current.blocking = true;
        try {
            long lastProgress = System.nanoTime();
            while (!backgroundDone(current)) {
                if (current.queue.run(URGENT_BUDGET_NANOS) > 0) {
                    lastProgress = System.nanoTime();
                } else {
                    current.queue.await(TimeUnit.MILLISECONDS.toNanos(5));
                    if (System.nanoTime() - lastProgress > STALL_NANOS) {
                        LOGGER.error("[RocketStart] Hintergrund-Laden kommt nicht voran, fahre ohne Warten fort");
                        return;
                    }
                }
            }
        } finally {
            current.blocking = false;
        }
        // Continuations run with the next frame, not inside the caller.
        finish(minecraft, current);
    }

    private static void awaitOffThread(Run current, String what) {
        beginWaitCounterOnly(current, what);
        try {
            current.finishedFuture.get(STALL_NANOS, TimeUnit.NANOSECONDS);
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
        } catch (ExecutionException | TimeoutException error) {
            LOGGER.warn("[RocketStart] Warten auf das Hintergrund-Laden abgebrochen ({})", what);
        }
    }

    private static void finish(Minecraft minecraft, Run current) {
        if (current.finished) return;
        current.finished = true;
        current.wantsOverlay = false;
        endWait(current);
        writePending(false);
        current.finishedFuture.complete(null);

        Throwable failure = failure(current.deferred);
        long essentialMs = millis(current.startNanos, current.essentialNanos);
        long totalMs = millis(current.startNanos, current.deferredNanos);
        if (failure == null) {
            status = "fertig";
            RocketStart.mark("Hintergrund-Ressourcen fertig");
            LOGGER.info("[RocketStart] Menü zuerst: wesentlicher Teil {} ms, Hintergrundteil fertig nach {} ms, "
                    + "Apply im Hintergrund {} ms, Wartezeit {} ms, bis zum Menü angehalten {} ms ({} Frames)", essentialMs, totalMs,
                    TimeUnit.NANOSECONDS.toMillis(current.queue.busyNanos()), TimeUnit.NANOSECONDS.toMillis(current.waitNanos),
                    TimeUnit.NANOSECONDS.toMillis(current.holdNanos), current.heldFrames);
            return;
        }

        current.failure = String.valueOf(failure);
        if (failure(current.essential) != null) {
            status = "wesentlicher Teil fehlgeschlagen";
            LOGGER.info("[RocketStart] Hintergrund-Laden abgebrochen, weil der wesentliche Reload fehlschlug");
            return;
        }
        status = "Hintergrundteil fehlgeschlagen";
        if (current.fullReloadRequested) {
            LOGGER.warn("[RocketStart] Hintergrund-Laden fehlgeschlagen, der angeforderte Reload lädt alles neu", failure);
            return;
        }
        LOGGER.error("[RocketStart] Hintergrund-Laden der Ressourcen fehlgeschlagen", failure);
        // Same handling as a failed first reload in vanilla (Minecraft.rollbackResourcePacks).
        if (minecraft.getResourcePackRepository().getSelectedIds().size() > 1) {
            minecraft.clearResourcePacksOnError(failure, null, null);
        } else {
            throw new ReportedException(CrashReport.forThrowable(failure, "Ressourcen im Hintergrund laden"));
        }
    }

    private static boolean backgroundDone(Run current) {
        // After a failure, queued barrier tasks of still running preparations no longer matter.
        return current.deferred.isDone() && (current.queue.isEmpty() || current.deferred.done().isCompletedExceptionally());
    }

    private static void runContinuations(Run current) {
        Runnable continuation;
        while ((continuation = current.continuations.poll()) != null) continuation.run();
    }

    private static void showOverlay(Minecraft minecraft, Run current) {
        if (current.overlay != null || !current.essential.isDone() || overlay(minecraft) != null) return;
        var loading = new LoadingOverlay(minecraft, current.deferred, MenuFirst::ignoreResult, true);
        current.overlay = loading;
        setOverlay(minecraft, loading);
    }

    private static void ignoreResult(Optional<Throwable> result) {
        // Failures of the background reload are handled in finish().
    }

    private static void beginWait(Run current, String what) {
        current.urgent = true;
        if (current.waitSince < 0L) {
            current.waitSince = System.nanoTime();
            current.waits++;
        }
        synchronized (current.waitReasons) {
            current.waitReasons.add(what);
        }
    }

    private static void beginWaitCounterOnly(Run current, String what) {
        current.urgent = true;
        synchronized (current.waitReasons) {
            current.waitReasons.add(what);
        }
    }

    private static void endWait(Run current) {
        if (current.waitSince >= 0L) {
            current.waitNanos += System.nanoTime() - current.waitSince;
            current.waitSince = -1L;
        }
    }

    private static Throwable failure(ReloadInstance reload) {
        CompletableFuture<?> done = reload.done();
        if (!done.isCompletedExceptionally()) return null;
        try {
            done.join();
            return null;
        } catch (CompletionException error) {
            return error.getCause() != null ? error.getCause() : error;
        } catch (RuntimeException error) {
            return error;
        }
    }

    private static long millis(long start, long end) {
        return end < 0L ? -1L : TimeUnit.NANOSECONDS.toMillis(end - start);
    }

    private static String name(PreparableReloadListener listener) {
        try {
            return listener.getName();
        } catch (RuntimeException error) {
            return listener.getClass().getName();
        }
    }

    private static void disable(String reason) {
        try {
            marker().disable(fingerprint(), reason);
        } catch (Exception error) {
            LOGGER.warn("[RocketStart] Menü zuerst: Marker-Datei nicht schreibbar", error);
        }
    }

    private static void writePending(boolean pending) {
        try {
            marker().pending(pending);
        } catch (Exception error) {
            LOGGER.warn("[RocketStart] Menü zuerst: Marker-Datei nicht schreibbar", error);
        }
    }

    private static synchronized MenuFirstMarker marker() {
        if (marker == null) {
            Path dir = FabricLoader.getInstance().getGameDir().resolve("rocketstart");
            marker = new MenuFirstMarker(dir);
        }
        return marker;
    }

    private static synchronized String fingerprint() throws NoSuchAlgorithmException {
        if (fingerprint == null) {
            List<String> mods = new ArrayList<>();
            FabricLoader.getInstance().getAllMods().forEach(mod ->
                    mods.add(mod.getMetadata().getId() + "@" + mod.getMetadata().getVersion().getFriendlyString()));
            fingerprint = MenuFirstMarker.fingerprintOf(mods);
        }
        return fingerprint;
    }

    private static Overlay overlay(Minecraft minecraft) {
        //? if >=26.2 {
        return minecraft.gui.overlay();
        //?} else {
        /*return minecraft.getOverlay();
        *///?}
    }

    private static void setOverlay(Minecraft minecraft, Overlay overlay) {
        //? if >=26.2 {
        minecraft.gui.setOverlay(overlay);
        //?} else {
        /*minecraft.setOverlay(overlay);
        *///?}
    }

    private static void setScreen(Minecraft minecraft, Screen screen) {
        //? if >=26.2 {
        minecraft.gui.setScreen(screen);
        //?} else {
        /*minecraft.setScreen(screen);
        *///?}
    }

    // ---- statistics ----

    public static Map<String, Object> reportSection() {
        var section = new LinkedHashMap<String, Object>();
        Run current = run;
        section.put("status", status);
        if (current == null) return section;
        section.put("wesentlicheListener", current.essentialCount);
        section.put("verschobeneListener", current.deferredNames.size());
        section.put("verschoben", current.deferredNames);
        section.put("wesentlicherTeilMs", millis(current.startNanos, current.essentialNanos));
        section.put("hintergrundFertigMs", millis(current.startNanos, current.deferredNanos));
        long essentialEnd = current.essentialNanos;
        long deferredEnd = current.deferredNanos;
        section.put("hintergrundNachMenüMs", essentialEnd < 0L || deferredEnd < 0L ? -1L
                : TimeUnit.NANOSECONDS.toMillis(Math.max(0L, deferredEnd - essentialEnd)));
        section.put("applyImHintergrundMs", TimeUnit.NANOSECONDS.toMillis(current.queue.busyNanos()));
        section.put("applyBisMenüAngehaltenMs", TimeUnit.NANOSECONDS.toMillis(current.holdNanos));
        section.put("applyBisMenüAngehaltenFrames", current.heldFrames);
        long wait = current.waitNanos + (current.waitSince >= 0L ? System.nanoTime() - current.waitSince : 0L);
        section.put("wartezeitMs", TimeUnit.NANOSECONDS.toMillis(wait));
        section.put("wartevorgänge", current.waits);
        synchronized (current.waitReasons) {
            section.put("wartegründe", List.copyOf(current.waitReasons));
        }
        section.put("verletzung", current.violation);
        if (current.failure != null) section.put("fehler", current.failure);
        return section;
    }
}
