package dev.henny.rocketstart.compat;

import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.function.Predicate;
import net.minecraft.core.Registry;

/**
 * Fabric API's {@code DefaultItemComponentEvents.ModifyContext.modify(Item, ...)} wraps the item in
 * {@code Predicate.isEqual(item)} and then tests every registered item against it. Mods that modify items one by one
 * (Combat Nouveau via Puzzles Lib does this for every item) turn that into a quadratic loop: in a pack with 15000 items
 * it takes tens of seconds on the main thread. This predicate keeps the item visible, so the loop can visit just it.
 * Same result: the loop body ran only for the registered item equal to this one.
 */
public record SingleItemPredicate(Object item) implements Predicate<Object> {
    private static final boolean ENABLED = dev.henny.rocketstart.RocketStart.enabled()
            && !"false".equalsIgnoreCase(System.getProperty("rocketstart.itemComponentFix"));

    private static final java.util.concurrent.atomic.AtomicInteger HITS = new java.util.concurrent.atomic.AtomicInteger();

    /** How many single-item modifications skipped the registry loop. */
    public static int hits() {
        return HITS.get();
    }

    private static volatile java.lang.invoke.MethodHandle byPredicate;

    /**
     * {@code modify(Item, Consumer)} as the interface default does it, {@code modify(Predicate.isEqual(item), ...)},
     * but with a predicate the registry loop recognises.
     */
    public static void modify(Object context, Object item, java.util.function.Consumer<?> consumer) {
        @SuppressWarnings({"rawtypes", "unchecked"})
        java.util.function.BiConsumer<Object, Object> each = (builder, ignored) -> ((java.util.function.Consumer) consumer).accept(builder);
        Predicate<?> predicate = ENABLED && item != null ? new SingleItemPredicate(item) : Predicate.isEqual(item);
        try {
            java.lang.invoke.MethodHandle handle = byPredicate;
            if (handle == null) {
                handle = java.lang.invoke.MethodHandles.publicLookup().findVirtual(contextInterface(context.getClass()), "modify",
                        java.lang.invoke.MethodType.methodType(void.class, Predicate.class, java.util.function.BiConsumer.class));
                byPredicate = handle;
            }
            handle.invoke(context, predicate, each);
        } catch (RuntimeException | Error error) {
            throw error;
        } catch (Throwable error) {
            throw new IllegalStateException("modify(Predicate, BiConsumer) nicht aufrufbar", error);
        }
    }

    private static Class<?> contextInterface(Class<?> type) {
        for (Class<?> candidate : type.getInterfaces()) {
            if (candidate.getName().endsWith("DefaultItemComponentEvents$ModifyContext")) return candidate;
        }
        throw new IllegalStateException("ModifyContext nicht gefunden an " + type);
    }

    @Override
    public boolean test(Object other) {
        return item.equals(other);
    }

    /** The registry iteration of the modify loop: only the item itself when the predicate names a single item. */
    @SuppressWarnings({"rawtypes", "unchecked"})
    public static Iterator<?> iterate(Object registry, Predicate<?> predicate, Iterator<?> all) {
        if (!(predicate instanceof SingleItemPredicate single) || !(registry instanceof Registry typed)) return all;
        if (HITS.getAndIncrement() == 0) {
            org.slf4j.LoggerFactory.getLogger("RocketStart").info(
                    "[RocketStart] Item-Komponenten: Änderungen an einzelnen Items laufen ohne Durchlauf über alle Items");
        }
        return typed.getResourceKey(single.item).isPresent() ? List.of(single.item).iterator() : Collections.emptyIterator();
    }
}
