package dev.matriarchwill.behavior;

import dev.matriarchwill.api.WorldBridgePort.BlockPos;
import dev.matriarchwill.registry.TacticalDirective;
import java.util.*;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.TagKey;
import net.minecraft.world.Container;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.*;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.common.capabilities.ForgeCapabilities;

/** Slots and authorization are refreshed centrally. Navigation uses the shared path budget. */
public final class MatriarchTacticalGoal extends Goal {
    public interface Orders {
        Optional<TacticalDirective> current();
        boolean valid(TacticalDirective directive);
        Optional<Vec3> point(String ref);
        boolean pathPermit();
        void blocked();
        void perform(TacticalDirective directive);
    }
    private final Mob mob;
    private final Orders orders;
    private TacticalDirective slot;
    private long lastPath = -1;
    private final Map<String,Long> cooldowns = new HashMap<>();

    public MatriarchTacticalGoal(Mob mob, Orders orders) {
        this.mob = mob;
        this.orders = orders;
        setFlags(EnumSet.of(Flag.MOVE,Flag.LOOK));
    }
    public static MatriarchTacticalGoal install(Mob mob, Orders orders) {
        var goal = new MatriarchTacticalGoal(mob,orders);
        mob.goalSelector.addGoal(1,goal);
        return goal;
    }
    private boolean active(TacticalDirective d) {
        return d != null && mob.isAlive() && !mob.level().isClientSide
                && d.expiresTick() > mob.level().getGameTime() && orders.valid(d);
    }
    @Override public boolean canUse() {
        slot = orders.current().orElse(null);
        return active(slot);
    }
    @Override public boolean canContinueToUse() { return active(slot) && orders.current().filter(slot::equals).isPresent(); }
    @Override public boolean requiresUpdateEveryTick() { return true; }
    @Override public void stop() { mob.getNavigation().stop(); slot = null; }
    @Override public void tick() {
        if (!canContinueToUse()) { stop(); return; }
        var p = slot.params();
        switch (slot.actionId()) {
            case "hold_position" -> mob.getNavigation().stop();
            case "retreat_to_rally" -> orders.point(p.get("rally_ref").getAsString())
                    .ifPresentOrElse(at -> move(at,p.has("speed_scale") ? p.get("speed_scale").getAsDouble() : 1),
                            () -> mob.getNavigation().stop());
            case "escort_ally" -> orders.point(p.get("ally_ref").getAsString()).ifPresentOrElse(at -> {
                if (mob.position().distanceTo(at) > p.get("max_dist").getAsDouble()) move(at,1);
                else mob.getNavigation().stop();
            }, () -> mob.getNavigation().stop());
            case "flee_from_target","kite_at_range" -> {
                var target = mob.getTarget();
                if (target == null || !target.isAlive() || !mob.hasLineOfSight(target)) { mob.getNavigation().stop(); return; }
                Vec3 delta = mob.position().subtract(target.position());
                boolean kite = slot.actionId().equals("kite_at_range");
                double min = p.get(kite ? "min_dist" : "distance").getAsDouble();
                if (!kite || delta.length() < min) move(mob.position().add(delta.normalize().scale(min)),1);
                else if (delta.length() > p.get("max_dist").getAsDouble()) move(target.position(),1);
                else mob.getNavigation().stop();
            }
            case "trigger_capture_image", "emit_alert" -> {
                long now = mob.level().getGameTime();
                if (now >= cooldowns.getOrDefault(slot.actionId(),0L)) {
                    cooldowns.put(slot.actionId(),now + p.get("cooldown_ticks").getAsInt());
                    orders.perform(slot);
                }
            }
            case "disperse_search" -> orders.point("origin").ifPresent(center -> {
                double angle = mob.getId() * 2.39996323 + (mob.level().getGameTime() / 80) * .71;
                double r = p.get("radius").getAsDouble() * .8;
                move(center.add(Math.sin(angle) * r,0,Math.cos(angle) * r),1);
            });
            default -> orders.perform(slot);
        }
    }
    private void move(Vec3 at, double speed) {
        long now = mob.level().getGameTime();
        if (lastPath >= 0 && now - lastPath < 5 || !orders.pathPermit()) return;
        lastPath = now;
        mob.getLookControl().setLookAt(at.x,at.y,at.z);
        if (!mob.getNavigation().moveTo(at.x,at.y,at.z,speed)) orders.blocked();
    }

    public static final class ForgeSurface implements StructureGriefGuard.Surface {
        private static final TagKey<Block> CORE = TagKey.create(Registries.BLOCK,
                ResourceLocation.fromNamespaceAndPath("matriarchwill","protected_core"));
        @FunctionalInterface public interface Proof {
            StructureGriefGuard.Evidence read(Object level, BlockPos pos, Object actor);
        }
        private final Proof proof;
        public ForgeSurface(Proof proof) { this.proof = proof; }
        @Override public StructureGriefGuard.Evidence evidence(Object level, BlockPos pos, Object actor) {
            return proof.read(level,pos,actor);
        }
        @Override public boolean sensitive(Object level, BlockPos pos) {
            if (!(level instanceof Level world)) return true;
            var at = new net.minecraft.core.BlockPos(pos.x(),pos.y(),pos.z());
            if (!world.getChunkSource().hasChunk(at.getX() >> 4,at.getZ() >> 4)) return true;
            var state = world.getBlockState(at);
            var block = state.getBlock();
            if (block instanceof BedBlock || block instanceof RespawnAnchorBlock || block instanceof Container
                    || state.is(CORE)) return true;
            if (!state.hasBlockEntity()) return false;
            var be = world.getBlockEntity(at);
            if (be == null || be instanceof Container || be.getCapability(ForgeCapabilities.ITEM_HANDLER).isPresent())
                return true;
            for (var side : net.minecraft.core.Direction.values())
                if (be.getCapability(ForgeCapabilities.ITEM_HANDLER,side).isPresent()) return true;
            return false;
        }
    }
}
