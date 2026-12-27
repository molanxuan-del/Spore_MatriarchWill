package dev.matriarchwill.tactics;

import dev.matriarchwill.tactics.FormationPlanner.Point;
import java.util.OptionalInt;
import java.util.function.IntPredicate;

/** Pick one bounded 3-D segment. The original destination belongs to the order, never to the navigator. */
public final class WaypointPlanner {
    private WaypointPlanner() {}

    public static Point step(Point from,Point destination,double followRange) {
        return limitedStep(from,destination,Math.max(8,Math.min(24,followRange*.75)));
    }

    /** Remember only the next flight step. One invocation consumes one caller-owned permit. */
    public static final class FlightSteps {
        private Point goal;
        private double next=Double.POSITIVE_INFINITY;
        private double attempted;
        public Point candidate(Point from,Point destination,double followRange) {
            if (!destination.equals(goal)) reset();
            goal=destination;
            attempted=Math.min(from.distance(destination),Math.min(next,Math.max(8,Math.min(24,followRange*.75))));
            return limitedStep(from,destination,attempted);
        }
        public boolean retry() {
            if (attempted<=4) { reset(); return false; }
            next=Math.max(4,attempted/2);
            return true;
        }
        public void reset() { goal=null; next=Double.POSITIVE_INFINITY; attempted=0; }
    }

    private static Point limitedStep(Point from,Point destination,double step) {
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
