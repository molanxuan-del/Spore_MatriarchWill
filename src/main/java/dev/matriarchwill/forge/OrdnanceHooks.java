package dev.matriarchwill.forge;

import dev.matriarchwill.fire.FireSupport;
import dev.matriarchwill.fire.NativeImpact;
import dev.matriarchwill.core.ContactOutcome;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;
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

    public static boolean beforeRelease(Entity actor) {
        var host=ACTIVE.get();
        return host==null || host.beforeRelease(actor);
    }

    // Spore passes the shooter's identity to explodeCircle, but forwards the very same predicate.
    // Carry the projectile on that argument, without a global "current shooter" or a coordinate guess.
    private record Circle(Entity shot,Predicate<Entity> original) implements Predicate<Entity> {
        @Override public boolean test(Entity target) { return original.test(target); }
    }
    public static Predicate<Entity> track(Entity shot,Predicate<Entity> original) {
        return shot.level().isClientSide ? original : new Circle(shot,original);
    }
    public static boolean destroy(ServerLevel level,BlockPos pos,boolean drops,Predicate<Entity> filter) {
        if (!(filter instanceof Circle circle)) return level.destroyBlock(pos,drops);
        var shot=circle.shot();
        var host=ACTIVE.get();
        if (shot.level()!=level || !NativeImpact.allows(shot,pos,0)) {
            if (host!=null) host.writeResult(shot,pos,ContactOutcome.PROTECTED);
            return false;
        }
        boolean existed=!level.getBlockState(pos).isAir();
        boolean result=level.destroyBlock(pos,drops);
        if (host!=null && existed && result && level.getBlockState(pos).isAir())
            host.writeResult(shot,pos,ContactOutcome.BROKEN);
        return result;
    }
    public static void exploded(BlockState state,Level level,BlockPos at,Explosion event) {
        var host=ACTIVE.get();
        if (host==null || !(level instanceof ServerLevel server)) {
            state.onBlockExploded(level,at,event);
            return;
        }
        if (!host.permitsWrite(event,server,at)) {
            host.writeResult(event,at,ContactOutcome.PROTECTED);
            return;
        }
        boolean matched=!state.isAir() && level.getBlockState(at)==state;
        state.onBlockExploded(level,at,event);
        if (matched && level.getBlockState(at).isAir()) host.writeResult(event,at,ContactOutcome.BROKEN);
    }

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
