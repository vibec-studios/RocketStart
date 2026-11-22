package dev.henny.rocketstart;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import net.minecraft.client.renderer.texture.SpriteContents;
import net.minecraft.client.renderer.texture.atlas.SpriteResourceLoader;
import net.minecraft.client.renderer.texture.atlas.SpriteSource;

public final class StartupAtlasLoader {
    public static final int MIN_SPRITES = 256;
    private static final int MAX_BATCH = 16;

    private StartupAtlasLoader() {}

    public static CompletableFuture<List<SpriteContents>> load(
            SpriteResourceLoader loader, List<SpriteSource.Loader> sprites, Executor executor) {
        int desiredTasks = Math.max(1, Runtime.getRuntime().availableProcessors() * 4);
        int batchSize = Math.clamp(sprites.size() / desiredTasks, 4, MAX_BATCH);
        var batches = new ArrayList<CompletableFuture<List<SpriteContents>>>();
        for (int from = 0; from < sprites.size(); from += batchSize) {
            var batch = sprites.subList(from, Math.min(from + batchSize, sprites.size()));
            try {
                batches.add(CompletableFuture.supplyAsync(() -> loadBatch(batch, loader), executor));
            } catch (RejectedExecutionException failure) {
                batches.add(CompletableFuture.failedFuture(failure));
                break;
            }
        }

        RocketStart.LOGGER.info("[RocketStart] {} Sprites auf {} Startaufgaben verteilt", sprites.size(), batches.size());
        return CompletableFuture.allOf(batches.toArray(CompletableFuture<?>[]::new)).handle((ignored, failure) -> {
            if (failure != null) {
                for (var batch : batches) {
                    if (!batch.isCompletedExceptionally()) close(batch.join(), failure);
                }
                throw failure instanceof CompletionException wrapped ? wrapped : new CompletionException(failure);
            }

            List<SpriteContents> results = new ArrayList<>(sprites.size());
            for (var batch : batches) results.addAll(batch.join());
            return List.copyOf(results);
        });
    }

    private static List<SpriteContents> loadBatch(List<SpriteSource.Loader> batch, SpriteResourceLoader loader) {
        var loaded = new ArrayList<SpriteContents>(batch.size());
        Throwable failure = null;
        for (var supplier : batch) {
            try {
                SpriteContents contents = supplier.get(loader);
                if (contents != null) loaded.add(contents);
            } catch (RuntimeException | Error error) {
                if (failure == null) failure = error;
                else if (failure != error) failure.addSuppressed(error);
            }
        }
        if (failure != null) {
            close(loaded, failure);
            throw new CompletionException(failure);
        }
        return loaded;
    }

    private static void close(List<SpriteContents> sprites, Throwable failure) {
        for (var sprite : sprites) {
            try {
                sprite.close();
            } catch (RuntimeException error) {
                if (error != failure) failure.addSuppressed(error);
            }
        }
    }
}
