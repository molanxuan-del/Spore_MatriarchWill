package dev.matriarchwill.fire;

import dev.matriarchwill.config.GovernanceSnapshot;
import dev.matriarchwill.registry.ModAdapter;
import java.util.function.Predicate;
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
        return takeover(tick,active,g,charge -> true);
    }
    public Charge preview(GovernanceSnapshot g) {
        long rate = GovernanceSnapshot.toFixed(g.takeoverEPerSec());
        return new Charge(rate / 20 + (fraction+rate%20) / 20,(float)(g.takeoverHeatPerSec()/20));
    }
    public boolean fitsCap(long remainingCapE,GovernanceSnapshot g) {
        return remainingCapE>0 && preview(g).energy()<=remainingCapE;
    }
    public Charge takeover(long tick,boolean active,GovernanceSnapshot g,Predicate<Charge> post) {
        require(tick >= 0);
        if (!active || tick <= lastTick) return new Charge(0, 0);
        long rate = GovernanceSnapshot.toFixed(g.takeoverEPerSec());
        int next = fraction + (int)(rate % 20);
        var charge = preview(g);
        if (!post.test(charge)) return null;
        lastTick = tick;
        fraction = next % 20;
        return charge;
    }

    public static boolean canAfford(ModAdapter adapter, Object queen, float delta, float limit) {
        if (!Float.isFinite(delta) || delta < 0 || !Float.isFinite(limit)) return false;
        return adapter.readMatriarchHeat(queen).filter(h -> h >= 0 && h + delta <= limit).isPresent();
    }
}
