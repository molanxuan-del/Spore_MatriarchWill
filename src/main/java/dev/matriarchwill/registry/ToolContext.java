package dev.matriarchwill.registry;

import dev.matriarchwill.api.EventBusSink;
import dev.matriarchwill.api.WorldBridgePort;
import dev.matriarchwill.config.GovernanceSnapshot;
import dev.matriarchwill.core.Envelope.ReignScopes;
import dev.matriarchwill.core.Envelope.ToolRequest;
import java.util.ArrayList;
import java.util.Objects;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import static dev.matriarchwill.core.Protocol.require;

/** Short-lived, authenticated main-thread context. Never enqueue this or either live port for I/O. */
public record ToolContext(ReignScopes scopes, ToolRequest request, long nowTick,
                          GovernanceSnapshot governance, WorldBridgePort world, EventBusSink events,
                          Consumer<Runnable> readCommit) {
    public ToolContext(ReignScopes scopes, ToolRequest request, long nowTick, GovernanceSnapshot governance,
                       WorldBridgePort world, EventBusSink events) {
        this(scopes, request, nowTick, governance, world, events, Runnable::run);
    }

    /** Register read markers only after preparing a side-effect-free preview, including nested reads. */
    public void afterRead(Runnable mark) { readCommit.accept(mark); }

    /** A single possible file publication, followed by zero or more read markers after settlement. */
    public static final class ReadBatch implements Consumer<Runnable> {
        private final ArrayList<Runnable> marks = new ArrayList<>();
        private BooleanSupplier publish;
        @Override public void accept(Runnable mark) { marks.add(mark); }
        public boolean isEmpty() { return marks.isEmpty() && publish == null; }
        public boolean deliver() { return publish == null || publish.getAsBoolean(); }
        public void mark() { marks.forEach(Runnable::run); }
    }

    /** Defer the rename until the complete receipt and live authority have passed admission. */
    public boolean stageDelivery(BooleanSupplier delivery) {
        if (!(readCommit instanceof ReadBatch batch)) return delivery.getAsBoolean();
        require(batch.publish == null);
        batch.publish = Objects.requireNonNull(delivery);
        return true;
    }

    public ToolContext {
        require(nowTick >= 0 && scopes.sessionEpoch().equals(request.sessionEpoch()));
        Objects.requireNonNull(governance);
        Objects.requireNonNull(world);
        Objects.requireNonNull(events);
        Objects.requireNonNull(readCommit);
    }
}
