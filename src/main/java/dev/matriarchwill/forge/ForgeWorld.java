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
    private final Map<String,Set<LivingEntity>> byDimension=new HashMap<>();
    private final Set<LivingEntity> queens=new LinkedHashSet<>();
    private record Joining(LivingEntity entity,boolean fromDisk,SpawnParams order) {}
    private final Map<LivingEntity,Joining> joining=new IdentityHashMap<>();
    private final Map<UUID,Long> inactive=new LinkedHashMap<>();
    private final Map<LivingEntity,Long> witnessedDeaths=new IdentityHashMap<>();
    private final Set<LivingEntity> observers=new LinkedHashSet<>();
    private final Set<UUID> authorizedNodes=new HashSet<>();
    private final Map<UUID,String> aliases = new HashMap<>();
    private final Map<String,UUID> identities = new HashMap<>();
    private final Map<UUID,Long> births = new HashMap<>();
    private final Set<String> priorMinds = new LinkedHashSet<>(), priorCradles = new LinkedHashSet<>();
    private final Set<String> linked = new HashSet<>();
    private final Map<String,Map<String,Long>> scans=new HashMap<>();
    private final Map<String,Long> lastSight = new HashMap<>();
    private final Map<String,String> settlements = new HashMap<>();
    private final Set<UUID> produced = new HashSet<>();
    private final Map<UUID,SpawnParams> attempts = new HashMap<>();
    private SpawnParams dispatch;
    private LivingEntity reviewedProduct;
    private NativeAccounts accounts;
    private OwnDamageCapture capture;
    private boolean registered;
    private record Encounter(String ref,String dimension,boolean visible,boolean mental) {}
    private final Map<LivingEntity,Encounter> encounters=new IdentityHashMap<>();
    private final Map<String,LivingEntity> targets=new HashMap<>();
    private final SightBudget<LivingEntity> sightBudget=new SightBudget<>(1024);
    private int deathRays;
    private final Map<Mob,List<LivingEntity>> visibleTargets=new IdentityHashMap<>();
    private int rotation;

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
        OrdnanceHooks.install(tactics);
        NativeImpact.install(tactics);
        registered=true;
    }
    void shutdown() {
        requireMainThread();
        if (registered) {
            NativeImpact.uninstall(tactics);
            OrdnanceHooks.uninstall(tactics);
            MinecraftForge.EVENT_BUS.unregister(tactics);
            MinecraftForge.EVENT_BUS.unregister(dispatcher);
            registered=false;
        }
        uninstall();
        loaded.clear();
        byDimension.clear();
        queens.clear();
    }
    @Override void install() {
        requireMainThread();
        require(capture==null);
        capture = new OwnDamageCapture(stack.perception,this,stack.adapters,this::tick);
        capture.contacts.onImpact(tactics::wallImpact);
        capture.install();
        spore.roundClock(stack.fire.roundClock());
        stack.behavior.contactReporter((ref,surface,result) -> capture.contacts.confirmedBreak(
                ref,surface.pos(),surface.face(),surface.hardness(),surface.method().equals("explosion"),
                result.outcome(),result.tick()));
        HatchHooks.install(new HatchHooks(this,stack.ledger,config,this,accounts,stack.production));
        NaturalLink.install(HookCheck.verified("scan") ? this : null);
        ProtoIncome.install(HookCheck.ready("income","cradle") ? new ProtoIncome(stack.ledger,accounts) : null);
        if (migrationReady()) spore.installMigration(stack.evolution,this::tick,stack.legion::retireOrders);
    }
    @Override void observeHatches() {
        requireMainThread();
        HatchHooks.observe(new HatchHooks(this,stack.ledger,config,this,accounts,stack.production));
    }
    @Override void uninstall() {
        requireMainThread();
        HatchHooks.install(null);
        if (capture!=null) {
            capture.close();
            capture=null;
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
        encounters.clear();
        targets.clear();
        observers.clear();
        sightBudget.reset();
        deathRays=0;
        visibleTargets.clear();
        authorizedNodes.clear();
        witnessedDeaths.clear();
        priorMinds.clear();
        priorCradles.clear();
        settlements.clear();
    }

    @Override public void nativeHeatUnresolved() { review("heat"+now); }
    @Override boolean undoReadHeat(float delta) { return spore.removeHeat(get("queen"),delta); }
    ContactFeedbackTracker contacts() { return capture==null ? null : capture.contacts; }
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
        // Initial world indexing precedes assembly. Later joins use all registered adapters.
        if (!(e instanceof ServerPlayer) && (stack==null ? spore.classify(e) : stack.adapters.classify(e)).tier()==UnitTier.UNKNOWN
                && !"spore:fungoid_blob".equals(species(e))) return;
        if (loaded.get(e.getUUID())!=e) joining.putIfAbsent(e,new Joining(e,fromDisk,dispatch));
    }
    private boolean present(Entity entity) {
        return entity!=null && entity.isAddedToWorld() && !entity.isRemoved() && entity.level() instanceof ServerLevel l
                && l.getServer()==server && l.getEntity(entity.getUUID())==entity;
    }
    /** addFreshEntity's confirmed return can publish the same identity earlier than END. */
    private boolean confirm(LivingEntity e) {
        if (loaded.get(e.getUUID())==e) return true;
        var arrival=joining.get(e);
        if (arrival==null || !present(e)) return false;
        joining.remove(e);
        var old=loaded.put(e.getUUID(),e);
        if (old!=null && old!=e) {
            forgetEncounter(old);
            unindex(old);
        }
        byDimension.computeIfAbsent(dimension(e),key -> new LinkedHashSet<>()).add(e);
        if ("spore:matriarch".equals(species(e))) queens.add(e);
        inactive.remove(e.getUUID());
        if (!arrival.fromDisk) {
            births.put(e.getUUID(),now);
            if (arrival.order!=null && stack.adapters.classify(e).organoid() && !species(e).equals("spore:matriarch")) {
                if (arrival.order.templateId()!=null) e.getPersistentData().putBoolean(HatchHooks.CUSTOM_PRODUCT,true);
                attempts.put(e.getUUID(),arrival.order);
                produced.add(e.getUUID());
            }
        }
        return true;
    }
    private void unindex(LivingEntity entity) {
        queens.remove(entity);
        var actors=byDimension.get(dimension(entity));
        if (actors!=null && actors.remove(entity) && actors.isEmpty()) byDimension.remove(dimension(entity));
    }
    void confirmJoins(java.util.function.Consumer<Entity> admit) {
        requireMainThread();
        var candidates=new ArrayList<>(joining.values());
        candidates.sort(Comparator.comparingInt(row -> row.entity.getId()));
        for (var arrival:candidates) {
            var e=arrival.entity;
            if (confirm(e)) admit.accept(e);
            else joining.remove(e,arrival);
        }
        pruneIdentities();
    }
    private void pruneIdentities() {
        if (stack==null) return;
        if (inactive.isEmpty()) return;
        var carry=accounts.carry();
        var managed=stack.behavior.managed();
        var reviewed=stack.production.deliveries().reviewedIdentities();
        var it=inactive.entrySet().iterator();
        while (it.hasNext()) {
            var entry=it.next();
            if (inactive.size()<=256 && now-entry.getValue()<1200) break;
            UUID uuid=entry.getKey();
            String ref=aliases.get(uuid);
            if (ref==null) { it.remove(); continue; }
            if (attempts.containsKey(uuid) || reviewed.contains(ref) || reviewed.contains(uuid.toString())
                    || stack.legion.holdsIdentity(ref)
                    || stack.production.deliveries().pending(ref).isPresent()
                    || stack.production.deliveries().natural(ref).filter(n->Set.of("offline","pending").contains(n.status())).isPresent()
                    || accounts.frozen(ref) || carry.getOrDefault(ref,0L)!=0 || stack.minds.hasNode(ref)
                    || managed.contains(ref) || stack.ledger.recycling().holds(ref)) continue;
            produced.remove(uuid);
            identities.remove(ref);
            aliases.remove(uuid);
            it.remove();
        }
    }
    void witnessDeath(LivingEntity e) {
        if (stack==null || !stack.active() || e instanceof ServerPlayer || loaded.get(e.getUUID())!=e) return;
        // A cancelled earlier death in the same tick cannot attest a later one. Recheck the actual moment.
        witnessedDeaths.remove(e);
        if (e.isInvisible()) return;
        for (var eye:observers) {
            if (deathRays<=0) return;
            if (eye==e || !live(eye) || eye.level()!=e.level() || eye.distanceToSqr(e)>32*32) continue;
            deathRays--;
            if (eye.hasLineOfSight(e)) {
                witnessedDeaths.put(e,now);
                return;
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
        if (!(entity instanceof LivingEntity e)) return;
        joining.remove(e);
        forgetEncounter(e);
        if (loaded.get(e.getUUID())!=e) return;
        authorizedNodes.remove(e.getUUID());
        observers.remove(e);
        String ref=aliases.get(e.getUUID());
        if (ref!=null && stack!=null) {
            linked.remove(ref);
            scans.remove(ref);
            tactics.remove(ref);
            stack.behavior.invalidate(ref);
            boolean killed=e.getRemovalReason()==Entity.RemovalReason.KILLED;
            boolean discarded=e.getRemovalReason()==Entity.RemovalReason.DISCARDED;
            if (!killed) stack.legion.disconnected(ref);
            if (killed) stack.production.recordCarrierLost(ref,true);
            else if (discarded) stack.production.recordCarrierFailed(ref,"discarded");
            else stack.production.recordCarrierOffline(ref);
            if ("spore:fungoid_blob".equals(species(e))) {
                if (discarded) stack.production.deliveries().naturalResult(ref,null,null,false,now);
                else stack.production.deliveries().naturalLost(ref,killed,now);
            }
            if (killed) {
                if (species(e).equals(OrganKind.PROTO.id())) lostMind(ref);
                stack.legion.lost(ref,witnessedDeaths.containsKey(e));
                produced.remove(e.getUUID());
                if (stack.ledger.recycling().holds(ref)) stack.ledger.recycle(ref,true);
            } else if (e.getRemovalReason()==Entity.RemovalReason.DISCARDED && species(e).equals(OrganKind.PROTO.id())) {
                lostMind(ref);
            } else stack.minds.offline(ref);
            if (discarded) produced.remove(e.getUUID());
            inactive.put(e.getUUID(),now);
            stack.production.cradle(ref,false);
            if (e instanceof dev.matriarchwill.evolution.MutationDraw.Host) spore.bindMutation(e,null,null,null,this::tick);
        }
        witnessedDeaths.remove(e);
        births.remove(e.getUUID());
        loaded.remove(e.getUUID(),e);
        unindex(e);
    }
    @Override public String ref(Entity e) {
        if (!(e instanceof LivingEntity living) || !confirm(living)) return null;
        if (living instanceof ServerPlayer) return encounterRef(living);
        if (e.getUUID().equals(auth.owner())) return "queen";
        String prior=aliases.get(e.getUUID());
        if (prior!=null) return prior;
        String prefix=species(e).equals("spore:proto") ? "m" : "u";
        String ref;
        do { ref=prefix+UUID.randomUUID().toString().replace("-","").substring(0,14); }
        while (identities.putIfAbsent(ref,e.getUUID())!=null);
        aliases.put(e.getUUID(),ref);
        return ref;
    }
    @Override public Optional<String> knownRef(Object actor) {
        requireMainThread();
        if (actor instanceof net.minecraftforge.entity.PartEntity<?> part) actor=part.getParent();
        if (!(actor instanceof LivingEntity e) || !dimension(e).equals(auth.dimension())) return Optional.empty();
        if (e instanceof ServerPlayer || encounters.containsKey(e)) return Optional.ofNullable(encounterRef(e));
        return Optional.ofNullable(ref(e));
    }
    LivingEntity get(String ref) {
        requireMainThread();
        LivingEntity e=targets.get(ref);
        if (e==null) e=loaded.get("queen".equals(ref) ? auth.owner() : identities.get(ref));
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
    @Override public boolean ownedCradle(Entity e) {
        return e!=null && species(e).equals(OrganKind.CRADLE.id()) && authorizedNode(e)!=null;
    }
    @Override boolean newborn(String ref) {
        var e=get(ref);
        return e!=null && (e==reviewedProduct || Objects.equals(births.get(e.getUUID()),now));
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
    @Override SeeThroughEvaluator.Sight sight() {
        return new SeeThroughEvaluator.Sight() {
            @Override public boolean visible(Object observer,Object target) {
                return observer instanceof LivingEntity eye && target instanceof ServerPlayer player
                        && eye.hurtTime==0 && sightAllowed(eye,player);
            }
            @Override public SeeThroughEvaluator.Visible equipment(Object target) {
                return OwnDamageCapture.SIGHT.equipment(target);
            }
        };
    }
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
        if (queen==null || !live(e) || !friendly(e)) return false;
        if (e.getPersistentData().contains(FACILITY_OWNER)
                && !facilityOwner().equals(e.getPersistentData().getString(FACILITY_OWNER))) return false;
        return MindNetworkManager.inside(block(queen.blockPosition()),block(e.blockPosition()),256,64)
                || authorizedNodes.contains(e.getUUID()) || produced.contains(e.getUUID()) && OrganKind.recyclable(species(e));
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
            if (!produced.contains(e.getUUID()) && queens.stream().anyMatch(other ->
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
                || !authorizedNodes.contains(e.getUUID()) || !Set.of("spore:proto","spore:cradle").contains(species(e))) return null;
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
        if (!HookCheck.verified("scan") || !linked(source)) return;
        String node=ref((Entity)source);
        for (Object raw : candidates) if (raw instanceof LivingEntity ally && live(ally)
                && stack.adapters.classify(ally).directEligible() && spore.linked(ally)) {
            String ref=ref(ally);
            if (ref!=null && inZone(node,ally))
                scans.computeIfAbsent(ref,key -> new LinkedHashMap<>()).put(node,now+1200);
        }
    }
    private boolean inZone(String node,LivingEntity e) {
        var sample=stack.minds.activeSample(node).orElse(null);
        return sample!=null && dimension(e).equals(sample.dimension())
                && MindNetworkManager.inside(sample.pos(),block(e.blockPosition()),128,128);
    }
    private boolean eligibleNode(LivingEntity e) {
        if (!live(e) || !friendly(e)) return false;
        if (e.getPersistentData().contains(FACILITY_OWNER))
            return facilityOwner().equals(e.getPersistentData().getString(FACILITY_OWNER));
        if (produced.contains(e.getUUID())) return true;
        return queens.stream().noneMatch(other -> other!=e && live(other)
                && "spore:matriarch".equals(species(other)) && !managedQueen(other)
                && MindNetworkManager.inside(block(other.blockPosition()),block(e.blockPosition()),256,64));
    }
    private void nodes(List<LivingEntity> known,boolean end) {
        var queen=get("queen");
        var minds=new LinkedHashSet<String>();
        var cradles=new LinkedHashSet<String>();
        var candidates=new LinkedHashMap<LivingEntity,BlockPos>();
        towers=0;
        authorizedNodes.clear();
        for (var e : known) {
            if (!live(e)) {
                if (e.isDeadOrDying() && species(e).equals(OrganKind.PROTO.id())) lostMind(aliases.get(e.getUUID()));
                continue;
            }
            witnessedDeaths.remove(e);
            if (species(e).equals("spore:proto") && eligibleNode(e)) candidates.put(e,block(e.blockPosition()));
        }
        if (queen!=null && HookCheck.verified("proto")) RelayCoverage.connect(block(queen.blockPosition()),
                config.current().supplyFreeRadiusBlocks(),candidates,e -> produced.contains(e.getUUID()),e -> {
                    authorizedNodes.add(e.getUUID());
                    var sample=accounts.read(e,IncomeSource.MIND);
                    if (sample==null || sample.points()<0) { authorizedNodes.remove(e.getUUID()); return false; }
                    String ref=sample.ref();
                    minds.add(ref);
                    stack.minds.sample(new MindNetworkManager.Sample(ref,ref,dimension(e),block(e.blockPosition()),true,
                            sample.dormant(),accounts.balance(ref,sample.points()),0,now));
                    if (end && stack.minds.online(ref) && EchoLedgerData.get(server).receive((ServerLevel)e.level(),
                            e.blockPosition(),128,stack.scope.queenEpoch())) stack.alert(ref,"unconfirmed_echo",now);
                    return stack.minds.online(ref);
                });
        for (var ref : priorMinds) if (!minds.contains(ref)) stack.minds.offline(ref);
        for (var e:known) {
            if (!live(e)) continue;
            String type=species(e);
            if (type.equals("spore:vigil") && (domain(e) || minds.stream().anyMatch(n->inZone(n,e)))) towers++;
            if (type.equals("spore:cradle") && HookCheck.ready("cradle","natural_child","salvage_cradle") && eligibleNode(e)
                    && (domain(e) || minds.stream().anyMatch(n->inZone(n,e)))) {
                authorizedNodes.add(e.getUUID());
                String ref=authorizedNode(e);
                if (ref==null) { authorizedNodes.remove(e.getUUID()); continue; }
                cradles.add(ref);
                stack.production.cradle(ref,true);
            }
        }
        for (var ref : priorCradles) if (!cradles.contains(ref)) stack.production.cradle(ref,false);
        priorMinds.clear(); priorMinds.addAll(minds);
        priorCradles.clear(); priorCradles.addAll(cradles);
        scans.entrySet().removeIf(entry -> {
            var unit=get(entry.getKey());
            if (unit==null || !spore.linked(unit)) return true;
            entry.getValue().entrySet().removeIf(edge -> now>=edge.getValue() || !inZone(edge.getKey(),unit));
            return entry.getValue().isEmpty();
        });
    }

    private List<String> regions(LivingEntity e,String unit,List<String> online) {
        if (stack.minds.online(unit)) return List.of(unit);
        var nodes=new LinkedHashSet<String>();
        if (scans.containsKey(unit)) nodes.addAll(scans.get(unit).keySet());
        for (String node:online) if (inZone(node,e)) nodes.add(node);
        return List.copyOf(nodes);
    }
    void forgetEncounter(LivingEntity e) {
        var old=encounters.remove(e);
        if (old!=null) {
            targets.remove(old.ref());
            if (stack!=null) stack.perception.interruptSight(old.ref());
        }
    }
    private String encounterRef(LivingEntity e) {
        var entry=encounters.get(e);
        if (entry==null || !live(e) || e.isSpectator() || !entry.dimension().equals(dimension(e))) return null;
        return entry.ref();
    }
    private String encounter(LivingEntity target,boolean visible,boolean mental) {
        var old=encounters.get(target);
        if (!visible && !mental) { forgetEncounter(target); return null; }
        if (old!=null && (old.visible() && !visible || !old.dimension().equals(dimension(target))
                || old.mental() && !mental)) forgetEncounter(target);
        String ref=encounterRef(target);
        if (ref==null) {
            do { ref="p"+UUID.randomUUID().toString().replace("-","").substring(0,16); }
            while (targets.putIfAbsent(ref,target)!=null);
        }
        encounters.put(target,new Encounter(ref,dimension(target),visible,mental));
        return ref;
    }
    private boolean sightAllowed(LivingEntity eye,LivingEntity target) {
        if (eye==target || !live(eye) || !live(target) || target.isInvisible() || target.isSpectator()
                || eye.level()!=target.level() || eye.distanceToSqr(target)>64*64) return false;
        return sightBudget.test(eye,target,(source,subject) -> subject instanceof ServerPlayer
                ? OwnDamageCapture.SIGHT.visible(source,subject) : source.hasLineOfSight(subject));
    }
    boolean canSee(Mob eye,LivingEntity target) {
        return target!=null && eye!=target && !eye.isAlliedTo(target) && !(target instanceof ServerPlayer p && p.isCreative())
                && !species(target).startsWith("spore:") && sightAllowed(eye,target);
    }
    List<LivingEntity> visible(Mob eye) {
        return visibleTargets.computeIfAbsent(eye,key ->
                dev.matriarchwill.tactics.IndiscriminateTargetGoal.visible(eye,32,other -> !species(other).startsWith("spore:"),
                        other -> sightAllowed(eye,other)));
    }
    String acquireTarget(LivingEntity e) {
        if (e instanceof ServerPlayer) {
            var ref=encounterRef(e);
            return ref==null && live(e) && !e.isSpectator() ? encounter(e,true,false) : ref;
        }
        return encounter(e,true,false);
    }
    private void encounterPlayers(List<ServerPlayer> players,Map<ServerPlayer,List<LivingEntity>> sightings,boolean end) {
        var queen=get("queen");
        var current=new HashSet<LivingEntity>();
        for (var p:players) {
            if (p.connection==null || !p.connection.isAcceptingMessages() || !live(p) || p.isSpectator()) continue;
            boolean mental=queen!=null && primary().isInMatriarchMentalDomain(queen,p) && !primary().wearsMentalProtectionHelmet(p);
            var witnesses=sightings.getOrDefault(p,List.of());
            if (witnesses.isEmpty() && !mental) continue;
            current.add(p);
            String target=encounter(p,!witnesses.isEmpty(),mental);
            for (var eye:witnesses) {
                String source=ref(eye);
                stack.perception.sampleSight(source,target,now,true);
                if (!end || eye.distanceToSqr(p)>32*32) continue;
                String pair=source+"/"+target;
                Long prior=lastSight.put(pair,now);
                if (prior!=null && now-prior<=1) continue;
                var event=new JsonObject();
                event.addProperty("target_ref",target);
                String node=stack.perception.ally(source).map(PerceptionEngine.Unit::region).orElse(null);
                stack.perception.stage(new EventBusSink.Event("seen"+UUID.randomUUID().toString().replace("-","").substring(0,24),
                        "enemy",source,node,now,event));
            }
        }
        for (var other:List.copyOf(encounters.keySet())) {
            if (current.contains(other)) continue;
            if (!(other instanceof ServerPlayer) && live(other) && observers.stream().anyMatch(o -> o instanceof Mob m
                    && m.distanceToSqr(other)<=32*32 && canSee(m,other))) continue;
            forgetEncounter(other);
        }
        if (end) lastSight.values().removeIf(t -> now-t>1);
    }

    @Override void refresh(boolean end) {
        requireMainThread();
        if (capture==null || !stack.active()) return;
        var known=List.copyOf(byDimension.getOrDefault(auth.dimension(),Set.of()));
        nodes(known,end);
        var online=stack.minds.onlineRefs();
        var allies=new ArrayList<OwnDamageCapture.Ally>();
        var players=new ArrayList<ServerPlayer>();
        var subjects=new LinkedHashMap<LivingEntity,List<String>>();
        observers.clear();
        var formerlyLinked=Set.copyOf(linked);
        linked.clear();
        visibleTargets.clear();
        sightBudget.reset();
        if (!end) deathRays=128;
        for (var e:known) {
            if (!live(e)) continue;
            if (e instanceof ServerPlayer p) { if (!p.isSpectator()) players.add(p); continue; }
            var type=stack.adapters.classify(e);
            if (type.tier()==UnitTier.UNKNOWN || type.multipart() || type.projectile() || !friendly(e)) continue;
            boolean owner=managedQueen(e), mind=type.species().equals("spore:proto");
            if (type.species().equals("spore:matriarch") && !owner) continue;
            if (e.getPersistentData().contains(FACILITY_OWNER)
                    && !facilityOwner().equals(e.getPersistentData().getString(FACILITY_OWNER))) continue;
            String ref=ref(e);
            var zones=regions(e,ref,online);
            boolean connected=owner || (mind ? stack.minds.online(ref) : !zones.isEmpty() || domain(e));
            if (mind && !connected || !connected && !stack.legion.isDirect(ref) && !stack.legion.isElite(ref)) {
                if (e instanceof dev.matriarchwill.evolution.MutationDraw.Host) spore.bindMutation(e,null,null,null,this::tick);
                continue;
            }
            if (connected) linked.add(ref);
            if (connected && (owner || mind || type.tier()==UnitTier.HYPER || type.tier()==UnitTier.CALAMITY
                    || type.species().equals("spore:vigil"))) observers.add(e);
            subjects.put(e,zones);
            if (e instanceof dev.matriarchwill.evolution.MutationDraw.Host) {
                String node=zones.stream().filter(n -> stack.evolution.active(n,now)).findFirst().orElse(null);
                spore.bindMutation(e,node!=null && connected && mutationReady() ? stack.evolution : null,ref,node,this::tick);
            }
        }
        for (String ref:formerlyLinked) if (!linked.contains(ref) && !tactics.continuing(ref))
            stack.legion.disconnected(ref);
        // Give participating players a bounded share before dense friendly formations use the ray budget.
        var sightings=new IdentityHashMap<ServerPlayer,List<LivingEntity>>();
        if (!players.isEmpty()) Collections.rotate(players,-(int)(now%players.size()));
        playerRays: for (var player:players) for (var eye:observers) {
            if (sightBudget.used()>=256) {
                sightBudget.truncated();
                break playerRays;
            }
            if (sightAllowed(eye,player)) sightings.computeIfAbsent(player,p -> new ArrayList<>()).add(eye);
        }
        var subjectsInTurn=new ArrayList<>(subjects.entrySet());
        if (!subjectsInTurn.isEmpty()) {
            Collections.rotate(subjectsInTurn,-rotation);
            if (end) rotation=(rotation+64)%subjectsInTurn.size();
        }
        for (var row:subjectsInTurn) {
            var e=row.getKey();
            String ref=ref(e);
            boolean connected=linked.contains(ref);
            var witnessed=new LinkedHashSet<String>();
            boolean seen=false;
            if (connected) for (var eye:observers) {
                if (!sightBudget.room()) break;
                if (eye==e || eye.distanceToSqr(e)>32*32 || !sightAllowed(eye,e)) continue;
                seen=true;
                for (String zone:subjects.get(eye)) if (row.getValue().contains(zone)) witnessed.add(zone);
                if (witnessed.size()==row.getValue().size()) break;
            }
            var zones=seen ? witnessed : new LinkedHashSet<>(row.getValue());
            if (zones.isEmpty()) zones.add(null);
            for (String node:zones) allies.add(new OwnDamageCapture.Ally(ref,e.getId(),dimension(e),node,
                    stack.legion.teamOf(ref).orElse(null),stack.legion.orderOf(ref),connected,seen,stack.legion.observing(ref)));
        }
        capture.refresh(allies,primary(),stack.legion,stack.minds,sightBudget.partial());
        encounterPlayers(players,sightings,end);
        if (sightBudget.partial()) stack.perception.markPartial();
        if (!end) return;
        capture.tickEnd();
        tactics.finishContacts();
        reconcileNative();
        births.values().removeIf(t -> t<now);
    }

    @Override public Optional<Soldier> unit(String ref) { return tactics.unit(ref); }
    @Override public boolean connected(String ref) {
        if (!controlled(ref)) return false;
        var type=stack.adapters.classify(get(ref));
        return type.directEligible() || type.species().equals("spore:vigil");
    }
    @Override public boolean canDeliver(String ref) { return connected(ref); }
    @Override public boolean continuesLeg(String ref,String order,int revision) {
        return revision==stack.legion.revisionOf(ref) && Objects.equals(order,stack.legion.orderOf(ref))
                && tactics.continuing(ref);
    }
    @Override boolean executing(String ref,String order) {
        return connected(ref) && Objects.equals(order,stack.legion.orderOf(ref));
    }
    /** An in-progress flight can climb above the ground coverage box, never beyond the current relay footprint. */
    boolean flightSignal(Mob mob) {
        if (!stack.active() || !live(mob) || !friendly(mob) || !able(mob)
                || !dev.matriarchwill.tactics.SegmentNavigation.flying(mob)) return false;
        var queen=get("queen");
        if (queen==null) return false;
        var here=point(mob);
        if (dev.matriarchwill.tactics.WaypointPlanner.flightLeg(here,point(queen),256)) return true;
        for (var key:stack.minds.onlineRefs()) {
            var relay=get(key);
            if (relay!=null && dev.matriarchwill.tactics.WaypointPlanner.flightLeg(here,point(relay),128)) return true;
        }
        return false;
    }
    private static boolean able(Mob mob) {
        return !mob.isNoAi() && !mob.isPassenger() && !mob.isVehicle() && !mob.isDeadOrDying() && !mob.isSleeping();
    }
    boolean controlled(String ref) {
        return stack.active() && linked.contains(ref) && get(ref) instanceof Mob mob && able(mob);
    }
    @Override public List<String> inArea(Point center,double radius) {
        return linked.stream().filter(ref -> stack.perception.authorized(ref,SensoryChannel.SELF_POS))
                .filter(ref -> unit(ref).filter(u -> u.pos().distance(center)<=radius).isPresent()).toList();
    }
    @Override public Execution issue(String ref,Command cmd,boolean permit) { return tactics.issue(ref,cmd,permit); }
    @Override public void clear(String ref) { tactics.clear(ref); }
    @Override public void clear(String ref,String order,int revision) { tactics.clear(ref,order,revision); }
    @Override public boolean canExpand(String ref) {
        return controlled(ref) && stack.adapters.classify(get(ref)).tier()==UnitTier.HYPER;
    }
    @Override public Execution expandAt(String ref,Command cmd) {
        if (cmd.expedition()!=ExpeditionMode.EXPAND || !canExpand(ref) || !(get(ref) instanceof Mob mob))
            return Execution.UNKNOWN;
        if (!spore.assignExpansionNest(mob)) return Execution.BLOCKED;
        tactics.clear(ref,cmd.orderId(),cmd.revision());
        performed(ref,cmd,true);
        return Execution.APPLIED;
    }
    @Override void evaluate() { tactics.evaluate(); }
    @Override public void recordDiscoveredFromSuccession(String expected,String source,String successor,long tick) {
        requireMainThread();
        var old=get(source);
        var child=get(successor);
        if (tick!=now || !stack.active() || old==null || child==null || old==child || old.level()!=child.level()
                || !linked.contains(source) || !friendly(old) || !friendly(child)
                || !source.equals(aliases.get(old.getUUID())) || !successor.equals(aliases.get(child.getUUID()))
                || !stack.adapters.classify(child).directEligible()) return;
        stack.perception.recordDiscoveredFromSuccession(expected,new PerceptionEngine.DiscoveryProof(
                stack.scope,child.getUUID(),species(child),live(child),true));
    }
    private void discoverProduct(String carrier,Entity child) {
        var delivery=stack.production.deliveries().delivery(carrier).orElse(null);
        if (delivery==null || !delivery.product().equals(aliases.get(child.getUUID()))
                || !child.getUUID().equals(identities.get(delivery.product())) || !live(child)
                || !(child instanceof LivingEntity unit) || !stack.adapters.classify(unit).directEligible()) return;
        produced.add(child.getUUID());
        stack.perception.recordDiscoveredFromHatch(delivery.species(),new PerceptionEngine.DiscoveryProof(
                stack.scope,child.getUUID(),species(child),true,stack.sameReign()));
    }
    @Override public void audit(Entity parent,Entity child,HatchHooks.Route route,boolean added,int localCost) {
        if (!added || !stack.sameReign() || parent.level()!=child.level() || !live(child)) return;
        if (route==HatchHooks.Route.PRODUCT || route==HatchHooks.Route.WORKER) {
            String source=aliases.get(parent.getUUID());
            if (source==null || !parent.getUUID().equals(identities.get(source))) return;
            if (route==HatchHooks.Route.PRODUCT) {
                if (OrganKind.VERVA.id().equals(species(parent)) || OrganKind.RECONSTRUCTOR.id().equals(species(parent)))
                    discoverProduct(source,child);
            } else if ("spore:fungoid_blob".equals(species(parent))) {
                var row=stack.production.deliveries().natural(source).orElse(null);
                if (row!=null && "delivered".equals(row.status()) && row.tick()==now
                        && child.getUUID().equals(identities.get(row.worker())))
                    stack.perception.recordDiscoveredFromHatch("spore:worker",new PerceptionEngine.DiscoveryProof(
                            stack.scope,child.getUUID(),species(child),true,true));
            }
            return;
        }
        if (!stack.active()) return;
        boolean known=managedQueen(parent) || authorizedNode(parent)!=null
                || parent instanceof LivingEntity carrier && (domain(carrier) || produced.contains(parent.getUUID()));
        if (!known) return;
        if (route==HatchHooks.Route.QUEEN) {
            if (species(child).equals("spore:matriarch") && parent instanceof LivingEntity) lostMind(ref(parent));
            return;
        }
        produced.add(child.getUUID());
        if (OrganKind.recyclable(species(child)) && managedQueen(parent)) {
            child.getPersistentData().putString(FACILITY_OWNER,facilityOwner());
        }
        if (route==HatchHooks.Route.CONSTRUCTOR && localCost>0) stack.alert(ref(parent),"constructor_paid",now);
    }

    private static boolean migrationReady() {
        return HookCheck.ready("knight","split","merge","evolve_add","evolve_discard");
    }
    @Override public boolean mutationReady() { return migrationReady() && spore.mutationReady(); }
    @Override public boolean available(OrganKind kind,String species) {
        if (!HookCheck.verified("carrier")) return false;
        return switch (kind) {
            case PROTO -> HookCheck.ready("proto","income","scan","salvage_proto");
            case CRADLE -> HookCheck.ready("cradle","natural_child","salvage_cradle");
            case SINKER -> HookCheck.verified("sinker");
            case RECONSTRUCTOR -> HookCheck.ready("womb","salvage_womb");
            case VERVA -> HookCheck.verified("product");
            default -> ForgeRegistries.ENTITY_TYPES.containsKey(net.minecraft.resources.ResourceLocation.parse(kind.id()));
        };
    }
    @Override public List<String> nativeCandidates(String pool) {
        if (!"spore:random".equals(pool) || !HookCheck.verified("product")) return List.of();
        return spore.verwaCandidates();
    }
    @Override public Set<UnitCapability> capabilities(String species) {
        var result=EnumSet.noneOf(UnitCapability.class);
        result.addAll(super.capabilities(species));
        if (stack.adapters.owner(species).orElse(null)!=spore) return result;
        HookCheck.filterCapabilities(species,result);
        return result;
    }
    @Override public Set<SensoryChannel> channels(String species) {
        var channels=super.channels(species);
        if (!HookCheck.verified("damage")) {
            channels.remove(SensoryChannel.SELF_DAMAGE_EVENT);
            channels.remove(SensoryChannel.NET_HP_LOSS);
        }
        return channels;
    }
    @Override public boolean shellAllowed(Entity actor,net.minecraft.world.level.Level level,net.minecraft.core.BlockPos pos) {
        return managedQueen(actor) && HookCheck.verified("carrier") && level==actor.level()
                && !stack.adapters.isProtectedBlock(level,block(pos),actor);
    }
    @Override public void shellReceipt(Entity actor,HatchOrders.ShellReceipt receipt) {
        if (managedQueen(actor) && receipt.written()>0 && receipt.wombs()==0) review("shell"+now);
    }
    @Override public void salvaged(String unit) {
        if (stack.sameReign() && identities.containsKey(unit)) {
            if (stack.ledger.recycling().holds(unit)) stack.ledger.recycle(unit,true);
            stack.legion.retireMember(unit);
        }
    }
    @Override public StructureGriefGuard impactGuard() { return stack.active() ? stack.guard : null; }
    @Override public String sinkerOwner() { return stack.active() ? facilityOwner() : null; }
    @Override public boolean prepareSinker(Entity queen,net.minecraft.world.level.Level level,Entity mine,String order) {
        requireMainThread();
        return managedQueen(queen) && level instanceof ServerLevel serverLevel && level==queen.level()
                && mine.level()==level && HookCheck.verified("sinker") && isLoaded(level,block(mine.blockPosition()))
                && !stack.adapters.isProtectedBlock(level,block(mine.blockPosition()),queen)
                && spore.prepareSinker(serverLevel,queen,mine,order,config.current().structureGriefMode());
    }
    @Override public boolean confirmSinker(Entity mine,String order,boolean paid) {
        requireMainThread();
        return paid && stack.active() && HookCheck.verified("sinker") && live(mine)
                && produced.contains(mine.getUUID()) && facilityOwner().equals(mine.getPersistentData().getString(FACILITY_OWNER))
                && spore.confirmSinker(mine,order,true);
    }
    @Override void settledOrgans(String order,com.google.gson.JsonArray refs) {
        for (var row:refs) {
            var mine=get(id(row.getAsString()));
            if (mine!=null && species(mine).equals(OrganKind.SINKER.id()) && !confirmSinker(mine,order,true))
                review(order);
        }
    }
    @Override public Optional<GriefMode> sinker(Entity actor,SpawnParams params) {
        return HookCheck.verified("sinker") && producer(actor,OrganKind.SINKER,params) && stack.production.authorized(params)
                ? Optional.of(config.current().structureGriefMode()) : Optional.empty();
    }
    @Override public boolean detonationAllowed(Entity mine) {
        return stack.active() && live(mine) && HookCheck.verified("sinker") && mine.level() instanceof ServerLevel l
                && facilityOwner().equals(mine.getPersistentData().getString(HatchHooks.MINE_OWNER))
                && SporeCoreAdapter.mineReady(mine)
                && spore.safeSinkerImpact(l,mine.getOnPos(),mine,config.current().structureGriefMode());
    }
    @Override public ProductionManager.Landing resolveLanding(DeploymentQuoter.Plan plan,int line) {
        requireMainThread();
        var actor=get(plan.site().producer());
        if (actor==null || plan.center()==null || !(actor.level() instanceof ServerLevel level)
                || !plan.site().dimension().equals(dimension(actor)) || !available(plan.kind(),plan.species())
                || !managedQueen(actor) && !online(plan.site().producer())) return null;
        var at=switch(plan.mode()) {
            case "program" -> programSite(level,actor,plan.center(),plan.kind(),line);
            case "area" -> spore.findAreaSite(level,nativePos(plan.center()),plan.radius(),actor,plan.kind(),
                    p -> !stack.adapters.isProtectedBlock(level,block(p),actor)).map(ForgeWorld::block).orElse(null);
            case "exact" -> plan.pos();
            default -> null;
        };
        if (at==null || !isLoaded(level,at) || !spore.supported(level,nativePos(at),actor)) return null;
        boolean safe=plan.kind()!=OrganKind.SINKER
                || spore.safeSinkerImpact(level,nativePos(at),actor,config.current().structureGriefMode());
        if (!safe) return null;
        return new ProductionManager.Landing(at,true,stack.adapters.isProtectedBlock(level,at,actor),safe);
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
        for (var proof:stack.production.deliveries().reviews()) {
            if (proof.uuid()==null) continue;
            UUID uuid;
            try { uuid=UUID.fromString(proof.uuid()); }
            catch (IllegalArgumentException malformed) { continue; }
            var child=loaded.get(uuid);
            if (!live(child) || !friendly(child) || !stack.adapters.classify(child).directEligible()
                    || !identities.containsKey(proof.carrier())) continue;
            String product=ref(child);
            if (product==null || !uuid.equals(identities.get(product))) continue;
            // Eligibility is scoped to the exact delayed addition, never to other entities of the same species.
            reviewedProduct=child;
            try {
                if (stack.production.reconcileProduct(proof.order(),proof.carrier(),proof.uuid(),product,species(child)))
                    discoverProduct(proof.carrier(),child);
            } finally { reviewedProduct=null; }
        }
        for (var item : Map.copyOf(attempts).entrySet()) {
            var e=loaded.get(item.getKey());
            var p=item.getValue();
            if (!live(e) || p.species()==null || !stack.production.needsReview(p.orderId())) continue;
            boolean directed=tier(p.species())==UnitTier.CALAMITY;
            if (directed ? !species(e).equals(OrganKind.RECONSTRUCTOR.id())
                    || !p.species().equals(e.getPersistentData().getString(HatchHooks.DIRECTED_WOMB))
                    : !species(e).equals(OrganKind.VERVA.id())) continue;
            if (directed && !e.getPersistentData().getBoolean(HatchHooks.SHELL_CONFIRMED)) continue;
            var receipt=new SpawnReceipt(p.orderId(),p.line(),p.attempt(),true,ref(e),directed,
                    directed ? List.of(ref(e)) : List.of(),null);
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
    @Override public Optional<PlayerCueDispatcher.Proof> death(LivingDropsEvent event) {
        var entity=event.getEntity();
        String ref=ref(entity);
        if (!stack.active() || event.isCanceled() || ref==null || !stack.legion.isDirect(ref)
                || !entity.isDeadOrDying() || !dimension(entity).equals(auth.dimension())) return Optional.empty();
        return Optional.of(new PlayerCueDispatcher.Proof(new Key(stack.scope.queenEpoch(),ref,Kind.DIRECT_DEATH),
                evidenceFor(ref),entity));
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
                evidenceFor(node),e));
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
        var frozen=new HashSet<String>();
        var audit=previous.has("accountAudit") ? new Gson().fromJson(previous.get("accountAudit"),NativeAccounts.Audit.class)
                : new NativeAccounts.Audit(Set.of(),List.of());
        inactive.clear();
        old.aliases.forEach((uuid,key) -> {
            Long carry=old.fractions.get(key);
            if ((carry==null || carry==0) && !audit.frozen().contains(key)) return;
            String ref="m"+UUID.randomUUID().toString().replace("-","").substring(0,14);
            require(identities.putIfAbsent(ref,uuid)==null);
            aliases.put(uuid,ref);
            if (carry!=null && carry!=0) fractions.put(ref,carry);
            if (audit.frozen().contains(key)) frozen.add(ref);
        });
        accounts.restore(fractions);
        accounts.restoreAudit(new Gson().toJsonTree(new NativeAccounts.Audit(frozen,List.of())).getAsJsonObject());
        tactics.restore(old.ordnance);
    }
    @Override void restorePrivate(JsonObject state) {
        var stored=new Gson().fromJson(state,NativeState.class);
        aliases.clear();
        identities.clear();
        inactive.clear();
        stored.aliases.forEach((uuid,ref) -> {
            if (ref.startsWith("p")) return; // Strip old player aliases from pre-4B saves.
            if (!loaded.containsKey(uuid)) inactive.put(uuid,now);
            require(identities.putIfAbsent(id(ref),uuid)==null && !ref.equals("queen"));
            aliases.put(uuid,ref);
        });
        accounts.restore(stored.fractions);
        produced.clear(); produced.addAll(stored.produced);
        attempts.clear(); attempts.putAll(stored.attempts);
        tactics.restore(stored.ordnance);
    }
}
