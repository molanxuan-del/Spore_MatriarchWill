package dev.matriarchwill.behavior;

import java.util.*;
import java.util.function.*;
import net.minecraft.world.entity.*;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.entity.player.Player;

/** Candidates must be from the current authorized sight list. No polling hidden entity positions. */
public class MatriarchTargetGoal extends Goal {
    private final Mob mob;
    private final Supplier<List<LivingEntity>> seen;
    private final BooleanSupplier active;
    private final Predicate<LivingEntity> allowed;
    private LivingEntity selected;

    public static List<LivingEntity> prioritize(Mob mob, List<LivingEntity> visible, String mode,
                                                 Predicate<LivingEntity> focused, Predicate<LivingEntity> ranged) {
        Comparator<LivingEntity> near = Comparator.comparingDouble(mob::distanceToSqr);
        Comparator<LivingEntity> order = switch (mode) {
            case "focus_list" -> Comparator.comparing(focused.negate()::test).thenComparing(near);
            case "ranged_visible" -> Comparator.comparing(ranged.negate()::test).thenComparing(near);
            case "nearest" -> near;
            default -> throw new IllegalArgumentException();
        };
        return visible.stream().filter(mob::hasLineOfSight).sorted(order).toList();
    }

    public MatriarchTargetGoal(Mob mob, Supplier<List<LivingEntity>> seen, BooleanSupplier active,
                                Predicate<LivingEntity> allowed) {
        this.mob = mob;
        this.seen = seen;
        this.active = active;
        this.allowed = allowed;
        setFlags(EnumSet.of(Flag.TARGET));
    }
    public void install() { mob.targetSelector.addGoal(0,this); }
    private boolean eligible(LivingEntity e) {
        return e != null && e != mob && e.isAlive() && !e.isSpectator() && !(e instanceof Player p && p.isCreative())
                && e.level() == mob.level() && !mob.isAlliedTo(e) && allowed.test(e) && mob.hasLineOfSight(e);
    }
    @Override public boolean canUse() {
        if (!active.getAsBoolean() || !mob.isAlive() || mob.level().isClientSide) return false;
        selected = seen.get().stream().filter(this::eligible).findFirst().orElse(null);
        return selected != null;
    }
    @Override public boolean canContinueToUse() {
        return selected != null && active.getAsBoolean() && seen.get().contains(selected) && eligible(selected);
    }
    @Override public void start() { if (canContinueToUse()) mob.setTarget(selected); }
    @Override public boolean requiresUpdateEveryTick() { return true; }
    @Override public void tick() {
        if (!canContinueToUse()) stop();
        else if (mob.getTarget() != selected) mob.setTarget(selected);
    }
    @Override public void stop() {
        if (selected != null && mob.getTarget() == selected) mob.setTarget(null);
        selected = null;
    }
}
