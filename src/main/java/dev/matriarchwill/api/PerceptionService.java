package dev.matriarchwill.api;

import dev.matriarchwill.core.SensoryChannel;
import dev.matriarchwill.registry.QueenToolHandler;
import java.util.List;

/** Perception gate for legal, timestamped evidence. Reauthorize at delivery and on reread. */
public interface PerceptionService {
    /** Return handler implementations for get_units, query_units, read_intel, observe_unit. */
    List<QueenToolHandler> handlers();

    boolean authorized(String sourceRef, SensoryChannel channel);
    /** Tentative evidence only. Recheck cancellation and source incarnation at END. */
    void stage(EventBusSink.Event event);
    void tickEnd(long nowTick);
}
