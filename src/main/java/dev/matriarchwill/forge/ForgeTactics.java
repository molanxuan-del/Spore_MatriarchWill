package dev.matriarchwill.forge;

import com.google.gson.JsonObject;
import dev.matriarchwill.api.WorldBridgePort.BlockPos;
import dev.matriarchwill.behavior.*;
import dev.matriarchwill.core.*;
import dev.matriarchwill.fire.*;
import dev.matriarchwill.perception.ContactFeedbackTracker;
import dev.matriarchwill.perception.PerceptionEngine;
import dev.matriarchwill.registry.*;
import dev.matriarchwill.tactics.*;
import dev.matriarchwill.tactics.FormationPlanner.Point;
import dev.matriarchwill.tactics.LegionManager.*;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.*;
import net.minecraft.world.entity.monster.RangedAttackMob;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.*;
import net.minecraftforge.common.ForgeHooks;
import net.minecraftforge.event.entity.ProjectileImpactEvent;
import net.minecraftforge.event.level.ExplosionEvent;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import java.util.*;
import java.util.function.Consumer;
import static dev.matriarchwill.core.Protocol.*;
import static dev.matriarchwill.forge.ForgeWorld.*;

/** Installs only controllable actors, holds no replacement AI after disconnection. */
public final class ForgeTactics implements NativeImpact.Gate {
    private final ForgeWorld world;
    final MatriarchTacticalGoal.ForgeSurface surface;
    private final Map<String,Control> controls = new LinkedHashMap<>();
    /** Stored only with the projectile, never exposed as a target coordinate. */
    record Directed(BlockPos at,boolean obstructing) {}
    record Proof(String ref, String order, int round, int radius, boolean armed, String epoch,Directed directed) {
        Proof {
            id(ref); id(order); id(epoch);
            require(round>=1 && round<=20 && radius>=0 && radius<=32);
        }
    }
    private final Map<UUID,Proof> ordnance = new LinkedHashMap<>();
    private final Map<Entity,Proof> additions = new IdentityHashMap<>();
    private final Map<Entity,Proof> pendingLaunches = new IdentityHashMap<>();
    // A TumoroidNuke can discard itself after the first of several synchronous offsets.
    private final Map<Entity,Proof> released = new IdentityHashMap<>();
    private record WallContact(BlockPos at, Consumer<BehaviorEngine.Result> feedback) {}
    private final Map<Entity,WallContact> walls = new IdentityHashMap<>();
    private WallContact launchContact;
    Map<UUID,Proof> proofs() { return Map.copyOf(ordnance); }
    void restore(Map<UUID,Proof> values) {
        ordnance.clear();
        if (values!=null) ordnance.putAll(values);
    }
    private record Launch(String ref, FireSupport.Point point, BombardConfig config, int radius, boolean armed, String epoch,Directed directed) {}
    private Launch candidate;
    private String wall;
    private record Swell(SwellIntent intent,int radius,Directed directed,HardnessTier hardness,
                         Consumer<BehaviorEngine.Result> feedback) {}
    private final Map<Mob,Swell> swelling = new IdentityHashMap<>();

    ForgeTactics(ForgeWorld world) {
        this.world=world;
        surface=new MatriarchTacticalGoal.ForgeSurface(this::proof,this::obstacle);
    }
    private QueenAssembly stack() { return world.stack; }
    private long now() { return world.tick(); }
    private static Vec3 vector(Point p) { return new Vec3(p.x(),p.y(),p.z()); }

    boolean protectedAt(ServerLevel level, net.minecraft.core.BlockPos pos, Entity actor) {
        if (!(actor instanceof LivingEntity living) || !world.live(living) || living.level()!=level || !stack().active()
                || !world.isLoaded(level,block(pos))) return true;
        try {
            int spawn = world.server.getSpawnProtectionRadius();
            if (spawn>0 && level==world.server.overworld()) {
                var origin=level.getSharedSpawnPos();
                if (Math.max(Math.abs((long)pos.getX()-origin.getX()),Math.abs((long)pos.getZ()-origin.getZ()))<=spawn) return true;
            }
            if (!world.mobGriefing(level) || TerritoryCheck.denied(level,pos,living)) return true;
            float strength=level.getBlockState(pos).getDestroySpeed(level,pos);
            if (!Float.isFinite(strength) || strength<0) return true;
            if (world.config.current().structureGriefMode()==GriefMode.SAFE_BASE
                    && surface.isSafeBaseProtected(level,block(pos))) return true;
            // Includes the actual MobGriefingEvent and LivingDestroyBlockEvent vetoes, even for air or shell placement.
            return !ForgeHooks.canEntityDestroy(level,pos.immutable(),living);
        } catch (RuntimeException | LinkageError unknown) { return true; }
    }
    private BlockHitResult contact(Mob mob, int range) {
        Vec3 start=mob.getEyePosition(), end=start.add(mob.getViewVector(1).scale(range));
        for (int i=0;i<=range;i++) if (!world.isLoaded(mob.level(),
                block(net.minecraft.core.BlockPos.containing(start.lerp(end,i/(double)range))))) return null;
        var hit=mob.level().clip(new ClipContext(start,end,ClipContext.Block.COLLIDER,ClipContext.Fluid.NONE,mob));
        return hit.getType()==HitResult.Type.BLOCK ? hit : null;
    }
    private static double reach(Mob actor,TacticalDirective d) {
        return StructureGriefGuard.sightRange(d.actionId().equals("bombard_wall"),
                actor.getAttributeValue(net.minecraft.world.entity.ai.attributes.Attributes.FOLLOW_RANGE));
    }
    // Inspect only the first visible surface. Never read a block registry id or tag behind the ray.
    private BlockHitResult firstSurface(Mob mob,Vec3 direction,double range,BlockPos requested) {
        Vec3 start=mob.getEyePosition(), end=start.add(direction.scale(range));
        var from=net.minecraft.core.BlockPos.containing(start);
        var to=net.minecraft.core.BlockPos.containing(end);
        if (range<=0 || !world.isLoaded(mob.level(),block(from))) return null;
        var chunks=mob.level().getChunkSource();
        for (int x=Math.min(from.getX(),to.getX())>>4;x<=Math.max(from.getX(),to.getX())>>4;x++)
            for (int z=Math.min(from.getZ(),to.getZ())>>4;z<=Math.max(from.getZ(),to.getZ())>>4;z++)
                if (!chunks.hasChunk(x,z)) return null;
        var hit=mob.level().clip(new ClipContext(start,end,ClipContext.Block.OUTLINE,ClipContext.Fluid.NONE,mob));
        if (hit.getType()!=HitResult.Type.BLOCK || hit.isInside()) return null;
        var pos=block(hit.getBlockPos());
        if (!StructureGriefGuard.exposed(requested==null ? pos : requested,pos,start.distanceTo(hit.getLocation()),
                range,mob.getViewVector(1).dot(direction)) || !world.isLoaded(mob.level(),pos)) return null;
        // A collider without an outline must not become a window to the next surface.
        var obstacle=mob.level().clip(new ClipContext(start,hit.getLocation().add(direction.scale(.001)),
                ClipContext.Block.COLLIDER,ClipContext.Fluid.NONE,mob));
        if (obstacle.getType()==HitResult.Type.BLOCK && !obstacle.getBlockPos().equals(hit.getBlockPos())) return null;
        return hit;
    }
    private StructureGriefGuard.Evidence proof(Object level,BlockPos pos,Object actor) {
        if (actor instanceof Mob mob && mob.level()==level) {
            var c=controls.get(world.knownRef(mob).orElse(null));
            if (c!=null && c.selected!=null && block(c.selected.getBlockPos()).equals(pos)) {
                var hit=c.verify(c.selection);
                if (hit==null) return StructureGriefGuard.Evidence.NONE;
                return StructureGriefGuard.Evidence.VISIBLE;
            }
            var hit=contact(mob,16);
            if (hit!=null && block(hit.getBlockPos()).equals(pos)) return StructureGriefGuard.Evidence.VISIBLE;
        }
        return StructureGriefGuard.Evidence.NONE;
    }
    private BlockHitResult collision(Mob mob,Vec3 start,Vec3 end) {
        double length=start.distanceTo(end);
        if (!(length>0 && length<=32)) return null;
        var from=net.minecraft.core.BlockPos.containing(start);
        var to=net.minecraft.core.BlockPos.containing(end);
        for (int x=Math.min(from.getX(),to.getX())>>4;x<=Math.max(from.getX(),to.getX())>>4;x++)
            for (int z=Math.min(from.getZ(),to.getZ())>>4;z<=Math.max(from.getZ(),to.getZ())>>4;z++)
                if (!mob.level().getChunkSource().hasChunk(x,z)) return null;
        var hit=mob.level().clip(new ClipContext(start,end,ClipContext.Block.COLLIDER,ClipContext.Fluid.NONE,mob));
        return hit.getType()==HitResult.Type.BLOCK && !hit.isInside() ? hit : null;
    }
    private StructureGriefGuard.Obstruction obstacle(Object level,BlockPos at,Object actor) {
        if (!(actor instanceof Mob mob) || mob.level()!=level || !world.isLoaded(level,at)) return null;
        var c=controls.get(world.knownRef(mob).orElse(null));
        if (c==null || c.mob!=mob || !world.controlled(c.ref)) return null;
        var path=mob.getNavigation().getPath();
        double height=mob.getBbHeight()*.5;
        var center=mob.position().add(0,height,0);
        if (path!=null && !path.isDone() && (c.move.travelling() || c.ordered()
                && IndiscriminateTargetGoal.ownsLeg(mob,c.command.orderId(),c.command.revision()))) {
            var hit=collision(mob,center,path.getNextEntityPos(mob).add(0,height,0));
            if (hit!=null && block(hit.getBlockPos()).equals(at))
                return new StructureGriefGuard.Obstruction(StructureGriefGuard.ObstructionSource.PATH_SEGMENT,at);
        }
        var delta=new Vec3(mob.getX()-mob.xo,0,mob.getZ()-mob.zo);
        if (mob.horizontalCollision && delta.lengthSqr()>1.0e-8) {
            var direction=delta.normalize();
            double reach=mob.getBbWidth()*.5/Math.max(Math.abs(direction.x),Math.abs(direction.z))+.02;
            var hit=collision(mob,center.subtract(delta),center.add(direction.scale(reach)));
            if (hit!=null && block(hit.getBlockPos()).equals(at)
                    && direction.dot(Vec3.atLowerCornerOf(hit.getDirection().getNormal()))<0
                    && mob.getBoundingBox().inflate(.025).contains(hit.getLocation()))
                return new StructureGriefGuard.Obstruction(StructureGriefGuard.ObstructionSource.MOVEMENT_CONTACT,at);
        }
        // Only a target with a current, authorized sighting can provide the other end of the ray.
        var target=mob.getTarget();
        if (stack().perception.authorized(c.ref,SensoryChannel.VISIBLE_TARGET) && enemy(mob,target)) {
            var hit=collision(mob,mob.getEyePosition(),target.getBoundingBox().getCenter());
            if (hit!=null && block(hit.getBlockPos()).equals(at))
                return new StructureGriefGuard.Obstruction(StructureGriefGuard.ObstructionSource.AUTHORIZED_TARGET_RAY,at);
        }
        return null;
    }
    private boolean enemy(Mob mob,LivingEntity other) {
        return world.canSee(mob,other);
    }
    private List<LivingEntity> visible(Mob mob) {
        var current=mob.getTarget();
        var seen=new LinkedHashSet<LivingEntity>();
        if (enemy(mob,current)) seen.add(current);
        seen.addAll(world.visible(mob));
        return List.copyOf(seen);
    }
    /** Probe only loaded walkable lanes across the current path, never infer width from a collision. */
    private static BridgeNarrowingController.Passage passage(net.minecraft.world.entity.Mob mob) {
        var path = mob.getNavigation().getPath();
        if (path == null || path.isDone() || mob.getNavigation().isStuck()) return new BridgeNarrowingController.Passage(false,false);
        var here = mob.blockPosition();
        var forward = path.getNextNodePos().subtract(here);
        if (forward.getX()==0 && forward.getZ()==0) return new BridgeNarrowingController.Passage(false,false);
        var across = Math.abs(forward.getX())>=Math.abs(forward.getZ())
                ? net.minecraft.core.Direction.NORTH : net.minecraft.core.Direction.EAST;
        var level = mob.level();
        int open = 0;
        for (int offset=-1;offset<=1;offset++) {
            var pos = here.relative(across,offset);
            if (!level.getChunkSource().hasChunk(pos.getX()>>4,pos.getZ()>>4)) return new BridgeNarrowingController.Passage(false,false);
            boolean clear = level.getBlockState(pos.below()).isFaceSturdy(level,pos.below(),net.minecraft.core.Direction.UP)
                    && level.noCollision(mob,mob.getBoundingBox().move(pos.getX()-here.getX(),0,pos.getZ()-here.getZ()));
            if (offset==0 && !clear) return new BridgeNarrowingController.Passage(false,false);
            if (clear) open++;
        }
        return new BridgeNarrowingController.Passage(open==1,open==3);
    }
    Optional<Soldier> unit(String ref) {
        if (!(world.get(ref) instanceof Mob mob)) return Optional.empty();
        var type=stack().adapters.classify(mob);
        boolean vigil=type.species().equals("spore:vigil");
        if (!type.directEligible() && !vigil) return Optional.empty();
        boolean linked=world.controlled(ref);
        var sightings=new ArrayList<FocusTracker.Sighting>();
        if (linked && stack().perception.authorized(ref,SensoryChannel.VISIBLE_TARGET)) {
            for (var live : visible(mob)) {
                String target=world.acquireTarget(live);
                if (target!=null) sightings.add(new FocusTracker.Sighting(target,point(live),false,world.spore.nativeTarget(mob,live)));
            }
        }
        var width=passage(mob);
        return Optional.of(new Soldier(ref,type.tier(),vigil,point(mob),linked,width.narrow(),width.clear(),sightings));
    }

    private Control control(String ref, Mob mob) {
        var prior=controls.get(ref);
        if (prior!=null && prior.mob!=mob) remove(ref);
        return controls.computeIfAbsent(ref,key -> new Control(key,mob));
    }
    Execution issue(String ref, Command cmd, boolean permit) {
        if (!(world.get(ref) instanceof Mob mob)) return Execution.UNKNOWN;
        if (!world.controlled(ref)) {
            var prior=controls.get(ref);
            if (prior==null || prior.mob!=mob || !prior.matches(cmd.orderId(),cmd.revision()) || !prior.continuing()
                    || cmd.visibleTarget()!=null) return Execution.UNKNOWN;
        }
        var control=control(ref,mob);
        boolean local=!Objects.equals(stack().legion.orderOf(ref),cmd.orderId());
        if (!local && control.movement().isPresent()) return Execution.UNKNOWN;
        if (control.command!=null && !control.matches(cmd.orderId(),cmd.revision())) control.clearOrder();
        if (local) control.move.stop();
        Execution outcome=IndiscriminateTargetGoal.issue(mob,cmd,permit,key -> Optional.ofNullable(world.get(key))
                .filter(target -> cmd.indiscriminate() || world.spore.nativeTarget(mob,target)),control::visible);
        control.blocked=outcome==Execution.BLOCKED;
        if (outcome==Execution.APPLIED) {
            control.command=cmd;
            control.local=local;
            control.validThrough=now()+(local ? 1200 : 1);
            control.origin=vector(cmd.point());
            world.performed(ref,cmd,false);
        }
        return outcome;
    }
    boolean continuing(String ref) {
        var prior=controls.get(ref);
        return prior!=null && world.get(ref)==prior.mob && prior.continuing();
    }
    void clear(String ref) {
        var c=controls.get(ref);
        if (c!=null && c.command!=null) clear(ref,c.command.orderId(),c.command.revision());
    }
    void clear(String ref,String order,int revision) {
        var c=controls.get(ref);
        if (c==null || !c.matches(order,revision)) return;
        c.clearOrder();
        if (c.directives.isEmpty()) remove(ref);
    }
    void remove(String ref) {
        var c=controls.remove(ref);
        if (c==null) return;
        c.detach();
        cancelSwell(c.mob);
    }
    void release() {
        List.copyOf(controls.keySet()).forEach(this::remove);
        finishContacts();
        walls.clear();
        pendingLaunches.clear();
        launchContact=null;
        candidate=null;
        wall=null;
    }

    void evaluate() {
        var managed=stack().behavior.managed();
        for (var c : List.copyOf(controls.values())) {
            if (!c.valid()) {
                stack().behavior.invalidate(c.ref);
                remove(c.ref);
                continue;
            }
            if (!managed.contains(c.ref)) {
                c.directives=List.of();
                MatriarchTacticalGoal.attackToggle(c.mob,null);
            }
            if (c.local && c.ordered() && c.mob.getNavigation().isDone()) {
                if (c.mob.position().distanceTo(c.origin)<1.5) c.clearOrder();
                else if (stack().legion.pathPermit(now()))
                    c.blocked=IndiscriminateTargetGoal.issue(c.mob,c.command,true,key -> Optional.empty())==Execution.BLOCKED;
            }
            if (c.command!=null && !c.ordered() && (c.local || !Objects.equals(c.command.orderId(),stack().legion.orderOf(c.ref))))
                c.clearOrder();
            if (!managed.contains(c.ref) && c.command==null) remove(c.ref);
        }
        // Divide discovery rays fairly. A retained surface is independently rechecked at action time.
        int index=0, count=Math.max(1,managed.size());
        for (String ref : managed) {
            int rays=Math.min(16,256/count + (Math.floorMod(index++-now(),count)<256%count ? 1 : 0));
            if (!world.controlled(ref) || !(world.get(ref) instanceof Mob mob)) {
                var prior=controls.get(ref);
                if (prior!=null && prior.continuing()) {
                    MatriarchTacticalGoal.attackToggle(prior.mob,null);
                    prior.directives=List.of();
                    stack().behavior.invalidate(ref);
                    continue;
                }
                stack().behavior.invalidate(ref);
                remove(ref);
                continue;
            }
            var c=control(ref,mob);
            boolean urgent=mob.hurtTime>0 || stack().recent(ref).stream().anyMatch(e -> e.seenTick()==now());
            c.directives=stack().behavior.update(c.context(),urgent);
            c.chooseTarget(rays);
            if (c.directives.isEmpty() && c.command==null) { remove(ref); continue; }
            if (!c.local && c.movement().isPresent()) c.clearOrder();
            c.applyExtras();
        }
        for (var actor:List.copyOf(swelling.keySet())) validateSwell(actor);
    }

    private final class Control implements MatriarchTacticalGoal.Orders {
        final String ref;
        final Mob mob;
        final MatriarchTacticalGoal move;
        final MatriarchTargetGoal target;
        List<TacticalDirective> directives=List.of();
        Vec3 origin;
        boolean blocked, local;
        BlockHitResult selected;
        TacticalDirective selection;
        long scanIndex;
        long validThrough=-1;
        Command command;
        Control(String ref,Mob mob) {
            this.ref=ref;
            this.mob=mob;
            origin=mob.position();
            move=MatriarchTacticalGoal.install(mob,this);
            target=new MatriarchTargetGoal(mob,this::priorities,this::targeting,this::allowed,this::visible,
                    chosen -> directive("prioritize_target").ifPresent(this::executed));
            target.install();
        }
        boolean continuing() {
            return command!=null && !local && !command.hold() && command.visibleTarget()==null
                    && stack().legion.mayContinueFlight(ref,command.orderId(),command.revision())
                    && Objects.equals(stack().legion.orderOf(ref),command.orderId())
                    && stack().legion.revisionOf(ref)==command.revision()
                    && IndiscriminateTargetGoal.ownsLeg(mob,command.orderId(),command.revision())
                    && world.flightSignal(mob);
        }
        boolean valid() {
            return stack().active() && world.get(ref)==mob && (world.controlled(ref) || continuing());
        }
        boolean ordered() { return command!=null && now()<=validThrough; }
        Optional<TacticalDirective> directive(String op) {
            return directives.stream().filter(d -> d.actionId().equals(op) && valid(d)).findFirst();
        }
        @Override public boolean visible(LivingEntity target) { return enemy(mob,target); }
        boolean matches(String order,int revision) {
            return command!=null && Objects.equals(order,command.orderId()) && command.revision()==revision;
        }
        void clearOrder() {
            if (command!=null) IndiscriminateTargetGoal.clear(mob,command.orderId(),command.revision());
            command=null;
            validThrough=-1;
            local=false;
        }
        boolean targeting() {
            return valid() && (directive("prioritize_target").isPresent() || ordered() && command.visibleTarget()!=null);
        }
        boolean allowed(LivingEntity candidate) {
            boolean any=directive("prioritize_target").map(TacticalDirective::params)
                    .map(p -> p.has("indiscriminate") && flag(p,"indiscriminate")).orElse(false);
            return enemy(mob,candidate) && (any || ordered() && command.indiscriminate()
                    || world.spore.nativeTarget(mob,candidate));
        }
        List<LivingEntity> priorities() {
            var preference=directive("prioritize_target");
            if (preference.isEmpty()) {
                if (!ordered() || command.visibleTarget()==null) return List.of();
                var enemy=world.get(command.visibleTarget());
                return enemy==null || !allowed(enemy) ? List.of() : List.of(enemy);
            }
            return MatriarchTargetGoal.prioritize(mob,ForgeTactics.this.visible(mob),string(preference.get().params(),"mode"),
                    e -> world.knownRef(e).filter(key -> stack().legion.focused(ref,key)).isPresent(),
                    e -> e instanceof RangedAttackMob || e.getMainHandItem().getItem() instanceof net.minecraft.world.item.ProjectileWeaponItem);
        }
        void detach() {
            mob.goalSelector.removeGoal(move);
            mob.targetSelector.removeGoal(target);
            target.stop();
            move.stop();
            MatriarchTacticalGoal.attackToggle(mob,null);
            clearOrder();
            directives=List.of();
        }
        RuleEvalContext context() {
            JsonObject facts=new JsonObject();
            var perception=stack().perception;
            if (perception.authorized(ref,SensoryChannel.SELF_STATE)) {
                facts.addProperty("on_ground",mob.onGround());
                facts.addProperty("in_water",mob.isInWater());
                facts.addProperty("on_fire",mob.isOnFire());
                world.spore.nativeCooldown(mob).ifPresent(ticks -> facts.addProperty("ability_ready",ticks==0));
            }
            if (perception.authorized(ref,SensoryChannel.SELF_POS)) {
                var rallies=new JsonObject();
                stack().legion.rallies().forEach((name,p) -> rallies.addProperty(name,ForgeWorld.point(mob).distance(p)));
                facts.add("rallies",rallies);
            }
            if (perception.authorized(ref,SensoryChannel.VISIBLE_TARGET)) {
                LivingEntity e=mob.getTarget();
                if (enemy(mob,e)) {
                    String target=world.acquireTarget(e);
                    if (target!=null) facts.addProperty("target_ref",target);
                    facts.addProperty("visible",true);
                    facts.addProperty("target_distance",mob.distanceTo(e));
                    facts.addProperty("target_outside_zone",stack().legion.outsideZone(ref,ForgeWorld.point(e)));
                    facts.addProperty("in_focus_list",world.knownRef(e).filter(k -> stack().legion.focused(ref,k)).isPresent());
                }
            }
            if (perception.authorized(ref,SensoryChannel.BLOCK_CONTACT)) {
                var hit=contact(mob,16);
                var proof=hit==null ? null : obstacle(mob.level(),block(hit.getBlockPos()),mob);
                if (proof!=null) {
                    double distance=mob.getEyePosition().distanceTo(hit.getLocation());
                    if (distance>0) {
                        facts.addProperty("block_distance",distance);
                        facts.addProperty("obstruction_source",proof.source().name());
                    }
                }
            }
            return stack().ruleContext(ref,facts);
        }
        BlockHitResult verify(TacticalDirective d) {
            if (selected==null || d==null || selection==null || !valid(d)
                    || !selection.actionId().equals(d.actionId()) || !selection.params().equals(d.params())
                    || !stack().perception.authorized(ref,SensoryChannel.BLOCK_CONTACT)) return null;
            try {
                var delta=selected.getLocation().subtract(mob.getEyePosition());
                var at=block(selected.getBlockPos());
                var hit=firstSurface(mob,delta.normalize(),Math.min(reach(mob,d),delta.length()+.05),at);
                return hit!=null && matches(hit,d) ? hit : null;
            } catch (RuntimeException | LinkageError unknown) { return null; }
        }
        boolean matches(BlockHitResult hit,TacticalDirective d) {
            var material=surface.observedBlock(mob.level(),block(hit.getBlockPos()));
            return material!=null && material.matches(d.params());
        }
        void chooseTarget(int rays) {
            var directive=directives.stream().filter(d -> DefaultBehaviorBlocks.specific(d.params()))
                    .filter(this::valid).findFirst().orElse(null);
            try {
                if (directive!=null && stack().perception.authorized(ref,SensoryChannel.BLOCK_CONTACT)) {
                    var retained=verify(directive);
                    selected=null;
                    selection=directive;
                    if (retained!=null && select(retained)) return;
                    var view=mob.getViewVector(1).normalize();
                    var right=view.cross(Math.abs(view.y)>.99 ? new Vec3(1,0,0) : new Vec3(0,1,0)).normalize();
                    var up=right.cross(view);
                    for (int i=0;i<rays;i++) {
                        // Sweep a rotating 120 degree cone, including the exact forward ray.
                        long k=scanIndex++;
                        double angle=k*2.399963229728653, cos=1-.5*((k*37)%127)/126;
                        double sin=Math.sqrt(1-cos*cos);
                        Vec3 direction=i==0 && (rays>1 || k%4==0) ? view
                                : view.scale(cos).add(right.scale(sin*Math.cos(angle))).add(up.scale(sin*Math.sin(angle)));
                        var hit=firstSurface(mob,direction,reach(mob,directive),null);
                        if (hit!=null && matches(hit,directive) && select(hit)) return;
                    }
                }
            } catch (RuntimeException | LinkageError unknown) {
                // An unloaded chunk, modded shape or registry failure cannot authorize an action.
            }
            selected=null;
            selection=null;
        }
        boolean select(BlockHitResult hit) {
            selected=hit;
            // This decision can authorize only approach. The attack separately checks its whole footprint.
            if (stack().guard.permitsAction(mob.level(),block(hit.getBlockPos()),mob,0,selection.params(),
                    world.config.current().structureGriefMode())) return true;
            selected=null;
            return false;
        }
        @Override public Optional<Vec3> approach(TacticalDirective d) {
            if (!DefaultBehaviorBlocks.specific(d.params())) return Optional.empty();
            var hit=verify(d);
            if (hit==null || mob.getEyePosition().distanceTo(hit.getLocation())<=2.5) return Optional.empty();
            return Optional.of(hit.getLocation().add(Vec3.atLowerCornerOf(hit.getDirection().getNormal())));
        }
        Optional<TacticalDirective> movement() {
            return directives.stream().filter(this::valid)
                    .filter(d -> !DefaultBehaviorBlocks.specific(d.params()) || selected!=null && d.equals(selection))
                    .filter(d -> stack().blocks.findAction(d.actionId())
                    .filter(a -> a.conflictTags().contains("move")).isPresent()).findFirst();
        }
        @Override public Optional<TacticalDirective> current() {
            if (!valid()) return Optional.empty();
            var selected=local && ordered() ? Optional.<TacticalDirective>empty() : movement();
            if (selected.isPresent() || !ordered()) return selected;
            return Optional.of(new TacticalDirective(ref,"order_path",new JsonObject(),validThrough+1));
        }
        @Override public boolean valid(TacticalDirective d) {
            if (!valid() || now()>=d.expiresTick() || !d.unitRef().equals(ref)) return false;
            if (d.actionId().equals("order_path")) return ordered();
            return world.controlled(ref) && stack().behavior.ready(d,now()) && stack().blocks.findAction(d.actionId())
                    .filter(a -> a.supports(world.capabilities(world.species(mob)))).isPresent();
        }
        @Override public Optional<Vec3> point(String key) {
            if (key.equals("origin")) return Optional.of(origin);
            return stack().legion.rally(key).map(ForgeTactics::vector);
        }
        @Override public Optional<Vec3> ally(String key) {
            return Optional.ofNullable(world.get(key)).filter(e -> stack().perception.authorized(key,SensoryChannel.SELF_POS))
                    .map(Entity::position);
        }
        @Override public boolean pathPermit() { return valid() && stack().legion.pathPermit(now()); }
        @Override public void blocked() { blocked=true; }
        @Override public void executed(TacticalDirective d) {
            if (d.actionId().equals("order_path")) return;
            if (stack().behavior.executed(d,now()) && stack().blocks.findAction(d.actionId())
                    .filter(a -> a.conflictTags().contains("move")).isPresent()) blocked=false;
        }
        void applyExtras() {
            var toggle=directive("toggle_native_attack").orElse(null);
            MatriarchTacticalGoal.attackToggle(mob,toggle);
            if (toggle!=null) executed(toggle);
            for (var d:directives) {
                if (!valid(d)) continue;
                switch (d.actionId()) {
                    case "trigger_capture_image","emit_alert","bombard_wall" -> perform(d);
                }
            }
        }
        @Override public void perform(TacticalDirective d) {
            if (!valid(d)) return;
            if ("order_path".equals(d.actionId())) {
                if (!command.hold()) mob.getLookControl().setLookAt(origin.x,origin.y,origin.z);
            } else performConfirmed(d);
        }
        @Override public boolean performConfirmed(TacticalDirective d) {
            if (!valid(d)) return false;
            switch (d.actionId()) {
                case "trigger_capture_image" -> {
                    return stack().vision.requestCapture(ref,now()).isPresent() && stack().behavior.executed(d,now());
                }
                case "emit_alert" -> {
                    var node=stack().minds.onlineRefs().stream().filter(n -> stack().perception.inRegion(ref,n))
                            .sorted().findFirst().orElse(null);
                    return stack().behavior.emitAlert(d,node,now(),stack()::behaviorAlert);
                }
                case "breach_path","bombard_wall" -> { return attempt(this,d); }
            }
            return false;
        }
    }

    private boolean attempt(Control control,TacticalDirective directive) {
        Mob actor=control.mob;
        boolean artillery=directive.actionId().equals("bombard_wall");
        boolean priority=directive.params().has("target_preference")
                && string(directive.params(),"target_preference").equals("visible_containers_or_beds");
        if (artillery ? !MatriarchTacticalGoal.rangedAllowed(actor) : !MatriarchTacticalGoal.meleeAllowed(actor)) return false;
        var context=control.context();
        boolean obstructed=context.evidence().has("obstruction_source");
        boolean specific=DefaultBehaviorBlocks.specific(directive.params());
        if (!priority && !obstructed && !specific) return false;
        if (swelling.containsKey(actor) || !world.controlled(control.ref)) return false;
        var hit=specific ? control.verify(directive) : contact(actor,artillery ? 16 : 3);
        if (hit==null || !artillery && actor.getEyePosition().distanceTo(hit.getLocation())>2.5) return false;
        var at=hit.getBlockPos();
        var block=block(at);
        var level=(ServerLevel)actor.level();
        if (!world.isLoaded(level,block) || priority && !surface.isPriorityContainerOrBed(level,block)) return false;
        float strength=level.getBlockState(at).getDestroySpeed(level,at);
        if (!Float.isFinite(strength) || strength<0) return false;
        boolean blast=!artillery && !context.capabilities().contains(UnitCapability.CAN_BREAK_BLOCK);
        String method=artillery ? "projectile" : blast ? "explosion" : "break";
        String type=world.species(actor).equals("spore:howitzer") ? "spore:flesh_bomb" : "spore:thrown_tumor";
        var pos=new FireSupport.Point(at.getX()+.5,at.getY()+.5,at.getZ()+.5);
        int radius=(artillery || blast) ? world.spore.impactRadius(actor,false).orElse(-1) : 0;
        if (radius<0 || blast && actor.distanceToSqr(pos.x(),pos.y(),pos.z())>9) return false;
        var cfg=new BombardConfig("wall"+control.ref,1,false,world.config.current());
        if (artillery) {
            if (enemy(actor,actor.getTarget()) || visible(actor).stream().anyMatch(e -> world.spore.nativeTarget(actor,e)))
                return false;
            var mount=world.inspect(control.ref,pos).orElse(null);
            if (mount==null || mount.armed()) return false;
            // tickWeapon itself calls fire() before advancing the independent native cadence.
            wall=control.ref;
            try { world.advance(control.ref,pos,cfg); }
            finally { wall=null; }
            if (!world.inspect(control.ref,pos).filter(BombardmentManager.Mount::ready).isPresent()) return false;
        }
        String node=stack().perception.ally(control.ref).map(PerceptionEngine.Unit::region).orElse(null);
        var surface=new BehaviorEngine.Contact(level,actor,block,hit.getDirection().getName(),radius,method,
                artillery ? type : null,ContactFeedbackTracker.hardness(strength),node,enemy(actor,actor.getTarget()));
        String task=stack().legion.orderOf(control.ref);
        if (task!=null) task=task+"/"+stack().legion.revisionOf(control.ref);
        return stack().behavior.attemptConfirmed(directive,context,task,surface,feedback -> {
            if (artillery) {
                wall=control.ref;
                launchContact=new WallContact(block,feedback);
                try {
                    var mount=world.inspect(control.ref,pos).orElse(null);
                    return mount!=null && Boolean.TRUE.equals(mount.adapter().fireEmptyPoint(level,actor,
                            new BombardAim(AimKind.XYZ,pos.x(),pos.y(),pos.z(),null,null),cfg).fired());
                } finally { wall=null; launchContact=null; }
            }
            if (specific && control.verify(directive)==null) return false;
            if (blast) {
                var material=this.surface.observedBlock(level,block);
                long version=stack().behavior.actionVersion(directive,now());
                long deadline=Math.min(now()+31,stack().legion.orderDeadline(control.ref));
                if (!HookCheck.ready("native_melee","explosion_write") || version==0 || deadline<=now() || material==null)
                    return false;
                var directed=specific ? new Directed(block,this.surface.evidence(level,block,actor)
                        ==StructureGriefGuard.Evidence.VISIBLE_OBSTRUCTION) : null;
                var intent=SwellIntent.bind(directive,stack().legion.orderOf(control.ref),stack().legion.revisionOf(control.ref),
                        version,block,hit.getDirection().getName(),material,deadline);
                if (!world.spore.swell(actor,true)) return false;
                swelling.put(actor,new Swell(intent,radius,directed,surface.hardness(),feedback));
                return true;
            }
            var contacts=world.contacts();
            if (contacts==null) return false;
            var result=world.spore.breakSurface(actor,at);
            if (result.isEmpty()) return false;
            var action=new Object();
            contacts.beginBreak(action,true,control.ref,block,surface.face(),surface.hardness(),false,now(),() -> true);
            var outcome=result.get() && level.getBlockState(at).isAir() ? ContactOutcome.BROKEN
                    : !result.get() && !level.getBlockState(at).isAir() ? ContactOutcome.RESISTED : null;
            if (outcome!=null && contacts.confirmWrite(action,block,now(),outcome))
                feedback.accept(new BehaviorEngine.Result(outcome,now()));
            return true;
        });
    }

    private void cancelSwell(Mob actor) {
        var charge=swelling.remove(actor);
        if (charge==null) return;
        if (world.spore.swelling(actor)) world.spore.swell(actor,false);
        stack().behavior.withdrawCharge(charge.intent);
    }

    /** A native charge has its own deadline. A refreshed short rule slot may only narrow the authority. */
    private boolean validateSwell(Mob actor) {
        var charge=swelling.get(actor);
        if (charge==null) return true;
        var intent=charge.intent;
        var ref=intent.unitRef();
        var control=controls.get(ref);
        try {
            if (control!=null && control.mob==actor && world.controlled(ref) && world.spore.swelling(actor)
                    && HookCheck.ready("native_melee","explosion_write") && MatriarchTacticalGoal.meleeAllowed(actor)) {
                var current=stack().behavior.update(control.context(),false).stream()
                        .filter(d -> "breach_path".equals(d.actionId())).findFirst().orElse(null);
                var hit=current==null ? null : DefaultBehaviorBlocks.specific(current.params())
                        ? control.verify(current) : contact(actor,3);
                if (hit!=null && actor.getEyePosition().distanceTo(hit.getLocation())<=2.5) {
                    var first=block(hit.getBlockPos());
                    var mode=world.config.current().structureGriefMode();
                    int radius=world.spore.impactRadius(actor,false).orElse(-1);
                    if (radius>=0 && radius<=charge.radius && intent.revalidate(now(),current,stack().legion.orderOf(ref),
                            stack().legion.revisionOf(ref),stack().behavior.actionVersion(current,now()),first,
                            hit.getDirection().getName(),surface.observedBlock(actor.level(),first),
                            stack().guard.permitsAction(actor.level(),first,actor,charge.radius,current.params(),mode),
                            world.spore.swelling(actor)).isPresent()) return true;
                }
            }
        } catch (RuntimeException | LinkageError unavailable) { /* withdraw only the managed intent */ }
        cancelSwell(actor);
        return false;
    }
    boolean beforeRelease(Entity entity) {
        return !(entity instanceof Mob actor) || !swelling.containsKey(actor) || validateSwell(actor);
    }

    boolean fire(Mob actor,FireSupport.Point at,BombardConfig cfg) {
        String ref=world.ref(actor);
        if (ref==null || !world.controlled(ref) || !stack().active() || cfg.governance()!=world.config.current()) return false;
        var mount=world.inspect(ref,at).orElse(null);
        boolean wallShot=ref.equals(wall) && cfg.orderId().equals("wall"+ref);
        if (mount==null || mount.armed() && (!cfg.armedNukePermitted() || wallShot)
                || !wallShot && !stack().fire.authorized(ref,at,cfg,now())) return false;
        Directed directed=null;
        if (wallShot) {
            var control=controls.get(ref);
            var d=control==null ? null : control.directive("bombard_wall").orElse(null);
            if (d==null || DefaultBehaviorBlocks.specific(d.params()) && (control.verify(d)==null
                    || !block(control.selected.getBlockPos()).equals(at.block()))
                    || !stack().guard.permitsAction(actor.level(),at.block(),actor,mount.impactRadius(),d.params(),
                    cfg.governance().structureGriefMode())) return false;
            if (DefaultBehaviorBlocks.specific(d.params())) directed=new Directed(at.block(),
                    surface.evidence(actor.level(),at.block(),actor)==StructureGriefGuard.Evidence.VISIBLE_OBSTRUCTION);
        } else if (!stack().guard.permits(actor.level(),at.block(),actor,mount.impactRadius(),false,true,
                cfg.governance().structureGriefMode())) return false;
        candidate=new Launch(ref,at,cfg,(int)mount.impactRadius(),mount.armed(),stack().scope.queenEpoch(),directed);
        return true;
    }

    /** The native add redirect, not an arbitrary concurrent join, names the exact projectile. */
    boolean prepareLaunch(FireSupport.Shot scope,ServerLevel level,Entity entity) {
        var launch=candidate;
        if (launch==null || entity.level()!=level || level.getServer()!=world.server || !stack().active()
                || !launch.epoch.equals(stack().scope.queenEpoch())) return false;
        var actor=world.get(launch.ref);
        if (actor==null || actor.level()!=level || !FireSupport.active(scope,actor,launch.point)) return false;
        String type=world.species(entity);
        if (launch.armed ? !type.equals("spore:tumoroid_nuke")
                : !Set.of("spore:flesh_bomb","spore:thrown_tumor").contains(type)) return false;
        if (entity instanceof Projectile shot && shot.getOwner()!=null && shot.getOwner()!=actor) return false;
        var proof=new Proof(launch.ref,launch.config.orderId(),launch.config.round(),launch.radius,launch.armed,launch.epoch,launch.directed);
        pendingLaunches.put(entity,proof);
        entity.getPersistentData().putString(OrdnanceHooks.MARK,proof.epoch);
        candidate=null;
        return true;
    }
    void failed(Entity entity) {
        pendingLaunches.remove(entity);
        additions.remove(entity);
        entity.getPersistentData().remove(OrdnanceHooks.MARK);
    }
    boolean admitted(Entity entity) {
        var proof=pendingLaunches.remove(entity);
        if (proof==null || !world.live(entity)) {
            additions.remove(entity);
            return false;
        }
        ordnance.put(entity.getUUID(),proof);
        if (launchContact!=null) {
            walls.put(entity,launchContact);
            additions.remove(entity);
        } else additions.put(entity,proof);
        return true;
    }
    void leave(Entity entity) {
        var reason=entity.getRemovalReason();
        if (reason!=null && reason.shouldDestroy()) {
            var launch=ordnance.remove(entity.getUUID());
            if (launch!=null) released.put(entity,launch);
        }
        if (reason!=null && !reason.shouldDestroy()) walls.remove(entity);
        additions.remove(entity);
    }
    void join(Entity entity,boolean fromDisk) {
        if (fromDisk) {
            var prior=ordnance.get(entity.getUUID());
            if (prior!=null) additions.put(entity,prior);
        }
    }
    void reconcile() {
        for (var entry : additions.entrySet()) {
            var entity=entry.getKey();
            var shot=entry.getValue();
            if (!world.live(entity) || !shot.equals(ordnance.get(entity.getUUID()))) continue;
            entity.getPersistentData().putString(OrdnanceHooks.MARK,shot.epoch);
            if (!shot.epoch.equals(stack().scope.queenEpoch()) || !stack().fire.unknown(shot.order)) continue;
            stack().fire.recordShot(new BombardReceipt(shot.order,shot.ref,shot.round,true,shot.armed,null),now());
            if (!stack().fire.unknown(shot.order)) world.verified(shot.order);
        }
        additions.clear();
    }
    private Proof proof(Entity projectile) {
        if (projectile==null) return null;
        var identity=released.get(projectile);
        if (identity!=null) return identity;
        return world.live(projectile) ? ordnance.get(projectile.getUUID()) : null;
    }
    private static StructureGriefGuard.Impact origin(Directed directed) {
        return directed==null ? StructureGriefGuard.Impact.ORDINARY
                : StructureGriefGuard.Impact.specific(directed.at,directed.obstructing);
    }
    private boolean permitted(Proof launch, ServerLevel level, BlockPos at,int radius) {
        if (!stack().active() || !launch.epoch.equals(stack().scope.queenEpoch())) return false;
        var actor=world.get(launch.ref);
        var rules=world.config.current();
        return actor!=null && actor.level()==level && world.controlled(launch.ref)
                && (!launch.armed || rules.allowArmedNukeBombard()
                && rules.structureGriefMode()!=GriefMode.SAFE_BASE && HookCheck.ready("nuke","nuke_offset"))
                && stack().guard.permitsImpact(level,at,actor,radius,rules.structureGriefMode(),origin(launch.directed));
    }
    private static boolean tagged(Entity e) { return e!=null && e.getPersistentData().contains(OrdnanceHooks.MARK); }

    @SubscribeEvent(priority=EventPriority.HIGHEST)
    public void impact(ProjectileImpactEvent event) {
        var shot=event.getProjectile();
        if (!(shot.level() instanceof ServerLevel level) || level.getServer()!=world.server) return;
        Proof launch=proof(shot);
        var hit=event.getRayTraceResult();
        var at=hit instanceof BlockHitResult blockHit ? blockHit.getBlockPos()
                : hit instanceof EntityHitResult entityHit && "spore:flesh_bomb".equals(world.species(shot))
                ? entityHit.getEntity().getOnPos()
                : net.minecraft.core.BlockPos.containing(hit.getLocation());
        if (launch==null ? tagged(shot) : !permitted(launch,level,block(at),launch.radius))
            event.setImpactResult(ProjectileImpactEvent.ImpactResult.STOP_AT_CURRENT_NO_DAMAGE);
    }

    /** Called from the same real, deduplicated impact as the perception evidence. */
    void wallImpact(Object shot,BlockPos pos,ContactOutcome outcome,long tick) {
        var pending=walls.remove(shot);
        if (pending!=null && pending.at.equals(pos)) pending.feedback.accept(new BehaviorEngine.Result(outcome,tick));
    }

    private record Blast(Entity direct,Proof launch,Swell charge,ExplosionEvent.Start start) {}
    private final Map<net.minecraft.world.level.Explosion,Blast> blasts=new IdentityHashMap<>();
    private final Map<Entity,Blast> conversions=new IdentityHashMap<>();

    @SubscribeEvent(priority=EventPriority.HIGHEST,receiveCanceled=true)
    public void explosion(ExplosionEvent.Start event) {
        if (!(event.getLevel() instanceof ServerLevel level) || level.getServer()!=world.server) return;
        var explosion=event.getExplosion();
        var pos=block(net.minecraft.core.BlockPos.containing(explosion.getPosition()));
        var direct=OrdnanceHooks.identify(level,explosion);
        var launch=proof(direct);
        var charge=direct instanceof Mob mob ? swelling.get(mob) : null;
        if (launch==null && charge==null && !tagged(direct)) return;
        var blast=new Blast(direct,launch,charge,event);
        conversions.put(direct,blast);
        boolean allowed=(charge==null || validateSwell((Mob)direct))
                && allowed(blast,level,pos,charge==null ? launch==null ? 0 : launch.radius : charge.radius);
        if (charge!=null) swelling.remove((Mob)direct);
        if (!allowed) event.setCanceled(true);
        if (!event.isCanceled()) blasts.put(explosion,blast);
    }

    private boolean allowed(Blast blast,ServerLevel level,BlockPos at,int radius) {
        if (blast.start.isCanceled() || !stack().active() || blast.direct.level()!=level) return false;
        if (blast.launch!=null) return permitted(blast.launch,level,at,radius);
        var charge=blast.charge;
        return charge!=null && world.controlled(charge.intent.unitRef()) && world.get(charge.intent.unitRef())==blast.direct
                && stack().guard.permitsImpact(level,at,blast.direct,radius,world.config.current().structureGriefMode(),
                        origin(charge.directed));
    }
    /** Pure pre-write check. Only canConvert consumes the matching Start result. */
    @Override public boolean permits(Entity source,net.minecraft.core.BlockPos center,int radius) {
        world.requireMainThread();
        if (!(source.level() instanceof ServerLevel level) || level.getServer()!=world.server) return false;
        var blast=conversions.get(source);
        if (blast!=null) return allowed(blast,level,block(center),radius);
        var launch=proof(source);
        if (launch!=null) return permitted(launch,level,block(center),radius);
        return !tagged(source) && !ordnance.containsKey(source.getUUID()) && !pendingLaunches.containsKey(source)
                && !swelling.containsKey(source);
    }
    boolean canConvert(Entity entity,int radius) {
        var blast=conversions.remove(entity);
        if (blast==null) return !tagged(entity) && proof(entity)==null && !swelling.containsKey(entity);
        return entity.level() instanceof ServerLevel level && allowed(blast,level,block(entity.getOnPos()),radius);
    }

    @SubscribeEvent(priority=EventPriority.LOWEST)
    public void detonate(ExplosionEvent.Detonate event) {
        if (!(event.getLevel() instanceof ServerLevel level) || level.getServer()!=world.server) return;
        var blast=blasts.get(event.getExplosion());
        if (blast==null) return;
        var charge=blast.charge;
        var blocks=event.getAffectedBlocks();
        var contacts=world.contacts();
        if (charge!=null && contacts!=null && blocks.contains(nativePos(charge.intent.targetPos()))
                && world.isLoaded(level,charge.intent.targetPos()) && !level.getBlockState(nativePos(charge.intent.targetPos())).isAir())
            contacts.beginBreak(event.getExplosion(),true,charge.intent.unitRef(),charge.intent.targetPos(),charge.intent.face(),
                    charge.hardness,true,now(),() -> !blast.start.isCanceled());
        blocks.removeIf(pos -> !allowed(blast,level,block(pos),0));
    }
    boolean permitsWrite(net.minecraft.world.level.Explosion event,ServerLevel level,net.minecraft.core.BlockPos pos) {
        var blast=blasts.get(event);
        return blast==null || allowed(blast,level,block(pos),0);
    }
    void writeResult(Object event,net.minecraft.core.BlockPos at,ContactOutcome outcome) {
        var contacts=world.contacts();
        if (contacts==null) return;
        var blast=blasts.get(event);
        Object evidence=blast!=null && blast.launch!=null ? blast.direct : event;
        if (contacts.confirmWrite(evidence,block(at),now(),outcome) && blast!=null && blast.charge!=null)
            blast.charge.feedback.accept(new BehaviorEngine.Result(outcome,now()));
    }
    void finishContacts() {
        blasts.clear();
        conversions.clear();
        for (var entity:released.keySet()) walls.remove(entity);
        released.clear();
    }
}
