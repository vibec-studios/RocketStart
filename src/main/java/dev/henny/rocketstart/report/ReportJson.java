package dev.henny.rocketstart.report;

import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import java.lang.reflect.Array;
import java.nio.file.Path;
import java.util.Map;
import java.util.Optional;

/** Converts plain maps, lists and scalars into JSON without Gson reflection, so arbitrary values cannot break it. */
public final class ReportJson {
    private static final int MAX_DEPTH = 32;

    private ReportJson() {}

    public static String write(Object value) {
        return new GsonBuilder().setPrettyPrinting().serializeNulls().disableHtmlEscaping().create().toJson(toJson(value));
    }

    static JsonElement toJson(Object value) {
        return toJson(value, 0);
    }

    private static JsonElement toJson(Object value, int depth) {
        if (value == null) return JsonNull.INSTANCE;
        if (value instanceof JsonElement element) return element;
        if (depth > MAX_DEPTH) return new JsonPrimitive(String.valueOf(value));
        if (value instanceof Boolean bool) return new JsonPrimitive(bool);
        if (value instanceof Double number && !Double.isFinite(number)) return new JsonPrimitive(number.toString());
        if (value instanceof Float number && !Float.isFinite(number)) return new JsonPrimitive(number.toString());
        if (value instanceof Number number) return new JsonPrimitive(number);
        if (value instanceof CharSequence || value instanceof Character) return new JsonPrimitive(value.toString());
        if (value instanceof Enum<?> constant) return new JsonPrimitive(constant.name());
        // Path is Iterable over its name elements; it should read as one string.
        if (value instanceof Path path) return new JsonPrimitive(path.toString());
        if (value instanceof Optional<?> optional) return toJson(optional.orElse(null), depth + 1);
        if (value instanceof Map<?, ?> map) {
            JsonObject object = new JsonObject();
            for (var entry : map.entrySet()) object.add(String.valueOf(entry.getKey()), toJson(entry.getValue(), depth + 1));
            return object;
        }
        if (value instanceof Iterable<?> iterable) {
            JsonArray array = new JsonArray();
            for (Object element : iterable) array.add(toJson(element, depth + 1));
            return array;
        }
        if (value.getClass().isArray()) {
            JsonArray array = new JsonArray();
            int length = Array.getLength(value);
            for (int i = 0; i < length; i++) array.add(toJson(Array.get(value, i), depth + 1));
            return array;
        }
        return new JsonPrimitive(value.toString());
    }
}
