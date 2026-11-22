package dev.henny.rocketstart;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.concurrent.CompletionException;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.client.renderer.texture.atlas.SpriteSource;
import org.junit.jupiter.api.Test;

class StartupAtlasLoaderTest {
    @Test
    void batchesTasksAndFinishesSuppliersAfterOneFails() {
        int spriteCount = StartupAtlasLoader.MIN_SPRITES + 4;
        var sprites = new ArrayList<SpriteSource.Loader>();
        var read = new AtomicInteger();
        var submitted = new AtomicInteger();
        var failure = new IllegalStateException("Unreadable sprite");
        sprites.add(loader -> {
            read.incrementAndGet();
            throw failure;
        });
        for (int i = 1; i < spriteCount; i++) {
            sprites.add(loader -> {
                read.incrementAndGet();
                return null;
            });
        }

        var result = StartupAtlasLoader.load(null, sprites, task -> {
            submitted.incrementAndGet();
            task.run();
        });
        var error = assertThrows(CompletionException.class, result::join);

        assertEquals(spriteCount, read.get());
        assertTrue(submitted.get() < spriteCount);
        assertSame(failure, error.getCause());
    }
}
