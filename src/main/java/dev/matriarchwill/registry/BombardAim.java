package dev.matriarchwill.registry;

import dev.matriarchwill.core.AimKind;
import static dev.matriarchwill.core.Protocol.require;

/** Missing axes are null. Never infer a missing Y by probing terrain or a hidden target. */
public record BombardAim(AimKind kind, Double x, Double y, Double z, Double rangeMin, Double rangeMax) {
    public BombardAim {
        require(kind != null);
        require((x != null) == (kind != AimKind.YZ) && (y != null) == (kind != AimKind.XZ)
                && (z != null) == (kind != AimKind.XY));
        require(finite(x) && finite(y) && finite(z) && finite(rangeMin) && finite(rangeMax));
        require((rangeMin == null || rangeMin >= 0) && (rangeMax == null || rangeMax >= 0));
        require(rangeMin == null || rangeMax == null || rangeMin <= rangeMax);
    }

    private static boolean finite(Double value) { return value == null || Double.isFinite(value); }
}
