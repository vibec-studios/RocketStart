package dev.henny.rocketstart.blockstate;

import java.lang.reflect.Array;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import net.minecraft.world.phys.shapes.VoxelShape;

/**
 * Copies every instance field a class declares (mod-added fields included) and expands values whose type is a
 * nested class of the owner, which is how the block state cache object is captured. Field names come from
 * reflection, so this works with any runtime mappings.
 */
public final class StateCacheSnapshot {
    private final Class<?> owner;
    private final List<Field> fields;
    private final Map<Class<?>, List<Field>> nested = new LinkedHashMap<>();

    public StateCacheSnapshot(Class<?> owner) {
        this.owner = owner;
        this.fields = instanceFields(owner);
    }

    public Map<String, Object> capture(Object instance) {
        Map<String, Object> values = new LinkedHashMap<>();
        for (Field field : fields) values.put(field.getName(), copy(read(field, instance)));
        return values;
    }

    private Object copy(Object value) {
        if (value == null) return null;
        Class<?> type = value.getClass();
        if (type.isArray()) {
            int length = Array.getLength(value);
            Object[] copy = new Object[length];
            for (int i = 0; i < length; i++) copy[i] = Array.get(value, i);
            return new ArrayCopy(type, copy);
        }
        if (type.getEnclosingClass() == owner && !type.isEnum()) {
            Map<String, Object> inner = new LinkedHashMap<>();
            for (Field field : nested.computeIfAbsent(type, StateCacheSnapshot::instanceFields)) {
                inner.put(field.getName(), copy(read(field, value)));
            }
            return new NestedCopy(type, inner);
        }
        return value;
    }

    /** Human-readable differences between two captures; empty when they match. */
    public static List<String> differences(Map<String, Object> expected, Map<String, Object> actual) {
        List<String> result = new ArrayList<>();
        compare("", expected, actual, result);
        return result;
    }

    private static void compare(String prefix, Map<String, Object> expected, Map<String, Object> actual, List<String> out) {
        if (!expected.keySet().equals(actual.keySet())) {
            out.add(prefix + "Felder " + expected.keySet() + " != " + actual.keySet());
            return;
        }
        for (Map.Entry<String, Object> entry : expected.entrySet()) {
            String name = prefix + entry.getKey();
            Object a = entry.getValue();
            Object b = actual.get(entry.getKey());
            if (a instanceof NestedCopy na && b instanceof NestedCopy nb && na.type == nb.type) {
                compare(name + ".", na.values, nb.values, out);
            } else if (!same(a, b)) {
                out.add(name + ": " + describe(a) + " != " + describe(b));
            }
        }
    }

    static boolean same(Object a, Object b) {
        if (a == b) return true;
        if (a == null || b == null) return false;
        if (a instanceof VoxelShape sa && b instanceof VoxelShape sb) return sameShape(sa, sb);
        if (a instanceof ArrayCopy ca && b instanceof ArrayCopy cb) {
            if (ca.type != cb.type || ca.values.length != cb.values.length) return false;
            for (int i = 0; i < ca.values.length; i++) if (!same(ca.values[i], cb.values[i])) return false;
            return true;
        }
        if (a instanceof NestedCopy na && b instanceof NestedCopy nb) {
            return na.type == nb.type && differences(na.values, nb.values).isEmpty();
        }
        return Objects.equals(a, b);
    }

    static boolean sameShape(VoxelShape a, VoxelShape b) {
        return a.getClass() == b.getClass() && a.isEmpty() == b.isEmpty() && a.toAabbs().equals(b.toAabbs());
    }

    private static String describe(Object value) {
        if (value instanceof ArrayCopy copy) return java.util.Arrays.toString(copy.values);
        if (value instanceof VoxelShape shape) return shape.getClass().getSimpleName() + shape.toAabbs();
        return String.valueOf(value);
    }

    private static Object read(Field field, Object instance) {
        try {
            return field.get(instance);
        } catch (IllegalAccessException error) {
            throw new IllegalStateException("Feld " + field + " nicht lesbar", error);
        }
    }

    private static List<Field> instanceFields(Class<?> type) {
        List<Field> result = new ArrayList<>();
        for (Field field : type.getDeclaredFields()) {
            if (Modifier.isStatic(field.getModifiers())) continue;
            field.setAccessible(true);
            result.add(field);
        }
        return result;
    }

    record ArrayCopy(Class<?> type, Object[] values) {}

    record NestedCopy(Class<?> type, Map<String, Object> values) {}
}
