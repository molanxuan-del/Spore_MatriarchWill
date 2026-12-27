package dev.matriarchwill.tactics;

import dev.matriarchwill.tactics.FormationPlanner.Formation;

/** Retain a single file until the rear has cleared the constriction. */
public final class BridgeNarrowingController {
    private boolean narrow;
    public Formation update(Formation normal, boolean bottleneck, boolean rearClear) {
        if (bottleneck) narrow = true;
        else if (rearClear) narrow = false;
        return narrow ? Formation.COLUMN : normal;
    }
}
