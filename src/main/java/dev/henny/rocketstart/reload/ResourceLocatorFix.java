package dev.henny.rocketstart.reload;

import dev.henny.rocketstart.RocketStart;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Linear replacement for {@code CompositeResourcePack.locateFiles} of resource-locator-api (see
 * ResourceLocatorFilesMixin). Only used for the exact class file that was verified (SHA-256 pin), only while
 * {@code Tuple} keeps identity equality, and only if the fields it reads are present; otherwise the original runs.
 * {@code -Drocketstart.resourceLocatorFix=false} restores the original quadratic collection.
 *
 * <p>Verified original (resource-locator-api 0.6.3-drex+1.21.11):
 * <pre>
 * Set result = new ObjectArraySet();
 * for (PackResources pack : resourcePacks)
 *     for (String namespace : pack.getNamespaces(type))
 *         pack.listResources(type, namespace, path, (id, supplier) -> result.add(new Tuple(id, supplier)));
 * return result;
 * </pre>
 */
public final class ResourceLocatorFix {
    private static final Logger LOGGER = LoggerFactory.getLogger("RocketStart");
    private static final boolean SWITCH = !"false".equalsIgnoreCase(System.getProperty("rocketstart.resourceLocatorFix"));
    /** Raw class file of CompositeResourcePack in resource-locator-api 0.6.3-drex+1.21.11. */
    static final Set<String> VERIFIED_SHA256 = Set.of("c391d4eeae33d50ae1b47ad212e3fc2af77463ac80cd6f7b1fa847fcde6dc269");
    private static final AtomicBoolean LOGGED = new AtomicBoolean();
    private static volatile Boolean identityTuples;
    private static volatile Class<?> checkedType;
    private static volatile Field packsField;
    private static volatile Field typeField;

    private ResourceLocatorFix() {}

    /** Every listed file in listing order, or null if the original implementation must run. */
    public static Set<?> locate(Object composite, String path) {
        //? if <26.2 {
        /*if (!SWITCH || !RocketStart.enabled() || !identityTuples() || !prepared(composite.getClass())) return null;
        java.util.Collection<?> packs;
        net.minecraft.server.packs.PackType type;
        try {
            packs = (java.util.Collection<?>) packsField.get(composite);
            type = (net.minecraft.server.packs.PackType) typeField.get(composite);
        } catch (ReflectiveOperationException | RuntimeException error) {
            return null;
        }
        long start = System.nanoTime();
        Set<net.minecraft.util.Tuple<net.minecraft.resources.Identifier,
                net.minecraft.server.packs.resources.IoSupplier<InputStream>>> files =
                new it.unimi.dsi.fastutil.objects.ObjectLinkedOpenHashSet<>();
        for (Object raw : packs) {
            net.minecraft.server.packs.PackResources pack = (net.minecraft.server.packs.PackResources) raw;
            for (String namespace : pack.getNamespaces(type)) {
                pack.listResources(type, namespace, path,
                        (id, supplier) -> files.add(new net.minecraft.util.Tuple<>(id, supplier)));
            }
        }
        report(files.size(), System.nanoTime() - start);
        return files;
        *///?}
        //? if >=26.2 {
        return null;
        //?}
    }

    /**
     * The replacement is only equivalent while {@code Tuple} keeps Object's identity equality: then the original set
     * never drops an element and both return every listed file in listing order.
     */
    static boolean identityTuples() {
        Boolean known = identityTuples;
        if (known == null) {
            boolean result = false;
            //? if <26.2 {
            /*try {
                Class<?> tuple = net.minecraft.util.Tuple.class;
                result = tuple.getMethod("equals", Object.class).getDeclaringClass() == Object.class
                        && tuple.getMethod("hashCode").getDeclaringClass() == Object.class;
            } catch (NoSuchMethodException | RuntimeException error) {
                result = false;
            }
            *///?}
            if (!result) LOGGER.info("[RocketStart] resource-locator-api bleibt original: Tuple hat eigene Gleichheit");
            identityTuples = known = result;
        }
        return known;
    }

    private static synchronized boolean prepared(Class<?> type) {
        if (checkedType == type) return packsField != null;
        checkedType = type;
        packsField = null;
        String sha = sha256(rawClass(type));
        if (sha == null || !VERIFIED_SHA256.contains(sha)) {
            LOGGER.info("[RocketStart] resource-locator-api bleibt original: unbekannte Version von {} (SHA-256 {})",
                    type.getName(), sha == null ? "?" : sha.substring(0, 16));
            return false;
        }
        try {
            Field packs = type.getDeclaredField("resourcePacks");
            Field kind = type.getDeclaredField("type");
            packs.setAccessible(true);
            kind.setAccessible(true);
            if (!java.util.Collection.class.isAssignableFrom(packs.getType())) return false;
            typeField = kind;
            packsField = packs;
            return true;
        } catch (ReflectiveOperationException | RuntimeException error) {
            LOGGER.info("[RocketStart] resource-locator-api bleibt original: Felder nicht lesbar ({})", error.toString());
            return false;
        }
    }

    private static byte[] rawClass(Class<?> type) {
        String resource = type.getName().replace('.', '/') + ".class";
        ClassLoader loader = type.getClassLoader();
        try (InputStream in = loader != null ? loader.getResourceAsStream(resource)
                : ClassLoader.getSystemResourceAsStream(resource)) {
            return in == null ? null : in.readAllBytes();
        } catch (IOException | RuntimeException error) {
            return null;
        }
    }

    static String sha256(byte[] data) {
        if (data == null) return null;
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
        } catch (NoSuchAlgorithmException error) {
            throw new IllegalStateException(error);
        }
    }

    static void report(int files, long nanos) {
        if (LOGGED.compareAndSet(false, true)) {
            LOGGER.info("[RocketStart] resource-locator-api: {} Mod-Dateien in {} ms gesammelt (linear statt quadratisch)",
                    files, nanos / 1_000_000);
        }
    }
}
