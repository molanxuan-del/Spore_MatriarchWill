package dev.matriarchwill.tactics;

import dev.matriarchwill.behavior.MatriarchTargetGoal;
import java.util.List;
import java.util.Optional;
import dev.matriarchwill.tactics.LegionManager.Command;
import dev.matriarchwill.tactics.LegionManager.Execution;
import net.minecraft.world.entity.player.Player;
import java.util.function.*;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;

/** Bypasses species exclusions only for a valid order. Unknown allegiance fails closed. */
public final class IndiscriminateTargetGoal extends MatriarchTargetGoal {
    /** Forge Field.issue implementation. The callback must only resolve a still-visible,
     * confirmed non-infected unit. A lost witness yields coordinates, never an entity path. */
    public static Execution issue(Mob mob, Command cmd, boolean permit,
                                  Function<String,Optional<LivingEntity>> visibleEnemy) {
        if (!mob.isAlive() || mob.level().isClientSide || mob.isNoAi()) return Execution.UNKNOWN;
        LivingEntity target = cmd.visibleTarget() == null ? null : visibleEnemy.apply(cmd.visibleTarget())
                .filter(e -> e != mob && e.isAlive() && !e.isSpectator() && !mob.isAlliedTo(e)
                        && !(e instanceof Player p && p.isCreative()) && e.level() == mob.level() && mob.hasLineOfSight(e))
                .orElse(null);
        if (mob.getTarget() != target) {
            mob.setTarget(target);
            mob.getNavigation().stop();
        }
        if (cmd.hold()) {
            mob.getNavigation().stop();
            return Execution.APPLIED;
        }
        if (!permit) return Execution.UNKNOWN;
        var p = cmd.point();
        var block = net.minecraft.core.BlockPos.containing(p.x(),p.y(),p.z());
        if (mob.level().isOutsideBuildHeight(block)
                || !mob.level().getChunkSource().hasChunk(block.getX() >> 4,block.getZ() >> 4))
            return Execution.BLOCKED;
        var nav = mob.getNavigation();
        if (!nav.moveTo(p.x(),p.y(),p.z(),1) || nav.getPath() == null || !nav.getPath().canReach()) {
            nav.stop();
            return Execution.BLOCKED;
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
