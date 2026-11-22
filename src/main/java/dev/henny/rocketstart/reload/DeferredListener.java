package dev.henny.rocketstart.reload;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import net.minecraft.server.packs.resources.PreparableReloadListener;

/** Runs a listener in the background reload and reports when its apply step is done. */
final class DeferredListener implements PreparableReloadListener {
    private final PreparableReloadListener delegate;
    private final CompletableFuture<Void> applied = new CompletableFuture<>();

    DeferredListener(PreparableReloadListener delegate) {
        this.delegate = delegate;
    }

    PreparableReloadListener delegate() {
        return delegate;
    }

    CompletableFuture<Void> applied() {
        return applied;
    }

    @Override
    public void prepareSharedState(SharedState state) {
        // Already called on the shared state of the essential reload, see SharedStateBridge.
    }

    @Override
    public CompletableFuture<Void> reload(SharedState state, Executor taskExecutor, PreparationBarrier barrier, Executor reloadExecutor) {
        CompletableFuture<Void> reload;
        try {
            reload = delegate.reload(state, taskExecutor, barrier, reloadExecutor);
        } catch (RuntimeException | Error failure) {
            applied.completeExceptionally(failure);
            throw failure;
        }
        return reload.whenComplete((ignored, failure) -> {
            if (failure != null) applied.completeExceptionally(failure);
            else applied.complete(null);
        });
    }

    @Override
    public String getName() {
        return delegate.getName();
    }

    @Override
    public String toString() {
        return delegate.toString();
    }
}
