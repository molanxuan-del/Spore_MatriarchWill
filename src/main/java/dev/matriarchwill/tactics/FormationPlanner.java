package dev.matriarchwill.tactics;

import com.google.gson.JsonObject;
import static dev.matriarchwill.core.Protocol.*;

public final class FormationPlanner {
    private FormationPlanner() {}
    public enum Formation { LINE, COLUMN, DISPERSED, RESERVE }
    public record Point(double x, double y, double z) {
        public Point { require(Double.isFinite(x) && Double.isFinite(y) && Double.isFinite(z)); }
        public double distance(Point other) { return Math.hypot(Math.hypot(x - other.x,z - other.z),y - other.y); }
        public static Point parse(JsonObject p) {
            return new Point(axis(p,"x"),axis(p,"y"),axis(p,"z"));
        }
        private static double axis(JsonObject p, String name) {
            require(scalar(p,name).isNumber());
            return p.get(name).getAsDouble();
        }
    }

    /** Slot zero is the leader. Orient the front perpendicular to the current travel direction. */
    public static Point slot(Point from, Point center, Formation shape, int index, double radius) {
        require(index >= 0 && radius > 0 && Double.isFinite(radius));
        if (index == 0) return center;
        double dx = center.x - from.x, dz = center.z - from.z;
        double span = Math.hypot(dx,dz);
        double ux = span < .01 ? 0 : dx / span, uz = span < .01 ? 1 : dz / span;
        double side, back = 0;
        switch (shape) {
            case COLUMN -> { side = 0; back = 2.0 * index; }
            case RESERVE -> { side = (index % 4 - 1.5) * 2; back = 4 + 2 * (index / 4); }
            case DISPERSED -> { return search(center,index,0,radius); }
            case LINE -> side = ((index + 1) / 2) * (index % 2 == 0 ? -2.0 : 2.0);
            default -> throw invalid();
        }
        double scale = Math.min(1,radius / Math.max(1,Math.hypot(side,back)));
        return new Point(center.x + (uz * side - ux * back) * scale, center.y,
                center.z - (ux * side + uz * back) * scale);
    }
    public static Point search(Point center, int index, long phase, double radius) {
        double angle = (index + 1) * 2.39996323 + phase * .71;
        double reach = radius * (.35 + .55 * ((index + phase) % 7) / 6.0);
        return new Point(center.x + Math.sin(angle) * reach,center.y,center.z + Math.cos(angle) * reach);
    }
}
