package dev.matriarchwill.registry;

import dev.matriarchwill.api.EventBusSink;
import dev.matriarchwill.api.WorldBridgePort;
import dev.matriarchwill.config.GovernanceSnapshot;
import dev.matriarchwill.core.Envelope.ReignScopes;
import dev.matriarchwill.core.Envelope.ToolRequest;
import java.util.ArrayList;
import java.util.Objects;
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

    /** Keep a sealed image private until the receipt, authority, heat and charge have committed. */
    public static final class ReadBatch implements Consumer<Runnable> {
        private final ArrayList<Runnable> marks = new ArrayList<>();
        private Runnable validate, publish, abort;
        @Override public void accept(Runnable mark) { marks.add(mark); }
        public boolean isEmpty() { return marks.isEmpty() && publish == null; }
        public boolean staged() { return publish!=null; }
        public void validate() { if (validate!=null) validate.run(); }
        public void mark() { marks.forEach(Runnable::run); }
        public void publish() {
            if (publish!=null) publish.run();
            abort=null;
        }
        public void abort() { if (abort!=null) abort.run(); }
    }

    public void stageDelivery(Runnable validate, Runnable publish, Runnable abort) {
        if (!(readCommit instanceof ReadBatch batch)) {
            try { validate.run(); publish.run(); }
            catch (RuntimeException failure) { abort.run(); throw failure; }
            return;
        }
        require(batch.publish == null);
        batch.validate = Objects.requireNonNull(validate);
        batch.publish = Objects.requireNonNull(publish);
        batch.abort = Objects.requireNonNull(abort);
    }

    public ToolContext {
        require(nowTick >= 0 && scopes.sessionEpoch().equals(request.sessionEpoch()));
        Objects.requireNonNull(governance);
        Objects.requireNonNull(world);
        Objects.requireNonNull(events);
        Objects.requireNonNull(readCommit);
    }
}
