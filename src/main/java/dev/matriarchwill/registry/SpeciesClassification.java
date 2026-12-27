package dev.matriarchwill.registry;

import dev.matriarchwill.core.UnitCapability;
import dev.matriarchwill.core.UnitTier;
import java.util.Set;
import static dev.matriarchwill.core.Protocol.require;

/** Registry identity and native features. Multipart children and projectiles cannot occupy seats. */
public record SpeciesClassification(String species, UnitTier tier, Set<UnitCapability> capabilities,
                                    boolean multipart, boolean projectile, boolean organoid,
                                    boolean directEligible) {
    public SpeciesClassification {
        require(species != null && !species.isBlank() && tier != null);
        require(!directEligible || (!multipart && !projectile && tier != UnitTier.UNKNOWN));
        capabilities = Set.copyOf(capabilities);
    }
}
