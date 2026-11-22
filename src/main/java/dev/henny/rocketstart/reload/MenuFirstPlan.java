package dev.henny.rocketstart.reload;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

/**
 * Splits the sorted reload listener list of the first resource reload.
 *
 * <p>Rule: known world-only vanilla listeners are deferred. Every listener of unknown origin that comes
 * after the first deferred listener in apply order is deferred too, because it may read its results.
 * Known menu listeners and unknown listeners before the first deferred one stay in the essential part.
 * Relative order inside both parts is kept.
 */
public final class MenuFirstPlan {
    public enum Kind { MENU, WORLD, UNKNOWN }

    public record Result<L>(List<L> essential, List<L> deferred) {
        public boolean defers() {
            return !deferred.isEmpty() && !essential.isEmpty();
        }
    }

    private MenuFirstPlan() {}

    public static <L> Result<L> partition(List<L> listeners, Function<? super L, Kind> classifier) {
        var essential = new ArrayList<L>(listeners.size());
        var deferred = new ArrayList<L>();
        boolean afterWorld = false;
        for (L listener : listeners) {
            Kind kind = classifier.apply(listener);
            if (kind == Kind.WORLD) {
                afterWorld = true;
                deferred.add(listener);
            } else if (kind == Kind.UNKNOWN && afterWorld) {
                deferred.add(listener);
            } else {
                essential.add(listener);
            }
        }
        return new Result<>(List.copyOf(essential), List.copyOf(deferred));
    }
}
