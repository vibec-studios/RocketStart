package dev.henny.rocketstart.reload;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.Executor;
import net.minecraft.server.packs.resources.PreparableReloadListener;
import net.minecraft.server.packs.resources.ReloadInstance;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ReloadPiecesTest {
    private static final class FakeReload implements ReloadInstance {
        final CompletableFuture<Object> done = new CompletableFuture<>();
        float progress;

        @Override
        public CompletableFuture<?> done() {
            return done;
        }

        @Override
        public float getActualProgress() {
            return progress;
        }
    }

    private static final class FakeListener implements PreparableReloadListener {
        final CompletableFuture<Void> result = new CompletableFuture<>();
        final List<String> calls = new ArrayList<>();

        @Override
        public void prepareSharedState(SharedState state) {
            calls.add("prepareSharedState");
        }

        @Override
        public CompletableFuture<Void> reload(SharedState state, Executor taskExecutor, PreparationBarrier barrier, Executor reloadExecutor) {
            calls.add("reload");
            return result;
        }

        @Override
        public String getName() {
            return "Fake";
        }
    }

    @Test
    void chainedReloadStartsTheSecondReloadAndReportsItsProgress() {
        var first = new FakeReload();
        var second = new FakeReload();
        var chained = new ChainedReload(first);
        first.progress = 1.0F;
        assertEquals(0.25F, chained.getActualProgress(), 1.0E-6F);
        assertFalse(chained.started());

        chained.start(() -> second);
        second.progress = 0.5F;
        assertTrue(chained.started());
        assertEquals(0.625F, chained.getActualProgress(), 1.0E-6F);
        assertFalse(chained.isDone());

        second.done.complete("ok");
        assertTrue(chained.isDone());
        assertEquals("ok", chained.done().join());
    }

    @Test
    void chainedReloadPassesOnFailures() {
        var failing = new ChainedReload(new FakeReload());
        var failure = new IllegalStateException("broken pack");
        failing.start(() -> {
            throw failure;
        });
        assertTrue(failing.done().isCompletedExceptionally());
        var thrown = assertThrows(CompletionException.class, () -> failing.done().join());
        assertSame(failure, thrown.getCause());

        var second = new FakeReload();
        var chained = new ChainedReload(new FakeReload());
        chained.start(() -> second);
        second.done.completeExceptionally(failure);
        assertThrows(CompletionException.class, chained::checkExceptions);
    }

    @Test
    void deferredListenerForwardsReloadButNotTheSharedStateAndReportsTheApply() {
        var listener = new FakeListener();
        var deferred = new DeferredListener(listener);
        var state = new PreparableReloadListener.SharedState(null);

        deferred.prepareSharedState(state);
        CompletableFuture<Void> reload = deferred.reload(state, Runnable::run, null, Runnable::run);
        assertEquals(List.of("reload"), listener.calls);
        assertEquals("Fake", deferred.getName());
        assertFalse(deferred.applied().isDone());

        listener.result.complete(null);
        assertTrue(reload.isDone());
        assertTrue(deferred.applied().isDone());
        assertSame(listener, deferred.delegate());
    }

    @Test
    void deferredListenerReportsFailedApplies() {
        var listener = new FakeListener();
        var deferred = new DeferredListener(listener);
        deferred.reload(new PreparableReloadListener.SharedState(null), Runnable::run, null, Runnable::run);
        listener.result.completeExceptionally(new IllegalStateException("bake failed"));
        assertTrue(deferred.applied().isCompletedExceptionally());
    }

    @Test
    void captureStepPreparesTheSharedStateOfDeferredListeners() {
        var first = new FakeListener();
        var second = new FakeListener();
        var bridge = new SharedStateBridge(List.of(first, second));

        bridge.capture().prepareSharedState(new PreparableReloadListener.SharedState(null));
        assertEquals(List.of("prepareSharedState"), first.calls);
        assertEquals(List.of("prepareSharedState"), second.calls);
    }

    @Test
    void markerIsBoundToTheModSet(@TempDir Path dir) throws Exception {
        var marker = new MenuFirstMarker(dir.resolve("rocketstart"));
        assertNull(marker.disabledReason("mods-a"));

        marker.disable("mods-a", "Modellzugriff");
        assertEquals("Modellzugriff", marker.disabledReason("mods-a"));
        assertNull(marker.disabledReason("mods-b"));
        assertFalse(Files.exists(dir.resolve("rocketstart").resolve(MenuFirstMarker.DISABLED_FILE)));
    }

    @Test
    void interruptedBackgroundReloadDisablesTheNextStart(@TempDir Path dir) throws IOException {
        var marker = new MenuFirstMarker(dir);
        marker.pending(true);
        assertEquals(MenuFirstMarker.INTERRUPTED, marker.disabledReason("mods"));
        assertFalse(Files.exists(dir.resolve(MenuFirstMarker.PENDING_FILE)));

        var clean = new MenuFirstMarker(dir.resolve("clean"));
        clean.pending(true);
        clean.pending(false);
        assertNull(clean.disabledReason("mods"));
    }

    @Test
    void fingerprintIgnoresModOrder() throws Exception {
        assertEquals(MenuFirstMarker.fingerprintOf(List.of("a@1", "b@2")), MenuFirstMarker.fingerprintOf(List.of("b@2", "a@1")));
        assertNotEquals(MenuFirstMarker.fingerprintOf(List.of("a@1", "b@2")), MenuFirstMarker.fingerprintOf(List.of("a@1", "b@3")));
    }
}
