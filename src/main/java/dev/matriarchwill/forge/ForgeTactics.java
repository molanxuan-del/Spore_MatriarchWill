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
import net.minecraftforge.event.ForgeEventFactory;
import net.minecraftforge.event.entity.ProjectileImpactEvent;
import net.minecraftforge.event.level.ExplosionEvent;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import java.util.*;
import java.util.function.Consumer;
import static dev.matriarchwill.core.Protocol.*;
import static dev.matriarchwill.forge.ForgeWorld.*;

/** Installs only controllable actors, holds no replacement AI after disconnection. */
public final class ForgeTactics {
    private final ForgeWorld world;
    final MatriarchTacticalGoal.ForgeSurface surface;
    private final Map<String,Control> controls = new LinkedHashMap<>();
    record Proof(String ref, String order, int round, int radius, boolean armed, String epoch) {
        Proof {
            id(ref); id(order); id(epoch);
            require(round>=1 && round<=20 && radius>=0 && radius<=32);
        }
    }
    private final Map<UUID,Proof> ordnance = new LinkedHashMap<>();
    private final Map<Entity,Proof> additions = new IdentityHashMap<>();
    Map<UUID,Proof> proofs() { return Map.copyOf(ordnance); }
    void restore(Map<UUID,Proof> values) {
        ordnance.clear();
        if (values!=null) ordnance.putAll(values);
    }
    private record Launch(String ref, FireSupport.Point point, BombardConfig config, int radius, boolean armed, String epoch) {}
    private Launch candidate;
    private String wall;
    private record Swell(BlockPos at, int radius, Consumer<BehaviorEngine.Result> feedback) {}
    private final Map<Mob,Swell> swelling = new IdentityHashMap<>();

    ForgeTactics(ForgeWorld world) {
        this.world=world;
        surface=new MatriarchTacticalGoal.ForgeSurface(this::proof);
    }
    private QueenAssembly stack() { return world.stack; }
    private long now() { return world.tick(); }
    private static Vec3 vector(Point p) { return new Vec3(p.x(),p.y(),p.z()); }

    boolean protectedAt(ServerLevel level, net.minecraft.core.BlockPos pos, Entity actor) {
        if (!(actor instanceof LivingEntity living) || !world.live(living) || !stack().active()) return true;
        int spawn = world.server.getSpawnProtectionRadius();
        if (spawn>0 && level==world.server.overworld()) {
            var origin=level.getSharedSpawnPos();
            if (Math.max(Math.abs(pos.getX()-origin.getX()),Math.abs(pos.getZ()-origin.getZ()))<=spawn) return true;
        }
        if (!ForgeEventFactory.getMobGriefingEvent(level,actor)) return true;
        var state=level.getBlockState(pos);
        if (state.isAir()) return false;
        if (world.config.current().structureGriefMode()==GriefMode.SAFE_BASE && surface.sensitive(level,block(pos))) return true;
        return !ForgeHooks.canEntityDestroy(level,pos,living);
    }
    private BlockHitResult contact(Mob mob, int range) {
        Vec3 start=mob.getEyePosition(), end=start.add(mob.getViewVector(1).scale(range));
        for (int i=0;i<=range;i++) if (!world.isLoaded(mob.level(),
                block(net.minecraft.core.BlockPos.containing(start.lerp(end,i/(double)range))))) return null;
        var hit=mob.level().clip(new ClipContext(start,end,ClipContext.Block.COLLIDER,ClipContext.Fluid.NONE,mob));
        return hit.getType()==HitResult.Type.BLOCK ? hit : null;
    }
    private StructureGriefGuard.Evidence proof(Object level,BlockPos pos,Object actor) {
        if (actor instanceof Mob mob && mob.level()==level) {
            var hit=contact(mob,16);
            if (hit!=null && block(hit.getBlockPos()).equals(pos)) return StructureGriefGuard.Evidence.VISIBLE;
        }
        return StructureGriefGuard.Evidence.NONE;
    }
    private boolean enemy(Mob mob,LivingEntity other) {
        return world.live(other) && other!=mob && mob.level()==other.level() && !other.isInvisible() && !other.isSpectator()
                && !(other instanceof Player p && p.isCreative()) && !mob.isAlliedTo(other)
                && !world.species(other).startsWith("spore:") && mob.hasLineOfSight(other);
    }
    private List<LivingEntity> visible(Mob mob) {
        var seen=new LinkedHashSet<LivingEntity>();
        if (enemy(mob,mob.getTarget())) seen.add(mob.getTarget());
        for (var p : world.server.getPlayerList().getPlayers()) if (mob.distanceToSqr(p)<=32*32 && enemy(mob,p)) seen.add(p);
        return List.copyOf(seen);
    }
    Optional<Soldier> unit(String ref) {
        if (!(world.get(ref) instanceof Mob mob)) return Optional.empty();
        var type=world.spore.classify(mob);
        boolean vigil=type.species().equals("spore:vigil");
        if (!type.directEligible() && !vigil) return Optional.empty();
        boolean linked=world.controlled(ref);
        var sightings=new ArrayList<FocusTracker.Sighting>();
        if (linked && stack().perception.authorized(ref,SensoryChannel.VISIBLE_TARGET)) {
            for (var live : visible(mob)) world.knownRef(live).ifPresent(target -> sightings.add(
                    new FocusTracker.Sighting(target,point(live),false,world.spore.nativeTarget(mob,live))));
        }
        return Optional.of(new Soldier(ref,type.tier(),vigil,point(mob),linked,
                mob.horizontalCollision,!mob.horizontalCollision && !mob.getNavigation().isStuck(),sightings));
    }

    private Control control(String ref, Mob mob) {
        var prior=controls.get(ref);
        if (prior!=null && prior.mob!=mob) remove(ref);
        return controls.computeIfAbsent(ref,key -> new Control(key,mob));
    }
    Execution issue(String ref, Command cmd, boolean permit) {
        if (!world.controlled(ref) || !(world.get(ref) instanceof Mob mob)) return Execution.UNKNOWN;
        if (stack().legion.takeover(ref) && !stack().heat.takeover(now(),stack().legion.orderOf(ref))) {
            clear(ref);
            return Execution.UNKNOWN;
        }
        var control=control(ref,mob);
        control.command=cmd;
        control.validThrough=now()+1;
        control.origin=vector(cmd.point());
        Execution outcome=IndiscriminateTargetGoal.issue(mob,cmd,permit,key -> Optional.ofNullable(world.get(key))
                .filter(target -> enemy(mob,target) && (cmd.indiscriminate() || world.spore.nativeTarget(mob,target))));
        control.blocked=outcome==Execution.BLOCKED;
        if (outcome==Execution.APPLIED) control.commandTarget=mob.getTarget();
        return outcome;
    }
    void clear(String ref) {
        var c=controls.get(ref);
        if (c==null) return;
        c.command=null;
        c.validThrough=-1;
        c.mob.getNavigation().stop();
        if (c.commandTarget!=null && c.mob.getTarget()==c.commandTarget) c.mob.setTarget(null);
        c.commandTarget=null;
        if (c.directives.isEmpty()) remove(ref);
    }
    void remove(String ref) {
        var c=controls.remove(ref);
        if (c==null) return;
        c.detach();
        if (swelling.remove(c.mob)!=null) world.spore.swell(c.mob,false);
    }
    void release() {
        List.copyOf(controls.keySet()).forEach(this::remove);
        additions.clear();
        candidate=null;
        wall=null;
    }

    void evaluate() {
        for (var c : List.copyOf(controls.values())) if (!c.valid()) remove(c.ref);
        for (String ref : stack().behavior.managed()) {
            if (!world.controlled(ref) || !(world.get(ref) instanceof Mob mob)) { remove(ref); continue; }
            var c=control(ref,mob);
            var context=c.context();
            c.directives=stack().behavior.update(context,mob.hurtTime>0);
            if (c.directives.isEmpty() && !c.ordered()) { remove(ref); continue; }
            c.applyExtras();
        }
    }

    private final class Control implements MatriarchTacticalGoal.Orders {
        final String ref;
        final Mob mob;
        final MatriarchTacticalGoal move;
        final MatriarchTargetGoal target;
        List<TacticalDirective> directives=List.of();
        final Map<String,Long> cooldowns=new HashMap<>();
        Vec3 origin;
        boolean blocked;
        long validThrough=-1, lastSeen=-1, lastAction;
        LivingEntity commandTarget;
        Command command;
        Control(String ref,Mob mob) {
            this.ref=ref;
            this.mob=mob;
            origin=mob.position();
            lastAction=now();
            move=MatriarchTacticalGoal.install(mob,this);
            target=new MatriarchTargetGoal(mob,this::priorities,this::targeting,this::allowed);
            target.install();
        }
        boolean valid() { return stack().active() && world.get(ref)==mob && world.controlled(ref); }
        boolean ordered() { return command!=null && now()<=validThrough; }
        Optional<TacticalDirective> directive(String op) {
            return directives.stream().filter(d -> d.actionId().equals(op) && valid(d)).findFirst();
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
            return MatriarchTargetGoal.prioritize(mob,visible(mob),string(preference.get().params(),"mode"),
                    e -> world.knownRef(e).filter(key -> stack().legion.focused(ref,key)).isPresent(),
                    e -> e instanceof RangedAttackMob || e.getMainHandItem().getItem() instanceof net.minecraft.world.item.ProjectileWeaponItem);
        }
        void detach() {
            mob.goalSelector.removeGoal(move);
            mob.targetSelector.removeGoal(target);
            target.stop();
            if (command!=null || !directives.isEmpty()) mob.getNavigation().stop();
            if (commandTarget!=null && mob.getTarget()==commandTarget) mob.setTarget(null);
            directives=List.of();
            command=null;
        }
        RuleEvalContext context() {
            JsonObject facts=new JsonObject();
            var perception=stack().perception;
            if (perception.authorized(ref,SensoryChannel.SELF_STATE)) {
                facts.addProperty("on_ground",mob.onGround());
                facts.addProperty("in_water",mob.isInWater());
                facts.addProperty("on_fire",mob.isOnFire());
                facts.addProperty("ability_ready",!mob.isNoAi() && !mob.isUsingItem() && !mob.swinging);
            }
            if (perception.authorized(ref,SensoryChannel.SELF_POS)) {
                var rallies=new JsonObject();
                stack().legion.rallies().forEach((name,p) -> rallies.addProperty(name,ForgeWorld.point(mob).distance(p)));
                facts.add("rallies",rallies);
            }
            if (perception.authorized(ref,SensoryChannel.VISIBLE_TARGET)) {
                LivingEntity e=mob.getTarget();
                if (enemy(mob,e)) {
                    lastSeen=now();
                    facts.addProperty("visible",true);
                    facts.addProperty("target_distance",mob.distanceTo(e));
                    facts.addProperty("target_outside_zone",stack().legion.outsideZone(ref,ForgeWorld.point(e)));
                    facts.addProperty("in_focus_list",world.knownRef(e).filter(k -> stack().legion.focused(ref,k)).isPresent());
                }
                if (lastSeen>=0) facts.addProperty("unseen_ticks",now()-lastSeen);
            }
            if (perception.authorized(ref,SensoryChannel.BLOCK_CONTACT)) {
                facts.addProperty("blocked",blocked || mob.horizontalCollision);
                var hit=contact(mob,16);
                if (hit!=null) facts.addProperty("block_distance",mob.getEyePosition().distanceTo(hit.getLocation()));
            }
            facts.addProperty("elapsed_ticks",now()-lastAction);
            return stack().ruleContext(ref,facts);
        }
        @Override public Optional<TacticalDirective> current() {
            if (!valid()) return Optional.empty();
            var selected=directives.stream().filter(this::valid).filter(d -> stack().blocks.findAction(d.actionId())
                    .filter(a -> a.conflictTags().contains("move") || a.griefSensitive()).isPresent()).findFirst();
            if (selected.isPresent() || !ordered()) return selected;
            return Optional.of(new TacticalDirective(ref,"order_path",new JsonObject(),validThrough+1));
        }
        @Override public boolean valid(TacticalDirective d) {
            if (!valid() || now()>=d.expiresTick() || !d.unitRef().equals(ref)) return false;
            if (d.actionId().equals("order_path")) return ordered();
            return directives.contains(d) && stack().blocks.findAction(d.actionId())
                    .filter(a -> a.supports(world.spore.classify(mob).capabilities())).isPresent();
        }
        @Override public Optional<Vec3> point(String key) {
            if (key.equals("origin")) return Optional.of(origin);
            var rally=stack().legion.rally(key).map(ForgeTactics::vector);
            if (rally.isPresent()) return rally;
            return Optional.ofNullable(world.get(key)).filter(e -> stack().perception.authorized(key,SensoryChannel.SELF_POS))
                    .map(Entity::position);
        }
        @Override public boolean pathPermit() { return valid() && stack().legion.pathPermit(now()); }
        @Override public void blocked() { blocked=true; }
        void applyExtras() {
            for (var d : directives) {
                if (!valid(d)) continue;
                var params=d.params();
                switch (d.actionId()) {
                    case "trigger_capture_image", "emit_alert" -> {
                        if (now()<cooldowns.getOrDefault(d.actionId(),0L)) continue;
                        cooldowns.put(d.actionId(),now()+integer(params,"cooldown_ticks"));
                        perform(d);
                    }
                    case "toggle_native_attack" -> {
                        String mode=mob instanceof RangedAttackMob ? "ranged" : "melee";
                        if (params.has(mode) && !flag(params,mode) && mob.getTarget()!=null) mob.setTarget(null);
                    }
                    case "bombard_wall" -> {
                        if (!current().filter(d::equals).isPresent()) perform(d);
                    }
                }
            }
        }
        @Override public void perform(TacticalDirective d) {
            if (!valid(d)) return;
            switch (d.actionId()) {
                case "order_path" -> {
                    if (command.hold()) mob.getNavigation().stop();
                    else mob.getLookControl().setLookAt(origin.x,origin.y,origin.z);
                }
                case "trigger_capture_image" -> stack().vision.requestCapture(ref,now());
                case "emit_alert" -> stack().alert(ref,"alert",now());
                case "breach_path","bombard_wall" -> attempt(this,d);
            }
            lastAction=now();
        }
    }

    private void attempt(Control control,TacticalDirective directive) {
        Mob actor=control.mob;
        boolean artillery=directive.actionId().equals("bombard_wall");
        boolean priority=directive.params().has("target_preference")
                && string(directive.params(),"target_preference").equals("visible_containers_or_beds");
        if (!priority && !(control.blocked || actor.horizontalCollision || actor.getNavigation().isStuck())) return;
        if (swelling.containsKey(actor) || !world.controlled(control.ref)) return;
        var hit=contact(actor,artillery ? 16 : 3);
        if (hit==null) return;
        var at=hit.getBlockPos();
        var block=block(at);
        var level=(ServerLevel)actor.level();
        if (!world.isLoaded(level,block) || priority && !surface.sensitive(level,block)) return;
        float strength=level.getBlockState(at).getDestroySpeed(level,at);
        if (!Float.isFinite(strength)) return;
        var context=control.context();
        boolean blast=!artillery && !context.capabilities().contains(UnitCapability.CAN_BREAK_BLOCK);
        String method=artillery ? "projectile" : blast ? "explosion" : "break";
        String type=world.species(actor).equals("spore:howitzer") ? "spore:flesh_bomb" : "spore:thrown_tumor";
        var pos=new FireSupport.Point(at.getX()+.5,at.getY()+.5,at.getZ()+.5);
        int radius=(artillery || blast) ? world.spore.impactRadius(actor,false).orElse(-1) : 0;
        if (radius<0 || blast && actor.distanceToSqr(pos.x(),pos.y(),pos.z())>9) return;
        var cfg=new BombardConfig("wall"+actor.getId(),1,false,world.config.current());
        if (artillery) {
            if (enemy(actor,actor.getTarget())) return;
            var mount=inspect(control.ref,pos).orElse(null);
            if (mount==null || mount.armed()) return;
            wall=control.ref;
            try { world.spore.tickWeapon(actor,pos,cfg); }
            finally { wall=null; }
            if (!inspect(control.ref,pos).filter(BombardmentManager.Mount::ready).isPresent()) return;
        }
        String node=stack().perception.ally(control.ref).map(PerceptionEngine.Unit::region).orElse(null);
        var surface=new BehaviorEngine.Contact(level,actor,block,hit.getDirection().getName(),radius,method,
                artillery ? type : null,ContactFeedbackTracker.hardness(strength),node,enemy(actor,actor.getTarget()));
        stack().behavior.attempt(directive,context,surface,feedback -> {
            if (artillery) {
                wall=control.ref;
                try {
                    // Only the impact callback supplies contact evidence. Launch is not contact.
                    world.spore.fireEmptyPoint(level,actor,new BombardAim(AimKind.XYZ,pos.x(),pos.y(),pos.z(),null,null),cfg);
                } finally { wall=null; }
            } else if (blast) {
                if (world.spore.swell(actor,true)) swelling.put(actor,new Swell(block,radius,feedback));
            } else {
                world.spore.breakSurface(actor,at).ifPresent(success -> feedback.accept(new BehaviorEngine.Result(
                        success && level.getBlockState(at).isAir() ? ContactOutcome.BROKEN : ContactOutcome.RESISTED, now())));
            }
        });
    }

    Optional<BombardmentManager.Mount> inspect(String ref,FireSupport.Point point) {
        if (!world.controlled(ref) || !(world.get(ref) instanceof Mob actor)) return Optional.empty();
        var weapon=world.spore.inspect(actor,point).orElse(null);
        if (weapon==null || !world.spore.weaponHooks(actor,weapon.armed())) return Optional.empty();
        int radius=world.spore.impactRadius(actor,weapon.armed()).orElse(-1);
        if (radius<0) return Optional.empty();
        return Optional.of(new BombardmentManager.Mount(world.spore,actor.level(),actor,true,weapon.ready(),weapon.armed(),radius));
    }

    boolean fire(Mob actor,FireSupport.Point at,BombardConfig cfg) {
        String ref=world.ref(actor);
        if (ref==null || !world.controlled(ref) || !stack().active() || cfg.governance()!=world.config.current()) return false;
        var mount=inspect(ref,at).orElse(null);
        boolean wallShot=ref.equals(wall) && cfg.orderId().equals("wall"+actor.getId());
        if (mount==null || mount.armed() && (!cfg.armedNukePermitted() || wallShot)
                || !wallShot && !stack().fire.authorized(ref,at,cfg,now())) return false;
        if (!stack().guard.permits(actor.level(),at.block(),actor,mount.impactRadius(),false,!wallShot,
                cfg.governance().structureGriefMode())) return false;
        candidate=new Launch(ref,at,cfg,(int)mount.impactRadius(),mount.armed(),stack().scope.queenEpoch());
        return true;
    }

    /** Save proof of the exact synchronous launch; an unrelated projectile cannot settle an order. */
    void leave(Entity entity) {
        var reason=entity.getRemovalReason();
        if (reason!=null && reason.shouldDestroy()) ordnance.remove(entity.getUUID());
    }
    void join(Entity entity,boolean fromDisk) {
        if (fromDisk) {
            var existing=ordnance.get(entity.getUUID());
            if (existing!=null) additions.put(entity,existing);
            return;
        }
        if (candidate==null || !candidate.point.equals(FireSupport.currentPoint()) || entity.getServer()!=world.server) return;
        String type=world.species(entity);
        if (candidate.armed ? !type.equals("spore:tumoroid_nuke")
                : !Set.of("spore:flesh_bomb","spore:thrown_tumor").contains(type)) return;
        if (entity instanceof Projectile projectile && projectile.getOwner()!=world.get(candidate.ref)) return;
        var proof = new Proof(candidate.ref,candidate.config.orderId(),candidate.config.round(),candidate.radius,
                candidate.armed,candidate.epoch);
        ordnance.put(entity.getUUID(),proof);
        additions.put(entity,proof);
        candidate=null;
    }
    void reconcile() {
        for (var entry : additions.entrySet()) {
            var entity=entry.getKey();
            var shot=entry.getValue();
            if (!shot.epoch.equals(stack().scope.queenEpoch()) || !stack().fire.unknown(shot.order) || !world.live(entity)) continue;
            stack().fire.recordShot(new BombardReceipt(shot.order,shot.ref,shot.round,true,shot.armed,null),now());
            if (!stack().fire.unknown(shot.order)) world.verified(shot.order);
        }
        additions.clear();
    }
    private boolean permitted(Proof launch, Object level, BlockPos at) {
        var actor=world.get(launch.ref);
        return stack().active() && launch.epoch.equals(stack().scope.queenEpoch()) && actor!=null
                && (!launch.armed || world.config.current().allowArmedNukeBombard()
                        && world.config.current().structureGriefMode()!=GriefMode.SAFE_BASE)
                && stack().guard.permits(level,at,actor,launch.radius,false,true,world.config.current().structureGriefMode());
    }
    @SubscribeEvent(priority=EventPriority.HIGHEST)
    public void impact(ProjectileImpactEvent event) {
        var shot=event.getProjectile();
        if (!(shot.level() instanceof ServerLevel level) || level.getServer()!=world.server) return;
        Proof launch=ordnance.get(shot.getUUID());
        if (launch==null) return;
        var hit=event.getRayTraceResult();
        var at=hit instanceof BlockHitResult blockHit ? blockHit.getBlockPos()
                : net.minecraft.core.BlockPos.containing(hit.getLocation());
        if (!permitted(launch,level,block(at))) event.setImpactResult(ProjectileImpactEvent.ImpactResult.STOP_AT_CURRENT_NO_DAMAGE);
    }

    @SubscribeEvent(priority=EventPriority.HIGHEST)
    public void explosion(ExplosionEvent.Start event) {
        if (!(event.getLevel() instanceof ServerLevel level) || level.getServer()!=world.server) return;
        var explosion=event.getExplosion();
        var pos=block(net.minecraft.core.BlockPos.containing(explosion.getPosition()));
        var direct=explosion.getDirectSourceEntity();
        var launch=direct==null ? null : ordnance.get(direct.getUUID());
        if (launch!=null && !permitted(launch,level,pos)) event.setCanceled(true);
        if (explosion.getDirectSourceEntity() instanceof Mob mob && swelling.containsKey(mob)) {
            var charge=swelling.remove(mob);
            if (!world.controlled(world.ref(mob)) || !stack().guard.permits(level,pos,mob,charge.radius,false,true,
                    world.config.current().structureGriefMode())) {
                event.setCanceled(true);
                charge.feedback.accept(new BehaviorEngine.Result(ContactOutcome.PROTECTED,now()));
            } else confirmed.put(explosion,charge);
        }
    }
    private final Map<net.minecraft.world.level.Explosion,Swell> confirmed=new WeakHashMap<>();
    @SubscribeEvent(priority=EventPriority.LOWEST)
    public void detonate(ExplosionEvent.Detonate event) {
        if (!(event.getLevel() instanceof ServerLevel level) || level.getServer()!=world.server) return;
        var explosion=event.getExplosion();
        var direct=explosion.getDirectSourceEntity();
        var launch=direct==null ? null : ordnance.get(direct.getUUID());
        var charge=confirmed.remove(explosion);
        if (launch==null && charge==null) return;
        Entity source=launch==null ? explosion.getDirectSourceEntity() : world.get(launch.ref);
        event.getAffectedBlocks().removeIf(pos -> source==null || !world.isLoaded(level,block(pos))
                || stack().adapters.isProtectedBlock(level,block(pos),source));
        if (charge!=null) contacts.put(charge,level);
    }
    private final Map<Swell,ServerLevel> contacts=new IdentityHashMap<>();
    void finishContacts() {
        contacts.forEach((charge,level) -> {
            if (world.isLoaded(level,charge.at)) charge.feedback.accept(new BehaviorEngine.Result(
                    level.getBlockState(nativePos(charge.at)).isAir() ? ContactOutcome.BROKEN : ContactOutcome.RESISTED,now()));
        });
        contacts.clear();
        confirmed.clear();
    }
}
