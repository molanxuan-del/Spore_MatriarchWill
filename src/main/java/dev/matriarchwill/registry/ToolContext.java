package dev.matriarchwill.registry;

import dev.matriarchwill.api.EventBusSink;
import dev.matriarchwill.api.WorldBridgePort;
import dev.matriarchwill.config.GovernanceSnapshot;
import dev.matriarchwill.core.Envelope.ReignScopes;
import dev.matriarchwill.core.Envelope.ToolRequest;
import java.util.Objects;
import static dev.matriarchwill.core.Protocol.require;

/** Short-lived, authenticated main-thread context. Never enqueue this or either live port for I/O. */
public record ToolContext(ReignScopes scopes, ToolRequest request, long nowTick,
                          GovernanceSnapshot governance, WorldBridgePort world, EventBusSink events) {
    public ToolContext {
        require(nowTick >= 0 && scopes.sessionEpoch().equals(request.sessionEpoch()));
        Objects.requireNonNull(governance);
        Objects.requireNonNull(world);
        Objects.requireNonNull(events);
    }
}
