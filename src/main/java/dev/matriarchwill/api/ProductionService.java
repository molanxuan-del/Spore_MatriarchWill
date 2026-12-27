package dev.matriarchwill.api;

import dev.matriarchwill.registry.QueenToolHandler;
import dev.matriarchwill.registry.SpawnReceipt;
import java.util.List;

/** Finite hatch capacity and actual delivery accounting. Record callbacks only once per attempt. */
public interface ProductionService {
    /** Return handler implementations for deploy_and_produce. */
    List<QueenToolHandler> handlers();

    /** Loaded candidates before this tick's energy decision. */
    default int onlineCradles() { return activeCradles(); }
    int activeCradles();
    int queueLength();
    void tickStart(long nowTick);
    void recordSpawn(SpawnReceipt receipt, long nowTick);
    /** Validate product species and template before settling the carrier order. */
    void recordProduct(String carrierRef, String productRef, String species, long nowTick);
}
