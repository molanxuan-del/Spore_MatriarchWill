package dev.matriarchwill.registry;

import com.google.gson.JsonObject;
import dev.matriarchwill.config.GovernanceSnapshot;
import dev.matriarchwill.core.SensoryChannel;
import dev.matriarchwill.core.UnitCapability;
import java.util.Objects;
import java.util.Set;
import static dev.matriarchwill.core.Protocol.*;

/** Authorized snapshot only. No live world references, hidden targets or direct entity access. */
public record RuleEvalContext(String unitRef, long nowTick, Set<SensoryChannel> channels,
                              Set<UnitCapability> capabilities, GovernanceSnapshot governance,
                              JsonObject evidence) {
    public RuleEvalContext {
        id(unitRef);
        require(nowTick >= 0);
        channels = Set.copyOf(channels);
        capabilities = Set.copyOf(capabilities);
        Objects.requireNonNull(governance);
        evidence = evidence.deepCopy();
    }

    @Override public JsonObject evidence() { return evidence.deepCopy(); }
}
