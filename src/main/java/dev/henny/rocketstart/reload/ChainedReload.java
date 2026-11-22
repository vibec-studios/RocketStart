package dev.henny.rocketstart.reload;

import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;
import net.minecraft.server.packs.resources.ReloadInstance;

/** A reload that was requested while the background part of the first reload was still running. */
public final class ChainedReload implements ReloadInstance {
    private static final float FIRST_SHARE = 0.25F;

    private final ReloadInstance first;
    private final CompletableFuture<Object> done = new CompletableFuture<>();
    private volatile ReloadInstance second;

    public ChainedReload(ReloadInstance first) {
        this.first = first;
    }

    /** Starts the real reload; call on the main thread once the first one has finished. */
    public void start(Supplier<ReloadInstance> next) {
        try {
            ReloadInstance reload = next.get();
            second = reload;
            reload.done().whenComplete((value, failure) -> {
                if (failure != null) done.completeExceptionally(failure);
                else done.complete(value);
            });
        } catch (Throwable failure) {
            done.completeExceptionally(failure);
        }
    }

    public boolean started() {
        return second != null || done.isDone();
    }

    @Override
    public CompletableFuture<?> done() {
        return done;
    }

    @Override
    public float getActualProgress() {
        ReloadInstance reload = second;
        if (reload == null) return first.getActualProgress() * FIRST_SHARE;
        return FIRST_SHARE + (1.0F - FIRST_SHARE) * reload.getActualProgress();
    }
}
