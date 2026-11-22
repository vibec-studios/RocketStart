package me.pepperbell.continuity.client.resource;

import java.util.Set;
import java.util.concurrent.CompletableFuture;
import net.minecraft.resources.Identifier;

/** Test stand-in for Continuity's context interface (same name, field and method as in Continuity 3.0.x). */
public interface SpriteLoaderLoadContext {
    ThreadLocal<SpriteLoaderLoadContext> THREAD_LOCAL = new ThreadLocal<>();

    CompletableFuture<Set<Identifier>> getExtraIdsFuture(Identifier atlasId);
}
