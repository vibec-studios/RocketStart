package dev.henny.rocketstart.reload;

import dev.henny.rocketstart.mixin.SharedStateAccessor;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import net.minecraft.server.packs.resources.PreparableReloadListener;
import net.minecraft.util.Unit;

/**
 * Lets both reload halves see one shared state. The essential reload ends with {@link #capture()}, which
 * also runs prepareSharedState of the deferred listeners (vanilla runs it for every listener before any
 * reload starts). The background reload starts with {@link #restore()}, which copies that state, so e.g.
 * the model manager still finds the atlas stitch results of the atlas manager.
 */
final class SharedStateBridge {
    private final List<PreparableReloadListener> deferred;
    private volatile PreparableReloadListener.SharedState essentialState;

    SharedStateBridge(List<PreparableReloadListener> deferred) {
        this.deferred = List.copyOf(deferred);
    }

    PreparableReloadListener capture() {
        return new Step("RocketStartCaptureState") {
            @Override
            public void prepareSharedState(SharedState state) {
                essentialState = state;
                for (PreparableReloadListener listener : deferred) listener.prepareSharedState(state);
            }
        };
    }

    PreparableReloadListener restore() {
        return new Step("RocketStartRestoreState") {
            @Override
            public void prepareSharedState(SharedState state) {
                SharedState source = essentialState;
                if (source == null || source == state) return;
                ((SharedStateAccessor) (Object) state).rocketstart$state()
                        .putAll(((SharedStateAccessor) (Object) source).rocketstart$state());
            }
        };
    }

    private abstract static class Step implements PreparableReloadListener {
        private final String name;

        Step(String name) {
            this.name = name;
        }

        @Override
        public CompletableFuture<Void> reload(SharedState state, Executor taskExecutor, PreparationBarrier barrier, Executor reloadExecutor) {
            return barrier.wait(Unit.INSTANCE).thenAccept(ignored -> {});
        }

        @Override
        public String getName() {
            return name;
        }
    }
}
