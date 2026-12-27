package dev.matriarchwill.tactics;

import dev.matriarchwill.config.GovernanceSnapshot;

public final class PathWorkBudget {
    private long tick = -1;
    private int remaining;
    public void begin(long now, int requested, GovernanceSnapshot g) {
        if (now <= tick) return;
        tick = now;
        remaining = Math.max(0,Math.min(requested,g.maxPathOpsPerTick()));
    }
    public boolean take(long now) {
        if (now != tick || remaining == 0) return false;
        remaining--;
        return true;
    }
}
