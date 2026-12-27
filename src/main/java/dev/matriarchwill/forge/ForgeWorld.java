package dev.matriarchwill.forge;

import com.google.gson.*;
import dev.matriarchwill.api.*;
import dev.matriarchwill.api.EconomyService.IncomeSource;
import dev.matriarchwill.behavior.*;
import dev.matriarchwill.compat.PassiveCompat;
import dev.matriarchwill.core.*;
import dev.matriarchwill.feedback.*;
import dev.matriarchwill.feedback.FeedbackServiceImpl.*;
import dev.matriarchwill.fire.*;
import dev.matriarchwill.hatch.*;
import dev.matriarchwill.mind.MindNetworkManager;
import dev.matriarchwill.natural.*;
import dev.matriarchwill.perception.*;
import dev.matriarchwill.registry.*;
import dev.matriarchwill.spore.*;
import dev.matriarchwill.tactics.FormationPlanner.Point;
import dev.matriarchwill.tactics.LegionManager.*;
import dev.matriarchwill.vision.VisionDesk;
import java.util.*;
import java.util.function.IntSupplier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.*;
import net.minecraft.world.entity.*;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.entity.living.LivingDropsEvent;
import net.minecraftforge.registries.ForgeRegistries;
import static dev.matriarchwill.core.Protocol.*;

/** Server-scoped live object directory. Entries are populated by arrival events, never by loading chunks. */
final class ForgeWorld extends RuntimeWorld implements HatchHooks.Port, NaturalLink.Port,
        SporeCoreAdapter.Permissions, PlayerCueDispatcher.Authority {
    final MinecraftServer server;
    final SporeCoreAdapter spore;
    final ForgeTactics tactics;
    private final QueenData data;
    private final VisionDesk.Renderer local;
    private final PlayerCueDispatcher dispatcher;
    private final Map<UUID,LivingEntity> loaded = new LinkedHashMap<>();
    private final Map<UUID,String> aliases = new HashMap<>();
    private final Map<String,UUID> identities = new HashMap<>();
    private final Map<UUID,Long> births = new HashMap<>();
    private final Set<String> priorMinds = new LinkedHashSet<>(), priorCradles = new LinkedHashSet<>();
    private final Set<String> linked = new HashSet<>();
    private final Map<String,Link> scans = new HashMap<>();
    private final Map<String,Long> lastSight = new HashMap<>();
    private final Map<String,String> settlements = new HashMap<>();
    private final Set<UUID> produced = new HashSet<>();
    private final Map<UUID,SpawnParams> attempts = new HashMap<>();
    private SpawnParams dispatch;
    private NativeAccounts accounts;
    private OwnDamageCapture capture;
    private boolean registered;
    private record Link(String node,long until) {}

    ForgeWorld(MinecraftServer server,QueenData data,GovernanceProvider config,VisionDesk.Renderer local) {
        super(server.getWorldPath(LevelResource.ROOT),data.auth(),config);
        this.server=server;
        this.data=data;
        this.local=local;
        now=server.overworld().getGameTime();
        spore=new SporeCoreAdapter(this,this);
        tactics=new ForgeTactics(this);
        dispatcher=new PlayerCueDispatcher(server,this,this);
    }
    void start() {
        requireMainThread();
        PassiveCompat.register(stack.adapters);
        MinecraftForge.EVENT_BUS.register(dispatcher);
        MinecraftForge.EVENT_BUS.register(tactics);
        registered=true;
    }
    void shutdown() {
        requireMainThread();
        if (registered) {
            MinecraftForge.EVENT_BUS.unregister(tactics);
            MinecraftForge.EVENT_BUS.unregister(dispatcher);
            registered=false;
        }
        uninstall();
        loaded.clear();
    }
    @Override void install() {
        requireMainThread();
        require(capture==null);
        capture = new OwnDamageCapture(stack.perception,this,stack.adapters,this::tick);
        capture.install();
        stack.behavior.contactReporter((ref,surface,result) -> capture.contacts.attemptedBreak(
                ref,surface.pos(),surface.face(),surface.hardness(),surface.method().equals("explosion"),
                result.outcome(),result.tick()));
        HatchHooks.install(new HatchHooks(this,stack.ledger,config,this,accounts,stack.production));
        NaturalLink.install(this);
        ProtoIncome.install(new ProtoIncome(stack.ledger,accounts));
        spore.installMigration(stack.evolution,this::tick,stack.legion::retireOrders);
    }
    @Override void uninstall() {
        requireMainThread();
        if (capture!=null) {
            capture.close();
            capture=null;
            HatchHooks.install(null);
            ProtoIncome.install(null);
            NaturalLink.install(null);
            spore.installMigration(null,this::tick,stack.legion::retireOrders);
        }
        for (var e : loaded.values()) if (e instanceof dev.matriarchwill.evolution.MutationDraw.Host)
            spore.bindMutation(e,null,null,null,this::tick);
        tactics.release();
        linked.clear();
        scans.clear();
        lastSight.clear();
        priorMinds.clear();
        priorCradles.clear();
        settlements.clear();
    }

    @Override public void nativeHeatUnresolved() { review("heat"+now); }
    @Override public long tick() { return now; }
    @Override public void requireMainThread() {
        if (!server.isSameThread()) throw new IllegalStateException("World access outside server thread");
    }
    @Override public String species(Entity entity) {
        return String.valueOf(ForgeRegistries.ENTITY_TYPES.getKey(entity.getType()));
    }
    static String dimension(Entity entity) { return entity.level().dimension().location().toString(); }
    static BlockPos block(net.minecraft.core.BlockPos p) { return new BlockPos(p.getX(),p.getY(),p.getZ()); }
    static net.minecraft.core.BlockPos nativePos(BlockPos p) { return new net.minecraft.core.BlockPos(p.x(),p.y(),p.z()); }
    static Point point(Entity e) { return new Point(e.getX(),e.getY(),e.getZ()); }
    boolean live(Entity e) {
        return e != null && !e.isRemoved() && e.isAlive() && e.isAddedToWorld() && e.level() instanceof ServerLevel l
                && l.getServer()==server && l.getEntity(e.getUUID())==e && dimension(e).equals(auth.dimension());
    }
    void join(Entity entity,boolean fromDisk) {
        requireMainThread();
        tactics.join(entity,fromDisk);
        if (!(entity instanceof LivingEntity e) || e.getServer()!=server) return;
        var type=spore.classify(e);
        if (type.tier()==UnitTier.UNKNOWN && !(e instanceof ServerPlayer)) return;
        loaded.put(e.getUUID(),e);
        if (!fromDisk) {
            births.put(e.getUUID(),now);
            if (dispatch!=null && type.organoid() && !species(e).equals("spore:matriarch")) {
                attempts.put(e.getUUID(),dispatch);
                produced.add(e.getUUID());
            }
        }
    }
    private void lostMind(String ref) {
        if (ref==null) return;
        accounts.lost(ref);
        stack.minds.lost(ref);
    }
    void leave(Entity entity) {
        requireMainThread();
        tactics.leave(entity);
        if (!(entity instanceof LivingEntity e) || loaded.get(e.getUUID())!=e) return;
        String ref=aliases.get(e.getUUID());
        if (ref!=null && stack!=null) {
            linked.remove(ref);
            scans.remove(ref);
            tactics.remove(ref);
            if (e.getRemovalReason()==Entity.RemovalReason.KILLED || e.isDeadOrDying()) {
                if (species(e).equals(OrganKind.PROTO.id())) lostMind(ref);
                stack.legion.lost(ref);
                produced.remove(e.getUUID());
                if (OrganKind.recyclable(species(e))) stack.ledger.recycle(ref,true);
            } else if (e.getRemovalReason()==Entity.RemovalReason.DISCARDED && species(e).equals(OrganKind.PROTO.id())) {
                lostMind(ref);
            } else stack.minds.offline(ref);
            stack.production.cradle(ref,false);
            if (e instanceof dev.matriarchwill.evolution.MutationDraw.Host) spore.bindMutation(e,null,null,null,this::tick);
        }
        births.remove(e.getUUID());
        loaded.remove(e.getUUID(),e);
    }
    @Override public String ref(Entity e) {
        if (e==null || loaded.get(e.getUUID())!=e) return null;
        if (e.getUUID().equals(auth.owner())) return "queen";
        String prior=aliases.get(e.getUUID());
        if (prior!=null) return prior;
        String prefix=e instanceof ServerPlayer ? "p" : species(e).equals("spore:proto") ? "m" : "u";
        String ref;
        do { ref=prefix+UUID.randomUUID().toString().replace("-","").substring(0,14); }
        while (identities.putIfAbsent(ref,e.getUUID())!=null);
        aliases.put(e.getUUID(),ref);
        return ref;
    }
    @Override public Optional<String> knownRef(Object actor) {
        requireMainThread();
        if (actor instanceof net.minecraftforge.entity.PartEntity<?> part) actor=part.getParent();
        if (!(actor instanceof LivingEntity e) || loaded.get(e.getUUID())!=e || !dimension(e).equals(auth.dimension()))
            return Optional.empty();
        return Optional.ofNullable(ref(e));
    }
    LivingEntity get(String ref) {
        requireMainThread();
        LivingEntity e=loaded.get("queen".equals(ref) ? auth.owner() : identities.get(ref));
        return auth.active() && live(e) ? e : null;
    }
    @Override public Optional<Object> entity(String ref) { return Optional.ofNullable(get(ref)); }
    @Override public Optional<Object> level(String dimension) {
        requireMainThread();
        var queen=get("queen");
        return queen!=null && auth.dimension().equals(dimension) ? Optional.of(queen.level()) : Optional.empty();
    }
    @Override public boolean isLoaded(Object level,BlockPos pos) {
        requireMainThread();
        return level instanceof ServerLevel l && l.getServer()==server && l.dimension().location().toString().equals(auth.dimension())
                && l.isInWorldBounds(nativePos(pos)) && l.getWorldBorder().isWithinBounds(nativePos(pos))
                && l.getChunkSource().hasChunk(pos.x()>>4,pos.z()>>4);
    }
    @Override public boolean mobGriefing(Object level) {
        return level instanceof ServerLevel l && l.getServer()==server && l.getGameRules().getBoolean(GameRules.RULE_MOBGRIEFING);
    }
    @Override public boolean managedQueen(Entity e) { return e!=null && stack.active() && get("queen")==e; }
    @Override boolean newborn(String ref) {
        var e=get(ref);
        return e!=null && Objects.equals(births.get(e.getUUID()),now);
    }
    @Override public boolean producer(Entity actor,OrganKind kind,SpawnParams params) {
        return super.producer(actor,kind,params) && live(actor);
    }
    @Override public boolean protectedAt(ServerLevel l,net.minecraft.core.BlockPos pos,Entity actor) {
        return tactics.protectedAt(l,pos,actor);
    }
    @Override public boolean fire(Mob actor,FireSupport.Point point,BombardConfig config) {
        return tactics.fire(actor,point,config);
    }
    @Override ModAdapter adapter() { return spore; }
    @Override StructureGriefGuard.Surface surface() { return tactics.surface; }
    @Override FeedbackServiceImpl.Port feedback() { return dispatcher; }
    @Override MentalDomainScanner.Inventory inventory() { return OwnDamageCapture::inventory; }
    @Override SeeThroughEvaluator.Sight sight() { return OwnDamageCapture.SIGHT; }
    @Override VisionDesk.Renderer localRenderer() { return local; }
    @Override Optional<VisionDesk.Eye> eye(String ref) {
        return capture==null || !stack.active() ? Optional.empty() : capture.eye(ref,auth.dimension());
    }
    @Override SporeCoolingController controller(IntSupplier online) {
        Entity queen=get("queen");
        return spore.controller(queen,online,tick -> dispatcher.vent(queen,tick));
    }
    @Override List<Boolean> tendrils() { return spore.tendrils(get("queen")); }
    @Override BlockPos supplyPosition(String ref) {
        var source=get(ref);
        return source!=null && ref.equals(authorizedNode(source)) ? block(source.blockPosition()) : null;
    }
    @Override DeploymentQuoter.Site queenSite() {
        var queen=get("queen");
        return queen==null ? null : new DeploymentQuoter.Site("queen",auth.dimension(),block(queen.blockPosition()));
    }

    private boolean domain(LivingEntity e) {
        var queen=get("queen");
        return queen!=null && live(e) && (produced.contains(e.getUUID()) || MindNetworkManager.inside(
                block(queen.blockPosition()),block(e.blockPosition()),256,64));
    }
    private static final String FACILITY_OWNER="matriarchwill:facility_reign";
    private String facilityOwner() { return stack.scope.worldKey()+"/"+stack.scope.queenEpoch(); }
    private boolean friendly(LivingEntity e) {
        var queen=get("queen");
        return queen!=null && (e.getTeam()==null || queen.isAlliedTo(e));
    }
    /** A wild cradle may join the local network only when there is a single unambiguous queen. */
    private boolean admitCradle(LivingEntity e) {
        if (!friendly(e)) return false;
        var tag=e.getPersistentData();
        if (!tag.contains(FACILITY_OWNER)) {
            if (!produced.contains(e.getUUID()) && loaded.values().stream().anyMatch(other ->
                    live(other) && species(other).equals("spore:matriarch") && !managedQueen(other)
                            && MindNetworkManager.inside(block(other.blockPosition()),block(e.blockPosition()),256,64)))
                return false;
            tag.putString(FACILITY_OWNER,facilityOwner());
        }
        return facilityOwner().equals(tag.getString(FACILITY_OWNER));
    }
    @Override public boolean discardOrgan(String ref) {
        requireMainThread();
        var e=get(ref);
        if (!stack.active() || !live(e) || !friendly(e) || !OrganKind.recyclable(species(e))
                || !isLoaded(e.level(),block(e.blockPosition())) || !domain(e)
                || !facilityOwner().equals(e.getPersistentData().getString(FACILITY_OWNER))
                || e.isPassenger() || e.isVehicle() || e.isDeadOrDying()) return false;
        boolean cradle=species(e).equals(OrganKind.CRADLE.id());
        if (cradle ? !priorCradles.contains(ref) && !produced.contains(e.getUUID())
                : !produced.contains(e.getUUID())) return false;
        if (stack.adapters.isProtectedBlock(e.level(),block(e.blockPosition()),get("queen"))
                || get(ref)!=e || !stack.active()) return false;
        dispatcher.recycling(e,now);
        e.discard();
        if (e.getRemovalReason()!=Entity.RemovalReason.DISCARDED) return false;
        produced.remove(e.getUUID());
        attempts.remove(e.getUUID());
        priorCradles.remove(ref);
        if (species(e).equals(OrganKind.PROTO.id())) lostMind(ref);
        return true;
    }
    private String authorizedNode(Entity e) {
        if (!stack.active() || !(e instanceof LivingEntity living) || !domain(living)
                || !Set.of("spore:proto","spore:cradle").contains(species(e))) return null;
        if (species(e).equals(OrganKind.CRADLE.id()) && !admitCradle(living)) return null;
        return ref(e);
    }
    @Override MindNetworkManager.Accounts accounts() {
        accounts = new NativeAccounts(this::get,this::authorizedNode,this::tick);
        return accounts;
    }
    @Override public boolean linked(Object source) {
        if (!(source instanceof LivingEntity e) || !(e.level() instanceof ServerLevel) || !server.isSameThread()) return false;
        String node=authorizedNode(e);
        return node!=null && stack.minds.online(node);
    }
    @Override public void scanned(Object source,List<Object> candidates) {
        if (!linked(source)) return;
        String node=ref((Entity)source);
        for (Object raw : candidates) if (raw instanceof LivingEntity ally && live(ally)
                && spore.classify(ally).directEligible() && spore.linked(ally)) {
            String ref=ref(ally);
            if (ref!=null) scans.put(ref,new Link(node,now+1200));
        }
    }
    private void nodes(List<LivingEntity> known,boolean end) {
        var minds=new LinkedHashSet<String>();
        var cradles=new LinkedHashSet<String>();
        towers=0;
        for (var e : known) {
            if (!live(e)) {
                if (e.isDeadOrDying() && species(e).equals(OrganKind.PROTO.id())) lostMind(aliases.get(e.getUUID()));
                continue;
            }
            String type=species(e);
            if (type.equals("spore:vigil") && domain(e)) towers++;
            if (type.equals("spore:cradle") && authorizedNode(e)!=null) {
                String ref=ref(e);
                cradles.add(ref);
                stack.production.cradle(ref,true);
            } else if (type.equals("spore:proto")) {
                var sample=accounts.read(e,IncomeSource.MIND);
                if (sample==null || sample.points()<0) continue;
                String ref=sample.ref();
                minds.add(ref);
                stack.minds.sample(new MindNetworkManager.Sample(ref,ref,dimension(e),block(e.blockPosition()),true,
                        sample.dormant(),accounts.balance(ref,sample.points()),0,now));
                if (end && !sample.dormant() && EchoLedgerData.get(server).receive((ServerLevel)e.level(),e.blockPosition(),128))
                    stack.alert(ref,"unconfirmed_echo",now);
            }
        }
        for (var ref : priorMinds) if (!minds.contains(ref)) stack.minds.offline(ref);
        for (var ref : priorCradles) if (!cradles.contains(ref)) stack.production.cradle(ref,false);
        priorMinds.clear(); priorMinds.addAll(minds);
        priorCradles.clear(); priorCradles.addAll(cradles);
        scans.entrySet().removeIf(entry -> now>=entry.getValue().until || !stack.minds.online(entry.getValue().node));
    }

    private String region(LivingEntity e,String unit,List<String> online) {
        if (stack.minds.online(unit)) return unit;
        Link seen=scans.get(unit);
        if (seen!=null && spore.linked(e)) return seen.node;
        for (String node : online) {
            var sample=stack.minds.activeSample(node).orElseThrow();
            if (MindNetworkManager.inside(sample.pos(),block(e.blockPosition()),128,128)
                    || spore.authorizedVigil(e,get(node))) return node;
        }
        return null;
    }
    @Override void refresh(boolean end) {
        requireMainThread();
        if (capture==null || !stack.active()) return;
        var known=List.copyOf(loaded.values());
        nodes(known,end);
        var online=stack.minds.onlineRefs();
        var allies=new ArrayList<OwnDamageCapture.Ally>();
        var observers=new ArrayList<LivingEntity>();
        var players=new ArrayList<ServerPlayer>();
        linked.clear();
        for (var e : known) {
            if (!live(e)) continue;
            if (e instanceof ServerPlayer p) { if (!p.isSpectator()) players.add(p); continue; }
            var type=spore.classify(e);
            if (type.tier()==UnitTier.UNKNOWN || type.multipart() || type.projectile()) continue;
            String ref=ref(e);
            boolean owner=managedQueen(e);
            if (type.species().equals("spore:matriarch") && !owner) continue;
            String node=region(e,ref,online);
            boolean local=domain(e);
            boolean onlineUnit=owner || (type.species().equals("spore:proto") ? stack.minds.online(ref)
                    : node!=null || local);
            if (type.species().equals("spore:proto") && !onlineUnit) continue;
            if (!onlineUnit && !stack.legion.isDirect(ref) && !stack.legion.isElite(ref)) continue;
            if (onlineUnit) linked.add(ref);
            boolean witness=owner || onlineUnit && (type.tier()==UnitTier.HYPER || type.tier()==UnitTier.CALAMITY
                    || type.species().equals("spore:vigil"));
            if (witness) observers.add(e);
            allies.add(new OwnDamageCapture.Ally(ref,e.getId(),dimension(e),node,
                    stack.legion.teamOf(ref).orElse(null),stack.legion.orderOf(ref),onlineUnit,witness,stack.legion.observing(ref)));
            if (e instanceof dev.matriarchwill.evolution.MutationDraw.Host) {
                boolean permitted=node!=null && onlineUnit && stack.evolution.active(node) && HookCheck.verified("mutation");
                spore.bindMutation(e,permitted ? stack.evolution : null,ref,node,this::tick);
            }
        }
        for (int i=0;i<allies.size();i++) {
            var a=allies.get(i);
            if (a.witnessed() || !a.linked() || a.region()!=null) continue;
            var e=get(a.ref());
            if (e!=null && observers.stream().anyMatch(o -> o.distanceToSqr(e)<=32*32 && o.hasLineOfSight(e)))
                allies.set(i,new OwnDamageCapture.Ally(a.ref(),a.incarnation(),a.dimension(),null,a.team(),a.order(),
                        true,true,a.orderedObservation()));
        }
        capture.refresh(allies,spore,stack.legion,stack.minds,false);
        for (var ally : allies) if (ally.linked() && stack.perception.authorized(ally.ref(),SensoryChannel.SEE_THROUGH)) {
            var eye=get(ally.ref());
            if (eye==null) continue;
            for (var player : players) if (eye.distanceToSqr(player)<=64*64)
                capture.sampleSight(ally.ref(),ref(player));
        }
        if (!end) return;
        for (var observer : observers) for (var p : players) {
            if (observer.distanceToSqr(p)>32*32 || !OwnDamageCapture.SIGHT.visible(observer,p)) continue;
            String source=ref(observer), target=ref(p), pair=source+"/"+target;
            Long prior=lastSight.put(pair,now);
            if (prior!=null && now-prior<=1) continue;
            var event=new JsonObject();
            event.addProperty("target_ref",target);
            String node=stack.perception.ally(source).orElseThrow().region();
            stack.perception.stage(new EventBusSink.Event("seen"+Long.toString(now,36)+"_"
                    +Integer.toUnsignedString(p.getId(),36)+"_"+Integer.toUnsignedString(observer.getId(),36),
                    "enemy",source,node,now,event));
        }
        lastSight.values().removeIf(t -> now-t>1);
        tactics.finishContacts();
        capture.tickEnd();
        reconcileNative();
        births.values().removeIf(t -> t<now);
    }

    @Override public Optional<Soldier> unit(String ref) { return tactics.unit(ref); }
    boolean controlled(String ref) {
        return stack.active() && linked.contains(ref) && get(ref) instanceof Mob mob && !mob.isNoAi()
                && !mob.isPassenger() && !mob.isVehicle() && !mob.isDeadOrDying() && !mob.isSleeping();
    }
    @Override public List<String> inArea(Point center,double radius) {
        return linked.stream().filter(ref -> stack.perception.authorized(ref,SensoryChannel.SELF_POS))
                .filter(ref -> unit(ref).filter(u -> u.pos().distance(center)<=radius).isPresent()).toList();
    }
    @Override public Execution issue(String ref,Command cmd,boolean permit) { return tactics.issue(ref,cmd,permit); }
    @Override public void clear(String ref) { tactics.clear(ref); }
    @Override public Optional<BombardmentManager.Mount> inspect(String ref,FireSupport.Point point) {
        return tactics.inspect(ref,point);
    }
    @Override public void advance(String ref,FireSupport.Point point,BombardConfig cfg) {
        if (get(ref) instanceof Mob mob && controlled(ref)) spore.tickWeapon(mob,point,cfg);
    }
    @Override void evaluate() { tactics.evaluate(); }
    @Override void evidence(EventBusSink.Event e) {
        String order=stack.legion.orderOf(e.sourceRef());
        if (order!=null) stack.legion.observed(order,e.sourceRef(),now);
    }
    @Override public void audit(Entity parent,Entity child,HatchHooks.Route route,boolean added,int localCost) {
        if (!added || !stack.active() || !live(child)) return;
        boolean known=managedQueen(parent) || authorizedNode(parent)!=null
                || parent instanceof LivingEntity carrier && (domain(carrier) || produced.contains(parent.getUUID()));
        if (!known) return;
        if (route==HatchHooks.Route.QUEEN) {
            if (species(child).equals("spore:matriarch") && parent instanceof LivingEntity) lostMind(ref(parent));
            return;
        }
        produced.add(child.getUUID());
        if (OrganKind.recyclable(species(child)) && managedQueen(parent))
            child.getPersistentData().putString(FACILITY_OWNER,facilityOwner());
        if (route==HatchHooks.Route.CONSTRUCTOR && localCost>0) stack.alert(ref(parent),"constructor_paid",now);
    }

    @Override BlockPos programSite(Object level,Object producer,BlockPos center,OrganKind kind,int line) {
        if (!(level instanceof ServerLevel l) || !(producer instanceof LivingEntity actor) || !live(actor)) return null;
        var type=ForgeRegistries.ENTITY_TYPES.getValue(net.minecraft.resources.ResourceLocation.parse(kind.id()));
        if (type==null) return null;
        var origin=nativePos(center);
        int base=kind==OrganKind.RECONSTRUCTOR ? 16 : Math.max(3,(int)Math.ceil(actor.getBbWidth()+type.getWidth()));
        for (int i=0;i<16;i++) {
            double angle=(i+line)*Math.PI/4;
            int distance=base+(i/8)*4;
            var spot=origin.offset((int)Math.round(distance*Math.cos(angle)),0,(int)Math.round(distance*Math.sin(angle)));
            for (int dy : new int[]{0,1,-1,2,-2}) {
                var at=spot.offset(0,dy,0);
                if (!isLoaded(l,block(at)) || !isLoaded(l,block(at.below())) || !l.getBlockState(at).canBeReplaced()
                        || !l.getBlockState(at.below()).isFaceSturdy(l,at.below(),net.minecraft.core.Direction.UP)) continue;
                var box=type.getDimensions().makeBoundingBox(at.getX()+.5,at.getY(),at.getZ()+.5);
                if (!isLoaded(l,block(net.minecraft.core.BlockPos.containing(box.minX,box.minY,box.minZ)))
                        || !isLoaded(l,block(net.minecraft.core.BlockPos.containing(box.maxX,box.maxY,box.maxZ)))) continue;
                if (l.noCollision(null,box) && !stack.adapters.isProtectedBlock(l,block(at),actor)) return block(at);
            }
        }
        return null;
    }

    @Override public SpawnReceipt spawn(DeploymentQuoter.Plan plan,SpawnParams p) {
        require(dispatch==null);
        if (data.pendingOrders().containsKey(p.orderId()) || data.ledger().needsReview(stack.scope,p.orderId()))
            return new SpawnReceipt(p.orderId(),p.line(),p.attempt(),null,null,false,List.of(),PublicError.PENDING_REVIEW);
        data.pending(p.orderId());
        dispatch=p;
        try {
            var receipt=super.spawn(plan,p);
            if (Boolean.TRUE.equals(receipt.added()) && !plan.shell() && !plan.carrier()) {
                var e=get(receipt.entityRef());
                if (live(e) && species(e).equals(plan.kind().id()) && OrganKind.recyclable(species(e))) {
                    e.getPersistentData().putString(FACILITY_OWNER,facilityOwner());
                    produced.add(e.getUUID());
                }
            }
            if (receipt.added()!=null) {
                data.reconcile(p.orderId(),true);
                attempts.values().removeIf(p::equals);
            }
            return receipt;
        } finally { dispatch=null; }
    }
    private void reconcileNative() {
        for (var item : Map.copyOf(attempts).entrySet()) {
            var e=loaded.get(item.getKey());
            var p=item.getValue();
            if (!live(e) || p.species()==null || !stack.production.needsReview(p.orderId())) continue;
            boolean directed=tier(p.species())==UnitTier.CALAMITY;
            if (directed ? !species(e).equals(OrganKind.RECONSTRUCTOR.id())
                    || !p.species().equals(e.getPersistentData().getString(HatchHooks.DIRECTED_WOMB))
                    : !species(e).equals(OrganKind.VERVA.id())) continue;
            var receipt=new SpawnReceipt(p.orderId(),p.line(),p.attempt(),true,ref(e),false,List.of(),null);
            if (stack.production.reconcile(receipt,now)) {
                if ("awaiting_entity".equals(data.pendingOrders().get(p.orderId()))) data.reconcile(p.orderId(),true);
                attempts.remove(item.getKey());
            }
        }
        tactics.reconcile();
    }
    @Override void review(String order) {
        if (!data.pendingOrders().containsKey(order) && !data.ledger().needsReview(stack.scope,order))
            data.pending(order);
    }
    void verified(String order) {
        if ("awaiting_entity".equals(data.pendingOrders().get(order))) data.reconcile(order,true);
    }

    @Override public int budget() { return config.current().maxFeedbackPerTick(); }
    @Override public EchoMode mode() { return config.current().mycelialEchoMode(); }
    private ServerPlayer reader(Entity source) {
        return server.getPlayerList().getPlayers().stream().filter(p -> p.level()==source.level()
                && !p.isSpectator() && p.distanceToSqr(source)<=32*32)
                .min(Comparator.comparingDouble(p -> p.distanceToSqr(source))).orElse(null);
    }
    @Override public Optional<PlayerCueDispatcher.Proof> death(LivingDropsEvent event) {
        var entity=event.getEntity();
        String ref=ref(entity);
        if (!stack.active() || event.isCanceled() || ref==null || !stack.legion.isDirect(ref)
                || !entity.isDeadOrDying() || !dimension(entity).equals(auth.dimension())) return Optional.empty();
        return Optional.of(new PlayerCueDispatcher.Proof(new Key(stack.scope.queenEpoch(),ref,Kind.DIRECT_DEATH),
                Guess.RETREAT,entity,reader(entity)));
    }
    @Override void settlement(String key,String node) {
        settlements.put(key,node);
        try { stack.feedback.issueEcho(key,node,now); }
        finally { settlements.remove(key); }
    }
    @Override public Optional<PlayerCueDispatcher.Proof> settlement(String key,String node,long tick) {
        var e=get(node);
        if (e==null || tick!=now || !node.equals(settlements.remove(key))
                || stack.minds.researchNode().filter(node::equals).isEmpty()) return Optional.empty();
        return Optional.of(new PlayerCueDispatcher.Proof(new Key(stack.scope.queenEpoch(),key,Kind.RESEARCH_SETTLED),
                Guess.WATCH,e,reader(e)));
    }
    private record NativeState(Map<UUID,String> aliases, Map<String,Long> fractions, Set<UUID> produced,
                               Map<UUID,SpawnParams> attempts, Map<UUID,ForgeTactics.Proof> ordnance) {}
    @Override JsonObject privateState() {
        return new Gson().toJsonTree(new NativeState(aliases,accounts.carry(),produced,attempts,tactics.proofs())).getAsJsonObject();
    }
    @Override void newReign(JsonObject previous) {
        // Native local money belongs to the same entity, even if its public alias changes.
        var old=new Gson().fromJson(previous,NativeState.class);
        aliases.clear();
        identities.clear();
        produced.clear();
        attempts.clear();
        var fractions=new HashMap<String,Long>();
        old.aliases.forEach((uuid,key) -> {
            Long carry=old.fractions.get(key);
            if (carry==null || carry==0) return;
            String ref="m"+UUID.randomUUID().toString().replace("-","").substring(0,14);
            require(identities.putIfAbsent(ref,uuid)==null);
            aliases.put(uuid,ref);
            fractions.put(ref,carry);
        });
        accounts.restore(fractions);
        tactics.restore(old.ordnance);
    }
    @Override void restorePrivate(JsonObject state) {
        var stored=new Gson().fromJson(state,NativeState.class);
        aliases.clear();
        identities.clear();
        stored.aliases.forEach((uuid,ref) -> {
            require(identities.putIfAbsent(id(ref),uuid)==null && !ref.equals("queen"));
            aliases.put(uuid,ref);
        });
        accounts.restore(stored.fractions);
        produced.clear(); produced.addAll(stored.produced);
        attempts.clear(); attempts.putAll(stored.attempts);
        tactics.restore(stored.ordnance);
    }
}
