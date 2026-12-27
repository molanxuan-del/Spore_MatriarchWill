package dev.matriarchwill.perception;

import dev.matriarchwill.core.UnitTier;
import dev.matriarchwill.registry.SpeciesClassification;
import static dev.matriarchwill.core.UnitCapability.HAS_VIBRATION;

/** Only the receiver survives the native callback. */
public final class VibrationRelay {
    private VibrationRelay() {}

    public static boolean capable(SpeciesClassification type) {
        return type.capabilities().contains(HAS_VIBRATION)
                && (type.tier() == UnitTier.EVOLVED && "spore:charger".equals(type.species())
                || type.tier() == UnitTier.HYPER && "spore:berserker".equals(type.species()));
    }

    public static void receive(PerceptionEngine engine, String receiver, float distance, long tick) {
        if (distance >= 0 && distance <= 20) {
            engine.record(receiver, "vibration", tick, new com.google.gson.JsonObject(), () -> true);
        }
    }
}
