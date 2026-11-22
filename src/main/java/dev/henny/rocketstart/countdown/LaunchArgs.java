package dev.henny.rocketstart.countdown;

import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Builds the argument list Minecraft parses after the start signal. Mirrors Fabric Loader's
 * client argument processing so the result matches a regular Fabric launch.
 */
public final class LaunchArgs {
    private LaunchArgs() {}

    /** An option as it appears on the command line; {@code value} is null for flags. */
    record Option(String key, String value, int start, int length) {}

    public static final class Mismatch extends Exception {
        private final List<String> keys;

        Mismatch(List<String> keys) {
            super("Abweichende Startargumente: " + String.join(", ", keys), null, false, false);
            this.keys = List.copyOf(keys);
        }

        public List<String> keys() {
            return keys;
        }
    }

    public static List<String> resolve(List<String> standby, List<String> go, StandbyProtocol.Mode mode) throws Mismatch {
        List<String> result;
        Set<String> goKeys = keys(go);
        if (mode == StandbyProtocol.Mode.MERGE) {
            result = new ArrayList<>(standby);
            for (String key : goKeys) result = without(result, key);
            result.addAll(go);
        } else {
            result = new ArrayList<>(go);
        }

        List<String> mismatched = new ArrayList<>();
        // These values were consumed before the wait (Fabric game dir, Main's launch version).
        String standbyGameDir = value(standby, "gameDir");
        String gameDir = value(result, "gameDir");
        if (gameDir == null) {
            if (standbyGameDir != null) result = withValue(result, "gameDir", standbyGameDir);
        } else if (standbyGameDir != null && !samePath(standbyGameDir, gameDir)) {
            mismatched.add("gameDir");
        }
        String standbyVersion = value(standby, "version");
        String version = value(result, "version");
        if (version == null) {
            result = withValue(result, "version", standbyVersion != null ? standbyVersion : "Fabric");
        } else if (standbyVersion != null && !standbyVersion.equals(version)) {
            mismatched.add("version");
        }
        if (!mismatched.isEmpty()) throw new Mismatch(mismatched);

        if (value(result, "accessToken") == null) result = withValue(result, "accessToken", "FabricMC");
        if (goKeys.contains("versionType")) {
            result = withValue(result, "versionType", fabricVersionType(value(result, "versionType")));
        } else if (mode == StandbyProtocol.Mode.REPLACE) {
            result = withValue(result, "versionType", "Fabric");
        }
        return result;
    }

    static String fabricVersionType(String versionType) {
        if (versionType == null || versionType.equalsIgnoreCase("release")) return "Fabric";
        if (versionType.endsWith("Fabric")) return versionType;
        return versionType + "/Fabric";
    }

    static boolean samePath(String first, String second) {
        try {
            return Path.of(first).toAbsolutePath().normalize().equals(Path.of(second).toAbsolutePath().normalize());
        } catch (InvalidPathException invalid) {
            return first.equals(second);
        }
    }

    static List<Option> options(List<String> args) {
        List<Option> options = new ArrayList<>();
        for (int i = 0; i < args.size(); i++) {
            String arg = args.get(i);
            if (!isOption(arg)) continue;
            String name = arg.substring(2);
            int equals = name.indexOf('=');
            if (equals >= 0) {
                options.add(new Option(name.substring(0, equals), name.substring(equals + 1), i, 1));
            } else if (i + 1 < args.size() && !isOption(args.get(i + 1))) {
                options.add(new Option(name, args.get(i + 1), i, 2));
                i++;
            } else {
                options.add(new Option(name, null, i, 1));
            }
        }
        return options;
    }

    private static boolean isOption(String arg) {
        return arg.startsWith("--") && arg.length() > 2;
    }

    static Set<String> keys(List<String> args) {
        Set<String> keys = new HashSet<>();
        for (Option option : options(args)) keys.add(option.key());
        return keys;
    }

    /** Last value wins, like joptsimple's {@code valueOf} for single-valued options. */
    static String value(List<String> args, String key) {
        String value = null;
        for (Option option : options(args)) {
            if (option.key().equals(key)) value = option.value();
        }
        return value;
    }

    /** Key to value, flags map to an empty string (Fabric's convention). */
    public static Map<String, String> optionMap(List<String> args) {
        Map<String, String> map = new LinkedHashMap<>();
        for (Option option : options(args)) map.put(option.key(), Objects.requireNonNullElse(option.value(), ""));
        return map;
    }

    static List<String> without(List<String> args, String key) {
        List<String> result = new ArrayList<>(args.size());
        int next = 0;
        for (Option option : options(args)) {
            if (!option.key().equals(key)) continue;
            result.addAll(args.subList(next, option.start()));
            next = option.start() + option.length();
        }
        result.addAll(args.subList(next, args.size()));
        return result;
    }

    /** Puts the option in front, so a dangling option at the end cannot swallow it as its value. */
    static List<String> withValue(List<String> args, String key, String value) {
        List<String> result = new ArrayList<>(args.size() + 2);
        result.add("--" + key);
        result.add(value);
        result.addAll(without(args, key));
        return result;
    }
}
