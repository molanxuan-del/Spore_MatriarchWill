package dev.matriarchwill.tactics;

import dev.matriarchwill.tactics.FormationPlanner.Point;
import java.util.OptionalInt;
import java.util.function.IntPredicate;

/** Pick one bounded 3-D segment. The original destination belongs to the order, never to the navigator. */
public final class WaypointPlanner {
    private WaypointPlanner() {}

    public static Point step(Point from,Point destination,double followRange) {
        double step=Math.max(8,Math.min(24,followRange*.75));
        double distance=from.distance(destination);
        if (distance<=step) return destination;
        double scale=step/distance;
        return new Point(from.x()+(destination.x()-from.x())*scale,from.y()+(destination.y()-from.y())*scale,
                from.z()+(destination.z()-from.z())*scale);
    }

    /** Try nearest supported elevation, preferring a rise to a drop of equal size. */
    public static OptionalInt ground(int y,IntPredicate walkable) {
        for (int delta=0;delta<=12;delta++) {
            if (walkable.test(y+delta)) return OptionalInt.of(y+delta);
            if (delta!=0 && walkable.test(y-delta)) return OptionalInt.of(y-delta);
        }
        return OptionalInt.empty();
    }

    /** Only continue an already delivered flight leg under a live horizontal radio footprint.
     * This test confers no ground, inventory, sight or new-order authority. */
    public static boolean flightLeg(Point position,Point anchor,int range) {
        return range>=0 && Math.abs(position.x()-anchor.x())<=range && Math.abs(position.z()-anchor.z())<=range;
    }
    public static boolean advances(Point from,Point end,Point destination) {
        return end.distance(destination)+1e-5<from.distance(destination);
    }
}
