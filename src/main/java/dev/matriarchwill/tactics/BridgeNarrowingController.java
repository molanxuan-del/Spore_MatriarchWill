package dev.matriarchwill.tactics;

import dev.matriarchwill.tactics.FormationPlanner.Formation;

/** Retain a single file until the rear has cleared the constriction. */
public final class BridgeNarrowingController {
    public record Passage(boolean narrow,boolean clear) {}
    private boolean narrow;
    private int clearTicks;
    private double lastPinch = Double.POSITIVE_INFINITY;

    /** Distance remaining to destination at the furthest confirmed pinch, measured along the route. */
    public Formation update(Formation normal,java.util.Collection<LegionManager.Soldier> members,
                            FormationPlanner.Point destination,boolean complete) {
        boolean pinch = false;
        for (var unit : members) if (unit.narrow()) {
            pinch = true;
            lastPinch = Math.min(lastPinch,unit.pos().distance(destination));
        }
        boolean tailPassed = complete && !members.isEmpty() && members.stream().allMatch(unit ->
                unit.rearClear() && unit.pos().distance(destination) <= Math.max(1.5,lastPinch-2));
        return update(normal,pinch,tailPassed);
    }
    public Formation update(Formation normal, boolean bottleneck, boolean rearClear) {
        if (bottleneck || !rearClear) clearTicks = 0;
        if (bottleneck) narrow = true;
        else if (narrow && rearClear && ++clearTicks >= 3) {
            narrow = false;
            lastPinch = Double.POSITIVE_INFINITY;
        }
        return narrow ? Formation.COLUMN : normal;
    }
}
