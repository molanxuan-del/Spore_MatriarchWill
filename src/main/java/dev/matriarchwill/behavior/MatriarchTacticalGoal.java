package dev.matriarchwill.behavior;

import dev.matriarchwill.api.WorldBridgePort.BlockPos;
import dev.matriarchwill.registry.TacticalDirective;
import dev.matriarchwill.tactics.FormationPlanner.Point;
import dev.matriarchwill.tactics.SegmentNavigation;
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
        Optional<Vec3> ally(String ref);
        Optional<Vec3> approach(TacticalDirective directive);
        boolean visible(net.minecraft.world.entity.LivingEntity target);
        boolean pathPermit();
        void blocked();
        void perform(TacticalDirective directive);
        void executed(TacticalDirective directive);
        boolean performConfirmed(TacticalDirective directive);
    }
    private static final Map<Mob,TacticalDirective> ATTACK = new WeakHashMap<>();
    public static void attackToggle(Mob actor,TacticalDirective toggle) {
        if (toggle == null) ATTACK.remove(actor);
        else {
            DefaultBehaviorBlocks.AttackPolicy.from(toggle);
            ATTACK.put(actor,toggle);
        }
    }
    public static boolean meleeAllowed(Mob actor) { return policy(actor).meleeAllowed(); }
    public static boolean rangedAllowed(Mob actor) { return policy(actor).rangedAllowed(); }
    private static DefaultBehaviorBlocks.AttackPolicy policy(Mob actor) {
        var toggle = ATTACK.get(actor);
        if (toggle != null && actor.level().getGameTime() >= toggle.expiresTick()) {
            ATTACK.remove(actor);
            toggle = null;
        }
        return DefaultBehaviorBlocks.AttackPolicy.from(toggle);
    }
    private net.minecraft.world.level.pathfinder.Path ownedPath;
    private final Mob mob;
    private final Orders orders;
    private TacticalDirective slot;
    private Vec3 destination;
    private long lastPath = -1;
    private final dev.matriarchwill.tactics.WaypointPlanner.FlightSteps steps=
            new dev.matriarchwill.tactics.WaypointPlanner.FlightSteps();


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
    public boolean travelling() {
        return slot!=null && ownedPath!=null && destination!=null && mob.getNavigation().getPath()==ownedPath;
    }
    private void stopOwned() {
        if (ownedPath != null && mob.getNavigation().getPath() == ownedPath) mob.getNavigation().stop();
        steps.reset();
        ownedPath = null;
        destination=null;
    }
    @Override public void stop() { stopOwned(); slot = null; }
    @Override public void tick() {
        if (!canContinueToUse()) { stop(); return; }
        var p = slot.params();
        switch (slot.actionId()) {
            case "hold_position" -> {
                stopOwned();
                if (mob.getNavigation().isDone()) orders.executed(slot);
            }
            case "toggle_native_attack" -> { attackToggle(mob,slot); orders.executed(slot); }
            case "bombard_wall" -> { if (rangedAllowed(mob)) orders.perform(slot); }
            case "breach_path" -> {
                if (!meleeAllowed(mob)) { stopOwned(); return; }
                var approach=orders.approach(slot);
                if (approach.isPresent()) move(approach.get(),1);
                else { stopOwned(); orders.perform(slot); }
            }
            case "retreat_to_rally" -> orders.point(p.get("rally_ref").getAsString())
                    .ifPresentOrElse(at -> move(at,p.has("speed_scale") ? p.get("speed_scale").getAsDouble() : 1),
                            this::stopOwned);
            case "escort_ally" -> orders.ally(p.get("ally_ref").getAsString()).ifPresentOrElse(at -> {
                if (mob.position().distanceTo(at) > p.get("max_dist").getAsDouble()) move(at,1);
                else { stopOwned(); if (mob.getNavigation().isDone()) orders.executed(slot); }
            }, this::stopOwned);
            case "flee_from_target","kite_at_range" -> {
                var target = mob.getTarget();
                if (target == null || !target.isAlive() || !orders.visible(target)) { stopOwned(); return; }
                Vec3 delta = mob.position().subtract(target.position());
                boolean kite = slot.actionId().equals("kite_at_range");
                double min = p.get(kite ? "min_dist" : "distance").getAsDouble();
                if (!kite || delta.length() < min) move(mob.position().add(delta.normalize().scale(min)),1);
                else if (delta.length() > p.get("max_dist").getAsDouble()) move(target.position(),1);
                else { stopOwned(); if (mob.getNavigation().isDone()) orders.executed(slot); }
            }
            case "trigger_capture_image", "emit_alert" -> orders.performConfirmed(slot);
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
        var nav=mob.getNavigation();
        if (!nav.isDone()) {
            if (!travelling()) return;
            if (!nav.isStuck() && destination!=null && destination.distanceToSqr(at)<2.25) return;
        }
        if (lastPath >= 0 && now - lastPath < 5 || !orders.pathPermit()) return;
        lastPath = now;
        mob.getLookControl().setLookAt(at.x,at.y,at.z);
        var proposed=SegmentNavigation.propose(mob,new Point(at.x,at.y,at.z),steps);
        if (proposed==null || !nav.moveTo(proposed,speed) || nav.getPath()==null) {
            if (!steps.retry()) orders.blocked();
        } else {
            steps.reset();
            ownedPath=nav.getPath();
            destination=at;
            if (!slot.actionId().equals("breach_path")) orders.executed(slot);
        }
    }

    public static final class ForgeSurface implements StructureGriefGuard.Surface {
        private static final TagKey<Block> CORE = TagKey.create(Registries.BLOCK,
                ResourceLocation.fromNamespaceAndPath("matriarchwill","protected_core"));
        @FunctionalInterface public interface Proof {
            StructureGriefGuard.Evidence read(Object level, BlockPos pos, Object actor);
        }
        @FunctionalInterface public interface Obstacle {
            StructureGriefGuard.Obstruction read(Object level,BlockPos pos,Object actor);
        }
        private final Proof proof;
        private final Obstacle obstacle;
        public ForgeSurface(Proof proof) { this(proof,(level,pos,actor) -> null); }
        public ForgeSurface(Proof proof,Obstacle obstacle) { this.proof=proof; this.obstacle=obstacle; }
        @Override public StructureGriefGuard.Evidence evidence(Object level, BlockPos pos, Object actor) {
            var seen=proof.read(level,pos,actor);
            boolean visible=seen==StructureGriefGuard.Evidence.VISIBLE || seen==StructureGriefGuard.Evidence.VISIBLE_OBSTRUCTION;
            var hit=obstacle.read(level,pos,actor);
            if (hit!=null) return hit.evidence(pos,visible);
            return visible ? StructureGriefGuard.Evidence.VISIBLE : StructureGriefGuard.Evidence.NONE;
        }
        @Override public StructureGriefGuard.ObservedBlock observedBlock(Object level,BlockPos pos) {
            if (!(level instanceof Level world) || !world.getChunkSource().hasChunk(pos.x()>>4,pos.z()>>4)) return null;
            var at=new net.minecraft.core.BlockPos(pos.x(),pos.y(),pos.z());
            var state=world.getBlockState(at);
            if (state.isAir()) return null;
            var key=net.minecraftforge.registries.ForgeRegistries.BLOCKS.getKey(state.getBlock());
            if (key==null) return null;
            return new StructureGriefGuard.ObservedBlock(key.toString(),state.getDestroySpeed(world,at),tag -> {
                var name=ResourceLocation.tryParse(tag);
                return name!=null && state.is(TagKey.create(Registries.BLOCK,name));
            });
        }
        @Override public boolean sensitive(Object level, BlockPos pos) { return isSafeBaseProtected(level,pos); }
        @Override public boolean isSafeBaseProtected(Object level, BlockPos pos) { return classify(level,pos,true); }
        @Override public boolean isPriorityContainerOrBed(Object level,BlockPos pos) { return classify(level,pos,false); }
        public static boolean protectedAt(Level level,net.minecraft.core.BlockPos pos) {
            return classify(level,new BlockPos(pos.getX(),pos.getY(),pos.getZ()),true);
        }
        private static boolean classify(Object level,BlockPos pos,boolean protective) {
            if (!(level instanceof Level world)) return protective;
            var at = new net.minecraft.core.BlockPos(pos.x(),pos.y(),pos.z());
            if (!world.getChunkSource().hasChunk(at.getX() >> 4,at.getZ() >> 4)) return protective;
            var state = world.getBlockState(at);
            var block = state.getBlock();
            if (block instanceof RespawnAnchorBlock || state.is(CORE)) return protective;
            if (block instanceof BedBlock || block instanceof Container) return true;
            if (!state.hasBlockEntity()) return false;
            var be = world.getBlockEntity(at);
            if (be == null) return protective;
            if (be instanceof Container) return true;
            if (!protective) return false;
            if (be.getCapability(ForgeCapabilities.ITEM_HANDLER).isPresent()) return true;
            for (var side : net.minecraft.core.Direction.values())
                if (be.getCapability(ForgeCapabilities.ITEM_HANDLER,side).isPresent()) return true;
            return false;
        }
    }
}
