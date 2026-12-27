package dev.matriarchwill.tactics;

import dev.matriarchwill.behavior.MatriarchTargetGoal;
import java.util.*;
import net.minecraft.world.level.pathfinder.Path;
import dev.matriarchwill.tactics.LegionManager.Command;
import dev.matriarchwill.tactics.LegionManager.Execution;
import net.minecraft.world.entity.player.Player;
import java.util.function.*;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;

/** Bypasses species exclusions only for a valid order. Unknown allegiance fails closed. */
public final class IndiscriminateTargetGoal extends MatriarchTargetGoal {
    private record Owned(String order,int revision,Path path,LivingEntity target,FormationPlanner.Point destination) {}
    private static final Map<Mob,Owned> OWNERS = new WeakHashMap<>();
    public static boolean ownsLeg(Mob mob,String order,int revision) {
        var state=OWNERS.get(mob);
        return state!=null && state.path!=null && state.target==null && Objects.equals(state.order,order)
                && state.revision==revision && (mob.getNavigation().isDone() || mob.getNavigation().getPath()==state.path);
    }
    public static void clear(Mob mob,String order,int revision) {
        var state = OWNERS.get(mob);
        if (state == null || !Objects.equals(order,state.order) || revision != state.revision) return;
        OWNERS.remove(mob);
        if (state.path != null && mob.getNavigation().getPath()==state.path) mob.getNavigation().stop();
        if (state.target != null && mob.getTarget()==state.target) mob.setTarget(null);
    }
    public static List<LivingEntity> visible(Mob mob,double radius,Predicate<LivingEntity> nonInfected) {
        return visible(mob,radius,nonInfected,mob::hasLineOfSight);
    }
    public static List<LivingEntity> visible(Mob mob,double radius,Predicate<LivingEntity> nonInfected,
                                              Predicate<LivingEntity> witnessed) {
        if (!Double.isFinite(radius) || radius<=0 || !mob.isAlive() || mob.level().isClientSide) return List.of();
        double reach = Math.min(radius,mob.getAttributeValue(net.minecraft.world.entity.ai.attributes.Attributes.FOLLOW_RANGE));
        return mob.level().getEntitiesOfClass(LivingEntity.class,mob.getBoundingBox().inflate(reach),
                e -> e!=mob && e.isAlive() && !e.isSpectator() && !e.isInvisible()
                        && !(e instanceof Player player && player.isCreative()) && !mob.isAlliedTo(e)
                        && e.distanceToSqr(mob)<=reach*reach && nonInfected.test(e) && witnessed.test(e));
    }
    /** Forge Field.issue implementation. The callback must only resolve a still-visible,
     * confirmed non-infected unit. A lost witness yields coordinates, never an entity path. */
    public static Execution issue(Mob mob, Command cmd, boolean permit,
                                  Function<String,Optional<LivingEntity>> visibleEnemy) {
        return issue(mob,cmd,permit,visibleEnemy,mob::hasLineOfSight);
    }
    public static Execution issue(Mob mob, Command cmd, boolean permit,
                                  Function<String,Optional<LivingEntity>> visibleEnemy,Predicate<LivingEntity> witnessed) {
        if (!mob.isAlive() || mob.level().isClientSide || mob.isNoAi()) return Execution.UNKNOWN;
        LivingEntity target = cmd.visibleTarget() == null ? null : visibleEnemy.apply(cmd.visibleTarget())
                .filter(e -> e != mob && e.isAlive() && !e.isSpectator() && !mob.isAlliedTo(e)
                        && !(e instanceof Player p && p.isCreative()) && e.level() == mob.level() && witnessed.test(e))
                .orElse(null);
        if (cmd.visibleTarget()!=null && (target==null || !canEngage(mob))) return Execution.UNKNOWN;
        if (!cmd.hold() && !permit) return Execution.UNKNOWN;
        var prior = OWNERS.get(mob);
        var nav = mob.getNavigation();
        if (prior!=null && (!Objects.equals(prior.order,cmd.orderId()) || prior.revision!=cmd.revision()))
            return Execution.UNKNOWN;
        if (mob.getTarget()!=null && mob.getTarget()!=target && (prior==null || mob.getTarget()!=prior.target))
            return Execution.UNKNOWN;
        if (!nav.isDone() && (prior==null || nav.getPath()!=prior.path)) return Execution.UNKNOWN;
        Path path = null;
        if (cmd.hold()) {
            if (prior!=null && prior.path!=null && prior.path==nav.getPath()) nav.stop();
        } else if (prior!=null && prior.path!=null && prior.path==nav.getPath() && !nav.isDone()
                && !nav.isStuck() && prior.destination.distance(cmd.point())<1.5) {
            path=prior.path;
        } else {
            var proposed=SegmentNavigation.propose(mob,cmd.point());
            if (proposed==null || !nav.moveTo(proposed,1)) return Execution.BLOCKED;
            path=nav.getPath();
            if (path==null) return Execution.BLOCKED;
        }
        LivingEntity ownedTarget = prior == null ? null : prior.target;
        if (mob.getTarget()!=target) {
            mob.setTarget(target);
            ownedTarget = mob.getTarget()==target ? target : null;
        }
        if (cmd.orderId()!=null) OWNERS.put(mob,new Owned(cmd.orderId(),cmd.revision(),path,ownedTarget,path!=null && prior!=null && path==prior.path ? prior.destination : cmd.point()));
        if (mob.getTarget()!=target) {
            if (cmd.orderId()!=null) clear(mob,cmd.orderId(),cmd.revision());
            return Execution.UNKNOWN;
        }
        return Execution.APPLIED;
    }

    public IndiscriminateTargetGoal(Mob mob, Supplier<List<LivingEntity>> legalSight,
                                     BooleanSupplier active, Predicate<LivingEntity> confirmedNonInfected) {
        super(mob, () -> legalSight.get().stream()
                .sorted(java.util.Comparator.comparingDouble(mob::distanceToSqr)).toList(),
                active, confirmedNonInfected);
    }
}
