package dev.matriarchwill.api;

import java.util.Optional;

/**
 * Main-thread gateway to already loaded objects. The Forge implementation rechecks scope,
 * incarnation and dimension. Native handles are opaque to pure services and never serialized.
 */
public interface WorldBridgePort {
    record BlockPos(int x, int y, int z) {}

    /** Throw before any world access off the owning game thread. */
    void requireMainThread();
    Optional<Object> level(String dimension);
    Optional<Object> entity(String unitRef);
    Optional<String> knownRef(Object entity);
    boolean isLoaded(Object level, BlockPos pos);
    boolean mobGriefing(Object level);
}
