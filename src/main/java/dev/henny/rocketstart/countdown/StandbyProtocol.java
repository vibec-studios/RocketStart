package dev.henny.rocketstart.countdown;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** JSON-lines protocol between the launcher and a waiting instance. */
public final class StandbyProtocol {
    public static final int VERSION = 1;
    public static final int MAX_LINE_BYTES = 1 << 20;
    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().serializeNulls().create();

    private StandbyProtocol() {}

    public enum Action { STATUS, GO, ABORT, ATTACH }

    public enum Mode { REPLACE, MERGE }

    /** One request line. {@link #toString()} never reveals token or arguments. */
    public record Request(String token, Action action, List<String> args, Mode mode) {
        public Request {
            args = List.copyOf(args);
        }

        @Override
        public String toString() {
            return "Request[action=" + action + ", mode=" + mode + ", args=" + args.size() + "]";
        }
    }

    public static final class ProtocolException extends Exception {
        private final String code;

        public ProtocolException(String code, String detail) {
            super(detail, null, false, false);
            this.code = code;
        }

        public String code() {
            return code;
        }
    }

    public static Request parse(String line) throws ProtocolException {
        JsonObject object;
        try {
            JsonElement element = JsonParser.parseString(line);
            if (!element.isJsonObject()) throw new ProtocolException("bad_request", "JSON-Objekt erwartet");
            object = element.getAsJsonObject();
        } catch (JsonParseException | IllegalStateException error) {
            throw new ProtocolException("bad_request", "ungültiges JSON");
        }

        String token = string(object, "token");
        if (token == null) throw new ProtocolException("bad_request", "token fehlt");
        String actionName = string(object, "action");
        if (actionName == null) throw new ProtocolException("bad_request", "action fehlt");
        Action action;
        try {
            action = Action.valueOf(actionName.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException unknown) {
            throw new ProtocolException("unknown_action", "unbekannte action");
        }

        List<String> args = new ArrayList<>();
        JsonElement rawArgs = object.get("args");
        if (rawArgs != null && !rawArgs.isJsonNull()) {
            if (!rawArgs.isJsonArray()) throw new ProtocolException("bad_request", "args muss ein Array sein");
            JsonArray array = rawArgs.getAsJsonArray();
            for (JsonElement element : array) {
                if (!element.isJsonPrimitive() || !element.getAsJsonPrimitive().isString()) {
                    throw new ProtocolException("bad_request", "args darf nur Strings enthalten");
                }
                args.add(element.getAsString());
            }
        }

        Mode mode = Mode.REPLACE;
        String modeName = string(object, "mode");
        if (modeName != null) {
            try {
                mode = Mode.valueOf(modeName.toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException unknown) {
                throw new ProtocolException("bad_request", "mode muss replace oder merge sein");
            }
        }
        return new Request(token, action, args, mode);
    }

    private static String string(JsonObject object, String key) throws ProtocolException {
        JsonElement value = object.get(key);
        if (value == null || value.isJsonNull()) return null;
        if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()) {
            throw new ProtocolException("bad_request", key + " muss ein String sein");
        }
        return value.getAsString();
    }

    /** Compares in time independent of the position of the first difference. */
    public static boolean tokenMatches(String expected, String provided) {
        if (expected == null || provided == null) return false;
        return MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8), provided.getBytes(StandardCharsets.UTF_8));
    }

    public static String newToken(SecureRandom random) {
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        return HexFormat.of().formatHex(bytes);
    }

    public static String json(Map<String, ?> values) {
        return GSON.toJson(values);
    }

    static Map<String, Object> readObject(String json) {
        @SuppressWarnings("unchecked")
        Map<String, Object> map = GSON.fromJson(json, Map.class);
        return map;
    }
}
