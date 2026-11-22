package dev.henny.rocketstart.countdown;

import java.util.List;
import java.util.Map;
import net.fabricmc.loader.impl.FabricLoaderImpl;
import net.fabricmc.loader.impl.util.Arguments;

/** Keeps {@code FabricLoader.getLaunchArguments} in sync with the arguments sent at the start signal. */
final class FabricLaunchArguments {
    private FabricLaunchArguments() {}

    static boolean update(List<String> args) {
        if (args.isEmpty()) return false;
        try {
            Arguments arguments = FabricLoaderImpl.INSTANCE.getGameProvider().getArguments();
            if (arguments == null) return false;
            Map<String, String> options = LaunchArgs.optionMap(args);
            for (String key : List.copyOf(arguments.keys())) {
                if (!options.containsKey(key)) arguments.remove(key);
            }
            options.forEach(arguments::put);
            return true;
        } catch (Throwable failure) {
            // Loader internals; a mismatch here only affects mods that read launch arguments.
            Countdown.warnOnce("Fabric-Startargumente konnten nicht aktualisiert werden ("
                    + failure.getClass().getSimpleName() + ")", null);
            return false;
        }
    }
}
