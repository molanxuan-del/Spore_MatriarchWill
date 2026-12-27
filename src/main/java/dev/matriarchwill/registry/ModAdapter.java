package dev.matriarchwill.registry;

import dev.matriarchwill.api.WorldBridgePort.BlockPos;
import dev.matriarchwill.core.OrganKind;
import java.util.Optional;

/**
 * Native SPI. Object parameters are transient main-thread handles from WorldBridgePort.
 * Only the adapter may inspect or cast them. Optional adapters must not initialize absent mods.
 */
public interface ModAdapter {
    String adapterId();
    boolean isAvailable();
    SpeciesClassification classify(Object entity);
    /** Species owned by this adapter, usable for catalogue queries before an entity is present. */
    default Optional<SpeciesClassification> describe(String species) { return Optional.empty(); }
    boolean isInMatriarchMentalDomain(Object matriarch, Object player);
    boolean wearsMentalProtectionHelmet(Object player);
    Optional<Float> readMatriarchHeat(Object matriarch);
    boolean tryAddMatriarchHeat(Object matriarch, float delta);

    /** A missing actor is represented by null. Uncertain protection must not authorize damage. */
    boolean isProtectedBlock(Object level, BlockPos pos, Object actor);
    SpawnReceipt spawnControlledOrgan(Object level, OrganKind kind, BlockPos pos, SpawnParams params);
    BombardReceipt fireEmptyPoint(Object level, Object shooter, BombardAim aim, BombardConfig cfg);
}
