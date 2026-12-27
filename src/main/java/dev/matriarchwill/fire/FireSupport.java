package dev.matriarchwill.fire;

import com.google.gson.JsonObject;
import dev.matriarchwill.api.WorldBridgePort.BlockPos;
import dev.matriarchwill.core.AimKind;
import dev.matriarchwill.registry.BombardAim;
import dev.matriarchwill.registry.BombardConfig;
import static dev.matriarchwill.core.Protocol.*;

/** Scope one synchronous, already authorized native weapon invocation. Never retain a target. */
public final class FireSupport {
    private FireSupport() {}
    public record Point(double x, double y, double z) {
        public Point {
            require(Double.isFinite(x) && Double.isFinite(y) && Double.isFinite(z)
                    && Math.abs(x) < 30000000 && Math.abs(z) < 30000000 && Math.abs(y) < 30000000);
        }
        public BlockPos block() { return new BlockPos((int)Math.floor(x), (int)Math.floor(y), (int)Math.floor(z)); }
    }
    public interface Guidance {
        boolean matriarchwill$matches(Point point);
        void matriarchwill$point(Point point);
    }
    public interface Weapon {
        /** Called only by the adapter after native part, cooldown, authority and impact checks. */
        Boolean matriarchwill$fire(Point point, float nativePower);
    }

    public interface ArmedWeapon extends Weapon {
        /** Adapter must confirm the native release phase as well as the impact gate. */
        Boolean matriarchwill$release(Point point, BombardConfig cfg, boolean releasePhase);
    }

    private static Double axis(JsonObject a, String key) {
        if (!a.has(key)) return null;
        var p = scalar(a, key);
        require(p.isNumber() && Double.isFinite(p.getAsDouble()));
        return p.getAsDouble();
    }
    public static BombardAim aim(JsonObject a) {
        only(a, "kind", "x", "y", "z", "range_min", "range_max");
        AimKind kind = AimKind.valueOf(string(a,"kind"));
        if (kind == AimKind.XYZ) require(!a.has("range_min") && !a.has("range_max"));
        else require(a.has("range_min") && a.has("range_max") && axis(a,"range_min") < axis(a,"range_max"));
        var aim = new BombardAim(kind, axis(a,"x"), axis(a,"y"), axis(a,"z"),
                axis(a,"range_min"), axis(a,"range_max"));
        return aim;
    }
    /** Uniform subinterval centers, independent of terrain, living entities and sight. */
    public static Point point(BombardAim aim, int round, int rounds) {
        require(round >= 1 && round <= rounds && rounds <= 20);
        double free = 0;
        if (aim.kind() != AimKind.XYZ) {
            require(aim.rangeMin() != null && aim.rangeMax() != null && aim.rangeMin() < aim.rangeMax());
            free = aim.rangeMin() + (aim.rangeMax() - aim.rangeMin()) * ((round - 0.5) / rounds);
        }
        return new Point(aim.x() == null ? free : aim.x(), aim.y() == null ? free : aim.y(), aim.z() == null ? free : aim.z());
    }

    public static final class Shot {
        private final Object actor;
        private final Point point;
        private Object bomb;
        private boolean guided, aimed;
        private Boolean fired;
        Shot(Object actor, Point point) { this.actor = actor; this.point = point; }
        public double dy(double origin) { return point.y - origin; }
    }
    private static final ThreadLocal<Shot> ACTIVE = new ThreadLocal<>();

    public static Boolean invoke(Object actor, Point point, Runnable nativeCall) {
        if (ACTIVE.get() != null) return false;
        Shot shot = new Shot(actor, point);
        ACTIVE.set(shot);
        try {
            nativeCall.run();
            return shot.fired;
        } finally { ACTIVE.remove(); }
    }

    /** A separate shot scope per native projectile, with one receipt for the whole volley. */
    public static Boolean volley(java.util.function.IntPredicate more,java.util.function.Supplier<Boolean> shot) {
        boolean fired = false, unknown = false;
        for (int i=0;more.test(i);i++) {
            Boolean added = shot.get();
            if (added == null) { unknown = true; break; }
            fired |= added;
        }
        if (fired) return true;
        return unknown ? null : Boolean.FALSE;
    }

    public static Point currentPoint() {
        Shot s = ACTIVE.get();
        return s == null ? null : s.point;
    }
    public static Point emptyPoint(Object actor) {
        Shot s = ACTIVE.get();
        require(s != null && s.actor == actor);
        return s.point;
    }
    public static Shot begin(Object shooter, Object marker, double height) {
        Shot s = ACTIVE.get();
        return s != null && s.actor == shooter && marker == null ? s : null;
    }
    public static boolean active(Shot shot,Object actor,Point point) {
        return shot!=null && shot==ACTIVE.get() && shot.actor==actor && shot.point.equals(point);
    }
    public static void capture(Shot s, Object bomb) {
        if (s == ACTIVE.get() && bomb instanceof Guidance g) {
            s.bomb = bomb;
            g.matriarchwill$point(s.point);
            s.guided = g.matriarchwill$matches(s.point);
        }
    }
    public static Point redirectPoint(Shot s, Object shooter, Object marker, Object bomb, Point nativeVector,
                                      float speed, float spread) {
        if (s == null || s != begin(shooter, marker, 0) || s.bomb != bomb || !s.guided) return null;
        s.aimed = Float.isFinite(speed) && Float.isFinite(spread) && speed > 0 && spread >= 0;
        // The coordinate redirects already supplied all three doubles to the native trajectory.
        return nativeVector;
    }
    public static boolean permitLaunch(Shot s, Object entity, boolean guidedWeapon) {
        return s == null || s == ACTIVE.get() && (!guidedWeapon || s.guided && s.aimed && s.bomb == entity);
    }
    public static boolean after(Shot s, boolean entered) {
        if (s != null && s == ACTIVE.get()) s.fired = entered;
        return entered;
    }
}
