package dev.matriarchwill.fire;

import dev.matriarchwill.config.GovernanceSnapshot;
import dev.matriarchwill.registry.ModAdapter;
import static dev.matriarchwill.core.Protocol.*;

/** One instance per reign. Only successful, active server ticks advance takeover time. */
public final class QueenHeat {
    private long lastTick = -1;
    private int fraction;

    public record Charge(long energy, float heat) {}

    public static float ordinary(GovernanceSnapshot g, long fixedEnergy) {
        require(fixedEnergy >= 0);
        return (float)(fixedEnergy * g.heatPerEnergy() / FIXED_SCALE);
    }

    public Charge takeover(long tick, boolean active, GovernanceSnapshot g) {
        require(tick >= 0);
        if (!active || tick <= lastTick) return new Charge(0, 0);
        lastTick = tick;
        long rate = GovernanceSnapshot.toFixed(g.takeoverEPerSec());
        fraction += (int)(rate % 20);
        long debit = rate / 20 + fraction / 20;
        fraction %= 20;
        return new Charge(debit, (float)(g.takeoverHeatPerSec() / 20));
    }

    public static boolean canAfford(ModAdapter adapter, Object queen, float delta, float limit) {
        if (!Float.isFinite(delta) || delta < 0 || !Float.isFinite(limit)) return false;
        return adapter.readMatriarchHeat(queen).filter(h -> h >= 0 && h + delta <= limit).isPresent();
    }
}
