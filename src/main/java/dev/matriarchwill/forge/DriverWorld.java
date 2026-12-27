package dev.matriarchwill.forge;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import dev.matriarchwill.api.*;
import dev.matriarchwill.behavior.StructureGriefGuard;
import dev.matriarchwill.behavior.StructureGriefGuard.Evidence;
import dev.matriarchwill.core.*;
import dev.matriarchwill.feedback.FeedbackServiceImpl;
import dev.matriarchwill.fire.*;
import dev.matriarchwill.hatch.DeploymentQuoter;
import dev.matriarchwill.mind.MindNetworkManager;
import dev.matriarchwill.perception.*;
import dev.matriarchwill.registry.*;
import dev.matriarchwill.spore.*;
import dev.matriarchwill.tactics.FormationPlanner.Point;
import dev.matriarchwill.tactics.WaypointPlanner;
import dev.matriarchwill.tactics.LegionManager.*;
import dev.matriarchwill.vision.VisionDesk;
import java.nio.file.Path;
import java.util.*;
import java.util.function.IntSupplier;
import static dev.matriarchwill.core.Protocol.*;

/** Deterministic offline world boundary. Uses the same domain services as Forge; no game classes. */
final class DriverWorld extends RuntimeWorld implements BombardmentManager.WeaponAdapter, FeedbackServiceImpl.Port, SeeThroughEvaluator.Sight,
        StructureGriefGuard.Surface, SporeCoolingController.Body {
    private static final String DIMENSION = "minecraft:overworld";
    static final class Actor {
        final String ref, type, reign;
        final UUID incarnation = UUID.randomUUID();
        final int id;
        final long born;
        Point point;
        BlockPos nest;
        long ready, balance;
        boolean linked = true, witnessed = true, spectator;
        List<MentalDomainScanner.Item> inventory = List.of();
        String dimension=DIMENSION;
        Actor(String ref, String type, int id, long now, Point point, String reign) {
            this.reign=reign;
            this.ref=ref; this.type=type; this.id=id; born=now; this.point=point;
        }
        BlockPos block() { return new BlockPos((int)point.x(),(int)point.y(),(int)point.z()); }
    }
    private final Thread thread = Thread.currentThread();
    private final Map<String,Actor> actors = new LinkedHashMap<>();
    private final Map<String,JsonObject> attacks=new HashMap<>();
    private final Map<String,Command> commands = new HashMap<>();
    private final Map<String,String> carriers = new LinkedHashMap<>();
    private final Map<String,Long> cues = new HashMap<>();
    private final FeedbackServiceImpl.Ledger echoes;
    private final List<String> launches = new ArrayList<>();
    private final Set<String> pending = new HashSet<>();
    private final Set<BlockPos> protectedSites = new HashSet<>();
    private int serial;
    private boolean opened, installed, dirty;
    private float heat;
    private IntSupplier online;
    private UUID body;
    long unlinkTick = Long.MAX_VALUE;
    boolean uncertainShot;

    DriverWorld(Path root) {
        this(root, new SessionAuthManager(), new GovernanceRegistry());
        auth.setup(GriefMode.STANDARD);
    }
    DriverWorld(Path root, SessionAuthManager auth, GovernanceProvider config) {
        super(root,auth,config);
        echoes = new FeedbackServiceImpl.Ledger(() -> dirty = true);
        protectedSites.add(new BlockPos(96,64,96));
    }
    Actor add(String ref,String type,Point point) {
        var a = new Actor(ref,type,++serial,now,point,auth.scopes().queenEpoch());
        require(actors.putIfAbsent(ref,a)==null);
        return a;
    }

    @Override void install() {
        requireMainThread();
        require(!installed);
        installed = true;
        if (!Objects.equals(body,auth.owner())) seed();
        stack.perception.domainPlayers(() -> actors.values().stream().filter(this::player).map(a -> a.ref).toList(),
                player -> player instanceof Actor a && player(a) && !a.spectator && a.dimension.equals(auth.dimension()));
        refresh(false);
    }
    private void seed() {
        body = auth.owner();
        actors.clear();
        carriers.clear();
        opened = false;
        heat = 0;
        add("queen","spore:matriarch",new Point(0,64,0));
        add("m1","spore:proto",new Point(8,64,0)).balance = 12 * FIXED_SCALE;
        add("m2","spore:proto",new Point(-8,64,0)).balance = 6 * FIXED_SCALE;
        add("u1","spore:howitzer",new Point(12,64,6));
        add("u2","spore:inf_human",new Point(10,64,4));
        add("u3","spore:knight",new Point(7,64,2));
        add("v1","spore:vigil",new Point(9,64,6));
        add("p1","minecraft:player",new Point(16,64,0));
    }
    @Override void uninstall() {
        installed = false;
        commands.clear();
        attacks.clear();
        cues.clear();
    }

    @Override public void requireMainThread() {
        if (thread != Thread.currentThread()) throw new IllegalStateException("Wrong world thread");
    }
    @Override public Optional<Object> level(String dimension) {
        requireMainThread();
        return DIMENSION.equals(dimension) && isAvailable() ? Optional.of(this) : Optional.empty();
    }
    @Override public Optional<Object> entity(String ref) {
        requireMainThread();
        return isAvailable() ? Optional.ofNullable(actors.get(ref)) : Optional.empty();
    }
    @Override public Optional<String> knownRef(Object actor) {
        requireMainThread();
        return actor instanceof Actor a && entity(a.ref).orElse(null)==a ? Optional.of(a.ref) : Optional.empty();
    }
    @Override public boolean isLoaded(Object level,BlockPos p) {
        if (level!=this || !isAvailable() || p.y() < -64 || p.y()>319) return false;
        if (Math.abs((long)p.x())<=512 && Math.abs((long)p.z())<=512) return true;
        return actors.values().stream().anyMatch(a -> a.type.equals("spore:proto") && a.linked
                && a.reign.equals(stack.scope.queenEpoch()) && MindNetworkManager.inside(a.block(),p,128,128));
    }
    @Override public boolean mobGriefing(Object level) { return level==this && isAvailable(); }
    @Override public boolean sensitive(Object level,BlockPos pos) { return !isLoaded(level,pos) || protectedSites.contains(pos); }
    @Override public Evidence evidence(Object level,BlockPos pos,Object actor) {
        return knownRef(actor).isPresent() && isLoaded(level,pos) && protectedSites.contains(pos)
                ? Evidence.VISIBLE : Evidence.NONE;
    }
    @Override public boolean isProtectedBlock(Object level,BlockPos pos,Object actor) {
        return !mobGriefing(level) || knownRef(actor).isEmpty() || sensitive(level,pos);
    }
    @Override ModAdapter adapter() { return this; }
    @Override StructureGriefGuard.Surface surface() { return this; }
    @Override FeedbackServiceImpl.Port feedback() { return this; }
    @Override public String adapterId() { return "offline_spore"; }
    @Override public boolean isAvailable() { return installed && auth.active() && Objects.equals(body,auth.owner()); }
    @Override public Optional<SpeciesClassification> describe(String species) {
        return SporeCapabilityCatalog.describe(species);
    }
    @Override public SpeciesClassification classify(Object actor) {
        return SporeCapabilityCatalog.classify(actor instanceof Actor a ? a.type : "unknown");
    }
    private boolean player(Actor a) { return a.type.equals("minecraft:player") && actors.get(a.ref)==a; }
    @Override public boolean isInMatriarchMentalDomain(Object queen,Object target) {
        return isAvailable() && queen instanceof Actor q && q==actors.get("queen")
                && target instanceof Actor p && player(p) && !p.spectator && q.dimension.equals(p.dimension)
                && Math.abs(q.point.x()-p.point.x())<=256 && Math.abs(q.point.z()-p.point.z())<=256
                && Math.abs(q.point.y()-p.point.y())<=64;
    }
    @Override public boolean wearsMentalProtectionHelmet(Object target) {
        return !isAvailable() || !(target instanceof Actor a) || !player(a) || !a.linked;
    }
    @Override public boolean visible(Object eye,Object player) {
        return isAvailable() && eye instanceof Actor a && a.linked && player instanceof Actor target
                && target==actors.get("p1") && !target.spectator && a.dimension.equals(target.dimension)
                && a.point.distance(target.point)<=32;
    }
    @Override public SeeThroughEvaluator.Visible equipment(Object target) {
        if (target != actors.get("p1")) return null;
        var empty = new SeeThroughEvaluator.Gear("minecraft:air",false);
        return new SeeThroughEvaluator.Visible("offline",20,20,List.of(),empty,empty,Collections.nCopies(4,empty));
    }
    @Override MentalDomainScanner.Inventory inventory() {
        return target -> target instanceof Actor a && player(a)
                ? new MentalDomainScanner.Sample(a.point.x(),a.point.y(),a.point.z(),a.inventory) : null;
    }
    @Override SeeThroughEvaluator.Sight sight() { return this; }
    @Override VisionDesk.Renderer localRenderer() { return null; } // No physical client in the driver.
    @Override boolean undoReadHeat(float delta) { return remove(delta); }
    @Override Optional<VisionDesk.Eye> eye(String ref) {
        Actor a = actors.get(ref);
        return a != null && a.linked && isAvailable() && stack.perception.authorized(ref,SensoryChannel.EYE_VIEW)
                ? Optional.of(new VisionDesk.Eye(a.id,DIMENSION,a.incarnation)) : Optional.empty();
    }
    @Override MindNetworkManager.Accounts accounts() {
        return (before,after) -> {
            requireMainThread();
            if (!before.keySet().equals(after.keySet())) return false;
            for (var ref : before.keySet()) if (!online(ref) || actors.get(ref).balance != before.get(ref)
                    || after.get(ref) < 0) return false;
            after.forEach((ref,value) -> actors.get(ref).balance=value);
            return true;
        };
    }

    @Override public Optional<Float> readMatriarchHeat(Object q) {
        return q == actors.get("queen") && isAvailable() ? Optional.of(heat) : Optional.empty();
    }
    @Override public boolean tryAddMatriarchHeat(Object q,float delta) {
        if (readMatriarchHeat(q).isEmpty() || !Float.isFinite(delta) || delta<0 || heat+delta>=100) return false;
        heat+=delta;
        return true;
    }
    @Override SporeCoolingController controller(IntSupplier count) {
        online=count;
        return new SporeCoolingController(this);
    }
    @Override boolean resumeCooling(SporeCoolingController controller) {
        return isAvailable() && controller.resumeBody(this);
    }
    @Override List<Boolean> tendrils() { return isAvailable() ? Collections.nCopies(4,true) : List.of(); }
    @Override public Optional<SporeCoolingController.Sample> sample() {
        return isAvailable() ? Optional.of(new SporeCoolingController.Sample(heat,opened || heat>=25,4,online.getAsInt()))
                : Optional.empty();
    }
    @Override public boolean force(boolean enabled) { opened=enabled && isAvailable(); return opened==enabled; }
    @Override public boolean remove(float amount) {
        if (!isAvailable() || !Float.isFinite(amount) || amount<0) return false;
        heat=Math.max(0,heat-amount);
        return true;
    }
    @Override public void opened(long tick) { cues.put("vent",tick); }
    @Override BlockPos supplyPosition(String ref) {
        requireMainThread();
        var source=actors.get(ref);
        return isAvailable() && source!=null && source.linked ? source.block() : null;
    }
    @Override DeploymentQuoter.Site queenSite() {
        return isAvailable() ? new DeploymentQuoter.Site("queen",DIMENSION,actors.get("queen").block()) : null;
    }
    @Override public boolean mutationReady() {
        return isAvailable() && dev.matriarchwill.evolution.MutationDraw.DEFAULTS.stream().allMatch(
                id -> tier(id)==UnitTier.EVOLVED);
    }
    @Override public List<String> nativeCandidates(String pool) {
        if (!"spore:random".equals(pool)) return List.of();
        return List.of("spore:inf_human","spore:inf_villager","spore:knight");
    }
    @Override public void recordDiscoveredFromSuccession(String species,String source,String successor,long tick) {
        var old=actors.get(source);
        var child=actors.get(successor);
        if (tick!=now || !stack.active() || old==null || child==null || old==child || !old.linked
                || !old.dimension.equals(child.dimension) || !auth.dimension().equals(child.dimension)
                || !old.reign.equals(stack.scope.queenEpoch()) || !child.reign.equals(old.reign)) return;
        stack.perception.recordDiscoveredFromSuccession(species,new PerceptionEngine.DiscoveryProof(
                stack.scope,child.incarnation,child.type,entity(successor).orElse(null)==child,true));
    }
    @Override public dev.matriarchwill.hatch.ProductionManager.Landing resolveLanding(DeploymentQuoter.Plan p,int line) {
        Object owner=entity(p.site().producer()).orElse(null);
        if (owner==null || p.center()==null) return null;
        BlockPos center=p.center(), at;
        if (p.mode().equals("program")) at=programSite(this,owner,center,p.kind(),line);
        else if (p.mode().equals("area")) {
            at=null;
            for (int radius=1;radius<=Math.min(32,p.radius()) && at==null;radius++)
                for (int sign : new int[]{1,-1}) {
                    var candidate=new BlockPos(center.x()+sign*radius,64,center.z());
                    if (Math.abs((long)center.y()-64)<=4 && !isProtectedBlock(this,candidate,owner)) {
                        at=candidate; break;
                    }
                }
        } else at=p.pos();
        if (at==null || !isLoaded(this,at)) return null;
        final var site=at;
        boolean safe=protectedSites.stream().noneMatch(q->MindNetworkManager.inside(q,site,4,4));
        return new dev.matriarchwill.hatch.ProductionManager.Landing(at,at.y()==64,isProtectedBlock(this,at,owner),safe);
    }
    @Override boolean newborn(String ref) { return actors.containsKey(ref) && actors.get(ref).born==now; }
    @Override BlockPos programSite(Object level,Object producer,BlockPos center,OrganKind kind,int line) {
        return new BlockPos(center.x()+3*line,center.y(),center.z());
    }
    @Override public boolean discardOrgan(String ref) {
        requireMainThread();
        var a=actors.get(ref);
        if (!stack.active() || a==null || !a.reign.equals(stack.scope.queenEpoch()) || !a.linked
                || !OrganKind.recyclable(a.type) || sensitive(this,a.block())
                || a.type.equals("spore:proto") && (ref.equals("m1") || ref.equals("m2"))) return false;
        if (!actors.remove(ref,a)) return false;
        if (a.type.equals("spore:proto")) stack.minds.lost(ref);
        return true;
    }
    @Override public SpawnReceipt spawnControlledOrgan(Object level,OrganKind kind,BlockPos pos,SpawnParams p) {
        Object owner=actors.get(p.producerRef());
        if (!producer(owner,kind,p) || isProtectedBlock(level,pos,owner)
                || kind==OrganKind.VERVA && (!SporeCapabilityCatalog.classify(p.species()).directEligible()
                        || tier(p.species())==UnitTier.CALAMITY)
                || kind==OrganKind.RECONSTRUCTOR && p.species()!=null && tier(p.species())!=UnitTier.CALAMITY)
            return new SpawnReceipt(p.orderId(),p.line(),p.attempt(),false,null,false,List.of(),PublicError.NOT_AVAILABLE);
        var refs = new ArrayList<String>();
        for (int i=0;i<p.count();i++) {
            var a=add("u"+(serial+1),kind.id(),new Point(pos.x()+i,pos.y(),pos.z()));
            refs.add(a.ref);
            if (p.species()!=null) carriers.put(a.ref,p.species());
        }
        boolean shell=kind==OrganKind.RECONSTRUCTOR;
        return new SpawnReceipt(p.orderId(),p.line(),p.attempt(),true,shell && p.species()==null ? null : refs.get(0),shell,shell ? refs : List.of(),null);
    }

    @Override public Optional<Soldier> unit(String ref) {
        var a=actors.get(ref);
        if (!isAvailable() || a==null || !stack.adapters.classify(a).directEligible() && !a.type.equals("spore:vigil")) return Optional.empty();
        return Optional.of(new Soldier(ref,tier(a.type),a.type.equals("spore:vigil"),a.point,a.linked,false,true,List.of()));
    }
    @Override public List<String> inArea(Point center,double radius) {
        return actors.values().stream().filter(a -> a.linked && a.point.distance(center)<=radius && stack.adapters.classify(a).directEligible())
                .map(a -> a.ref).toList();
    }
    @Override public Execution issue(String ref, Command cmd,boolean pathAllowed) {
        if (!connected(ref) || !pathAllowed && !cmd.hold()) return Execution.UNKNOWN;
        var actor=actors.get(ref);
        if (!cmd.hold()) {
            // One completed segment per offline permit. No simulation of native movement speed.
            var step=WaypointPlanner.step(actor.point,cmd.point(),32);
            if (!Set.of("spore:ptero","spore:hindenburg","spore:verfall").contains(actor.type)) {
                var ground=WaypointPlanner.ground((int)Math.floor(step.y()),y -> y==64);
                if (ground.isEmpty()) return Execution.BLOCKED;
                step=new Point(step.x(),ground.getAsInt(),step.z());
            }
            if (!isLoaded(this,new BlockPos((int)Math.floor(step.x()),(int)Math.floor(step.y()),(int)Math.floor(step.z())))
                    || !WaypointPlanner.advances(actor.point,step,cmd.point())) return Execution.BLOCKED;
            actor.point=step;
        }
        commands.put(ref,cmd);
        performed(ref,cmd,false);
        return Execution.APPLIED;
    }
    @Override public void clear(String ref) { commands.remove(ref); }
    @Override public void clear(String ref,String order,int revision) {
        var active=commands.get(ref);
        if (active!=null && Objects.equals(active.orderId(),order) && active.revision()==revision) commands.remove(ref);
    }
    @Override public boolean canExpand(String ref) {
        return unit(ref).filter(u -> u.connected() && u.tier()==UnitTier.HYPER).isPresent();
    }
    @Override public Execution expandAt(String ref,Command cmd) {
        if (!canExpand(ref) || cmd.expedition()!=ExpeditionMode.EXPAND) return Execution.UNKNOWN;
        var actor=actors.get(ref);
        actor.nest=actor.block();
        commands.put(ref,cmd);
        if (!actor.nest.equals(actor.block())) return Execution.UNKNOWN;
        performed(ref,cmd,true);
        return Execution.APPLIED;
    }
    boolean rangedAllowed(String ref) {
        var toggle=attacks.get(ref);
        return toggle==null || !toggle.has("ranged") || flag(toggle,"ranged");
    }
    @Override public Optional<BombardmentManager.Mount> inspectWeapon(Object actor,FireSupport.Point at) {
        if (!(actor instanceof Actor a) || !connected(a.ref) || !a.type.equals("spore:howitzer") || !rangedAllowed(a.ref) || a.point.distance(new Point(at.x(),at.y(),at.z()))>128)
            return Optional.empty();
        return Optional.of(new BombardmentManager.Mount(this,this,a,true,a.ready==0,false,4));
    }
    @Override public void advanceWeapon(Object actor,FireSupport.Point point,BombardConfig cfg) {
        if (actor instanceof Actor a && stack.fire.authorized(a.ref,point,cfg,now) && a.ready>0) a.ready--;
    }
    @Override public BombardReceipt fireEmptyPoint(Object level,Object shooter,BombardAim aim,BombardConfig cfg) {
        String ref=knownRef(shooter).orElseThrow();
        FireSupport.Point target=FireSupport.point(aim,1,1);
        boolean fired=stack.fire.authorized(ref,target,cfg,now) && inspect(ref,target).filter(BombardmentManager.Mount::ready).isPresent()
                && !isProtectedBlock(level,target.block(),shooter);
        if (fired) {
            actors.get(ref).ready=20;
            launches.add(cfg.orderId()+"/"+ref+"/"+cfg.round());
            if (uncertainShot) return new BombardReceipt(cfg.orderId(),ref,cfg.round(),null,false,PublicError.PENDING_REVIEW);
        }
        return new BombardReceipt(cfg.orderId(),ref,cfg.round(),fired,false,fired ? null : PublicError.NOT_AVAILABLE);
    }

    @Override void refresh(boolean end) {
        requireMainThread();
        if (now>=unlinkTick) actors.get("u1").linked=false;
        var units=new ArrayList<PerceptionEngine.Unit>();
        for (var a : actors.values()) {
            if (!a.linked) stack.legion.disconnected(a.ref);
            if (a.type.equals("spore:proto"))
                stack.minds.sample(new MindNetworkManager.Sample(a.ref,a.ref,DIMENSION,a.block(),a.linked,false,a.balance,0,now));
            if (a.type.equals("spore:cradle")) stack.production.cradle(a.ref,
                    a.linked && a.reign.equals(stack.scope.queenEpoch()) && isLoaded(this,a.block()));
            if (player(a)) continue;
            String node = a.point.x()<0 ? "m2" : "m1";
            boolean seen=a.linked && a.witnessed && List.of("queen","m1","m2","u1","v1").stream()
                    .map(actors::get).filter(Objects::nonNull).anyMatch(eye -> eye!=a && eye.linked
                            && a.dimension.equals(eye.dimension) && a.point.distance(eye.point)<=32);
            units.add(new PerceptionEngine.Unit(a.ref,a.id,stack.adapters.classify(a),node,stack.legion.isDirect(a.ref),stack.legion.isElite(a.ref),
                    stack.legion.teamOf(a.ref).orElse(null),stack.legion.orderOf(a.ref),a.linked,seen,
                    stack.legion.observing(a.ref),a.point.x(),a.point.y(),a.point.z(),20,20));
        }
        stack.perception.refresh(units,now,false);
        stack.sampleSight("v1","p1");
        if (!end) return;
        if (now>0 && now%20==0) remove(heat>50 ? 8 : 4);
        for (var entry : Map.copyOf(carriers).entrySet()) {
            Actor carrier = actors.get(entry.getKey());
            if (carrier==null) {
                stack.production.recordCarrierOffline(entry.getKey());
                continue;
            }
            if (now-carrier.born<20) continue;
            if (stack.production.beforeProduct(carrier.ref,entry.getValue(),false)) {
                var child=add("u"+(serial+1),entry.getValue(),carrier.point);
                stack.production.recordProduct(carrier.ref,child.incarnation.toString(),child.ref,child.type,now);
                stack.production.deliveries().delivery(carrier.ref).filter(d -> d.product().equals(child.ref)
                        && d.species().equals(entry.getValue())).ifPresent(d -> stack.perception.recordDiscoveredFromHatch(
                        d.species(),new PerceptionEngine.DiscoveryProof(stack.scope,child.incarnation,child.type,
                                entity(child.ref).orElse(null)==child,carrier.reign.equals(stack.scope.queenEpoch()))));
            }
            actors.remove(carrier.ref);
            carriers.remove(carrier.ref);
        }
    }
    @Override void evaluate() {
        attacks.clear();
        for (String ref : stack.behavior.managed()) {
            var ctx=stack.ruleContext(ref,new JsonObject());
            boolean urgent=stack.recent(ref).stream().anyMatch(e -> e.seenTick()==now);
            for (var directive : stack.behavior.update(ctx,urgent)) {
                if (!stack.behavior.ready(directive,now)) continue;
                switch (directive.actionId()) {
                    case "hold_position" -> { clear(ref); stack.behavior.executed(directive,now); }
                    case "emit_alert" -> stack.perception.ally(ref).ifPresent(u ->
                            stack.behavior.emitAlert(directive,u.region(),now,stack::behaviorAlert));
                    case "trigger_capture_image" -> stack.vision.requestCapture(ref,now)
                            .ifPresent(id -> stack.behavior.executed(directive,now));
                    case "toggle_native_attack" -> {
                        attacks.put(ref,directive.params());
                        stack.behavior.executed(directive,now);
                    }
                }
            }
        }
    }
    @Override JsonObject privateState() {
        var out = new JsonObject();
        out.addProperty("heat",heat);
        var balances = new JsonObject();
        actors.values().stream().filter(a -> a.type.equals("spore:proto"))
                .forEach(a -> balances.addProperty(a.ref,encodeFixed(a.balance)));
        out.add("balances",balances);
        var gson=new Gson();
        out.addProperty("serial",serial);
        out.add("facilities",gson.toJsonTree(actors.values().stream()
                .filter(a -> classify(a).organoid() && !a.ref.equals("queen")).toList()));
        out.add("carriers",gson.toJsonTree(carriers));
        return out;
    }
    @Override void newReign(JsonObject previous) {
        pending.clear();
        launches.clear();
        body=null;
    }
    @Override void restorePrivate(JsonObject state) {
        if (auth.owner()!=null && !auth.owner().equals(body)) seed();
        if (state.has("facilities")) {
            var gson=new Gson();
            actors.values().removeIf(a -> classify(a).organoid() && !a.ref.equals("queen"));
            for (var raw : state.getAsJsonArray("facilities")) {
                Actor a=gson.fromJson(raw,Actor.class);
                require(classify(a).organoid() && actors.putIfAbsent(id(a.ref),a)==null);
            }
            serial=Math.max(serial,integer(state,"serial"));
            carriers.clear();
            object(state,"carriers").entrySet().forEach(e -> carriers.put(id(e.getKey()),e.getValue().getAsString()));
        }
        heat = reading(state,"heat");
        object(state,"balances").entrySet().forEach(e -> {
            if (actors.containsKey(e.getKey())) actors.get(e.getKey()).balance = decodeLong(e.getValue().getAsString());
        });
    }
    @Override void review(String order) { pending.add(order); }
    @Override void settlement(String key,String node) { stack.feedback.issueEcho(key,node,now); }
    Optional<Long> cueTick(FeedbackService.Cue cue,String ref) {
        return Optional.ofNullable(cues.get(cue.name()+"/"+ref));
    }
    @Override public void send(FeedbackService.Cue cue,String ref,long tick) {
        if (entity(ref).isPresent()) cues.put(cue.name()+"/"+ref,tick);
    }
    @Override public void issue(String key,String ref,long tick) {
        if (online(ref)) echoes.issue(new FeedbackServiceImpl.Key(auth.scopes().queenEpoch(),key,FeedbackServiceImpl.Kind.RESEARCH_SETTLED),
                FeedbackServiceImpl.Guess.from(evidenceFor(ref)),config.current().mycelialEchoMode(),tick);
    }
    @Override public void finish(long tick) {
        cues.values().removeIf(t -> tick-t>20);
        if (dirty) { dirty=false; cues.put("echo",tick); }
    }
}
