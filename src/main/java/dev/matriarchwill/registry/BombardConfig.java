package dev.matriarchwill.registry;

import dev.matriarchwill.config.GovernanceSnapshot;
import dev.matriarchwill.core.GriefMode;
import static dev.matriarchwill.core.Protocol.*;

/** Per-round authorization. Server gamerules, territorial and impact checks remain mandatory. */
public record BombardConfig(String orderId, int round, boolean allowArmedNuke, GovernanceSnapshot governance) {
    public BombardConfig {
        id(orderId);
        require(round >= 1 && round <= 20 && governance != null);
    }

    public boolean armedNukePermitted() {
        return allowArmedNuke && governance.allowArmedNukeBombard()
                && governance.structureGriefMode() != GriefMode.SAFE_BASE;
    }
}
