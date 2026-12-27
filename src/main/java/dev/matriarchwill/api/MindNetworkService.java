package dev.matriarchwill.api;

import dev.matriarchwill.api.WorldBridgePort.BlockPos;
import dev.matriarchwill.registry.QueenToolHandler;
import java.util.List;
import java.util.Optional;

/** Network queries never transfer local funds or expose hidden world state. */
public interface MindNetworkService {
    /** Return handler implementations for query_minds, transfer_biomass, set_mind_rule, assign_research, support_mind. */
    List<QueenToolHandler> handlers();

    int onlineCount();
    boolean online(String nodeRef);
    boolean covers(String dimension, BlockPos pos);
    Optional<String> researchNode();
    /** START after sampling and treasury limits, before command admission. */
    void tickStart(long nowTick);
    /** END after authorized evidence arrives. No model wake for local contingencies. */
    void tickEnd(long nowTick);
}
