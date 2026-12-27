package dev.matriarchwill.forge;

import dev.matriarchwill.fire.FireSupport;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Explosion;
import net.minecraft.world.level.Level;

/** Native explosives can share a shooter. Bind only the matching synchronous offset explosion. */
public final class OrdnanceHooks {
    private OrdnanceHooks() {}
    private record Offset(Entity projectile,Level level,Entity source,double x,double y,double z) {}
    private static final ThreadLocal<Offset> CURRENT=new ThreadLocal<>();
    private static final ThreadLocal<ForgeTactics> ACTIVE=new ThreadLocal<>();
    static final String MARK="matriarchwill:ordnance";
    static void install(ForgeTactics host) { ACTIVE.set(host); }
    static void uninstall(ForgeTactics host) { if (ACTIVE.get()==host) ACTIVE.remove(); }

    /** Bind one exact entity before the event fires, commit evidence only after successful admission. */
    public static boolean add(FireSupport.Shot shot,Level level,Entity entity) {
        if (shot==null) return level.addFreshEntity(entity);
        var host=ACTIVE.get();
        if (!(level instanceof ServerLevel server) || host==null || !host.prepareLaunch(shot,server,entity)) return false;
        try {
            boolean entered=server.addFreshEntity(entity);
            if (host.admitted(entity)) return true;
            if (entered) throw new IllegalStateException("Unverified projectile admission");
            host.failed(entity);
            return false;
        } catch (RuntimeException | LinkageError uncertain) {
            // An event subscriber can throw after insertion. Never discard an admitted entity's guard.
            host.admitted(entity);
            throw uncertain;
        }
    }

    /** A cancelled Forge explosion must never be followed by a direct native terrain conversion. */
    public static boolean canConvert(Object value,int radius) {
        if (!(value instanceof Entity entity) || entity.level().isClientSide) return true;
        var host=ACTIVE.get();
        if (host==null) return !entity.getPersistentData().contains(MARK);
        return host.canConvert(entity,radius);
    }

    public static Explosion explode(Object projectile,Level level,Entity source,double x,double y,double z,
                                    float radius,Level.ExplosionInteraction mode) {
        var prior=CURRENT.get();
        CURRENT.set(new Offset((Entity)projectile,level,source,x,y,z));
        try { return level.explode(source,x,y,z,radius,mode); }
        finally {
            if (prior==null) CURRENT.remove();
            else CURRENT.set(prior);
        }
    }

    static Entity identify(Level level,Explosion explosion) {
        var offset=CURRENT.get();
        var p=explosion.getPosition();
        var source=explosion.getDirectSourceEntity();
        if (offset==null || offset.level!=level || offset.source!=source || p.x!=offset.x || p.y!=offset.y || p.z!=offset.z)
            return source;
        CURRENT.remove();
        return offset.projectile;
    }
}
