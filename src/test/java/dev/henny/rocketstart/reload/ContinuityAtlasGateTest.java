package dev.henny.rocketstart.reload;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicInteger;
import me.pepperbell.continuity.client.resource.SpriteLoaderLoadContext;
import net.minecraft.resources.Identifier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class ContinuityAtlasGateTest {
    private static final Identifier BLOCKS = Identifier.withDefaultNamespace("blocks");

    @AfterEach
    void clear() {
        SpriteLoaderLoadContext.THREAD_LOCAL.remove();
    }

    @Test
    void withoutContextTheExecutorStaysTheSame() {
        Executor executor = Runnable::run;
        assertSame(executor, ContinuityAtlasGate.gate(BLOCKS, executor));
    }

    @Test
    void readyFutureNeedsNoGate() {
        SpriteLoaderLoadContext.THREAD_LOCAL.set(atlas -> CompletableFuture.completedFuture(Set.of()));
        Executor executor = Runnable::run;
        assertSame(executor, ContinuityAtlasGate.gate(BLOCKS, executor));
    }

    @Test
    void taskIsSubmittedOnlyAfterTheExtraIdsAreLoaded() {
        var extraIds = new CompletableFuture<Set<Identifier>>();
        var asked = new ArrayList<Identifier>();
        SpriteLoaderLoadContext.THREAD_LOCAL.set(atlas -> {
            asked.add(atlas);
            return extraIds;
        });
        List<Runnable> submitted = new ArrayList<>();
        Executor gated = ContinuityAtlasGate.gate(BLOCKS, submitted::add);
        var ran = new AtomicInteger();
        gated.execute(ran::incrementAndGet);
        assertEquals(List.of(BLOCKS), asked);
        assertEquals(0, submitted.size());

        extraIds.complete(Set.of());
        assertEquals(1, submitted.size());
        submitted.getFirst().run();
        assertEquals(1, ran.get());
    }

    @Test
    void failedFutureStillSubmitsAndRejectionRunsInline() {
        var extraIds = new CompletableFuture<Set<Identifier>>();
        SpriteLoaderLoadContext.THREAD_LOCAL.set(atlas -> extraIds);
        Executor gated = ContinuityAtlasGate.gate(BLOCKS, task -> {
            throw new RejectedExecutionException("shut down");
        });
        var ran = new AtomicInteger();
        gated.execute(ran::incrementAndGet);
        extraIds.completeExceptionally(new IllegalStateException("broken ctm file"));
        assertEquals(1, ran.get());
    }
}
