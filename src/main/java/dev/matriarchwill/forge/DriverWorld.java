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
import dev.matriarchwill.tactics.LegionManager.*;
import dev.matriarchwill.vision.VisionDesk;
import java.nio.file.Path;
import java.util.*;
import java.util.function.IntSupplier;
import static dev.matriarchwill.core.Protocol.*;

/** Deterministic offline world boundary. Uses the same domain services as Forge; no game classes. */
final class DriverWorld extends RuntimeWorld implements ModAdapter, FeedbackServiceImpl.Port, SeeThroughEvaluator.Sight,
        StructureGriefGuard.Surface, SporeCoolingController.Body {
    private static final String DIMENSION = "minecraft:overworld";
    private static final class Actor {
        final String ref, type, reign;
        final UUID incarnation = UUID.randomUUID();
        final int id;
        final long born;
        Point point;
        long ready, balance;
        boolean linked = true;
        Actor(String ref, String type, int id, long now, Point point, String reign) {
            this.reign=reign;
            this.ref=ref; this.type=type; this.id=id; born=now; this.point=point;
        }
        BlockPos block() { return new BlockPos((int)point.x(),(int)point.y(),(int)point.z()); }
    }
    private final Thread thread = Thread.currentThread();
    private final Map<String,Actor> actors = new LinkedHashMap<>();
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
    private Actor add(String ref,String type,Point point) {
        var a = new Actor(ref,type,++serial,now,point,auth.scopes().queenEpoch());
        require(actors.putIfAbsent(ref,a)==null);
        return a;
    }

    @Override void install() {
        requireMainThread();
        require(!installed);
        installed = true;
        if (!Objects.equals(body,auth.owner())) seed();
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
    @Override public SpeciesClassification classify(Object actor) {
        return SporeCapabilityCatalog.classify(actor instanceof Actor a ? a.type : "unknown");
    }
    @Override public boolean isInMatriarchMentalDomain(Object queen,Object target) {
        return queen == actors.get("queen") && target == actors.get("p1") && isAvailable()
                && actors.get("queen").point.distance(actors.get("p1").point) <= 256;
    }
    @Override public boolean wearsMentalProtectionHelmet(Object target) {
        return !isAvailable() || target != actors.get("p1") || !actors.get("p1").linked;
    }
    @Override public boolean visible(Object eye,Object player) {
        return isAvailable() && eye instanceof Actor a && a.linked && player == actors.get("p1")
                && a.point.distance(actors.get("p1").point) <= 32;
    }
    @Override public SeeThroughEvaluator.Visible equipment(Object target) {
        if (target != actors.get("p1")) return null;
        var empty = new SeeThroughEvaluator.Gear("minecraft:air",false);
        return new SeeThroughEvaluator.Visible("offline",20,20,List.of(),empty,empty,Collections.nCopies(4,empty));
    }
    @Override MentalDomainScanner.Inventory inventory() {
        return target -> target instanceof Actor a && a==actors.get("p1")
                ? new MentalDomainScanner.Sample(a.point.x(),a.point.y(),a.point.z(),List.of()) : null;
    }
    @Override SeeThroughEvaluator.Sight sight() { return this; }
    @Override VisionDesk.Renderer localRenderer() { return null; } // No physical client in the driver.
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
        cues.put("recycled",now);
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
        boolean shell=kind==OrganKind.RECONSTRUCTOR && p.species()==null;
        return new SpawnReceipt(p.orderId(),p.line(),p.attempt(),true,shell ? null : refs.get(0),shell,shell ? refs : List.of(),null);
    }

    @Override public Optional<Soldier> unit(String ref) {
        var a=actors.get(ref);
        if (!isAvailable() || a==null || !classify(a).directEligible() && !a.type.equals("spore:vigil")) return Optional.empty();
        return Optional.of(new Soldier(ref,tier(a.type),a.type.equals("spore:vigil"),a.point,a.linked,false,true,List.of()));
    }
    @Override public List<String> inArea(Point center,double radius) {
        return actors.values().stream().filter(a -> a.linked && a.point.distance(center)<=radius && classify(a).directEligible())
                .map(a -> a.ref).toList();
    }
    @Override public Execution issue(String ref, Command cmd,boolean pathAllowed) {
        if (!connected(ref) || !pathAllowed && !cmd.hold()) return Execution.UNKNOWN;
        if (!isLoaded(this,new BlockPos((int)cmd.point().x(),(int)cmd.point().y(),(int)cmd.point().z()))) return Execution.BLOCKED;
        if (stack.legion.takeover(ref) && !stack.heat.takeover(now,stack.legion.orderOf(ref))) return Execution.UNKNOWN;
        commands.put(ref,cmd);
        if (!cmd.hold()) actors.get(ref).point=cmd.point();
        return Execution.APPLIED;
    }
    @Override public void clear(String ref) { commands.remove(ref); }
    @Override public Optional<BombardmentManager.Mount> inspect(String ref,FireSupport.Point at) {
        Actor a=actors.get(ref);
        if (!connected(ref) || !a.type.equals("spore:howitzer") || a.point.distance(new Point(at.x(),at.y(),at.z()))>128)
            return Optional.empty();
        return Optional.of(new BombardmentManager.Mount(this,this,a,true,a.ready==0,false,4));
    }
    @Override public void advance(String ref,FireSupport.Point point,BombardConfig cfg) {
        if (stack.fire.authorized(ref,point,cfg,now) && actors.get(ref).ready>0) actors.get(ref).ready--;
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
            if (a.type.equals("spore:proto"))
                stack.minds.sample(new MindNetworkManager.Sample(a.ref,a.ref,DIMENSION,a.block(),a.linked,false,a.balance,0,now));
            if (a.type.equals("spore:cradle")) stack.production.cradle(a.ref,
                    a.linked && a.reign.equals(stack.scope.queenEpoch()) && isLoaded(this,a.block()));
            if (a.ref.equals("p1")) continue;
            String node = a.point.x()<0 ? "m2" : "m1";
            units.add(new PerceptionEngine.Unit(a.ref,a.id,classify(a),node,stack.legion.isDirect(a.ref),stack.legion.isElite(a.ref),
                    stack.legion.teamOf(a.ref).orElse(null),stack.legion.orderOf(a.ref),a.linked,a.linked,
                    stack.legion.observing(a.ref),a.point.x(),a.point.y(),a.point.z(),20,20));
        }
        stack.perception.refresh(units,now,false);
        stack.sampleSight("v1","p1");
        if (!end) return;
        if (now>0 && now%20==0) remove(heat>50 ? 8 : 4);
        for (var entry : Map.copyOf(carriers).entrySet()) {
            Actor carrier = actors.get(entry.getKey());
            if (now-carrier.born<20) continue;
            var child=add("u"+(serial+1),entry.getValue(),carrier.point);
            stack.production.recordProduct(carrier.ref,child.ref,child.type,now);
            actors.remove(carrier.ref);
            carriers.remove(carrier.ref);
        }
    }
    @Override void evaluate() {
        for (String ref : stack.behavior.managed()) {
            var ctx=stack.ruleContext(ref,new JsonObject());
            for (var directive : stack.behavior.update(ctx,false)) {
                if (directive.actionId().equals("hold_position")) clear(ref);
                else if (directive.actionId().equals("emit_alert")) alert(ref,"alert",now);
                else if (directive.actionId().equals("trigger_capture_image")) stack.vision.requestCapture(ref,now);
            }
        }
    }
    @Override void evidence(EventBusSink.Event event) {
        String order=stack.legion.orderOf(event.sourceRef());
        if (order!=null) stack.legion.observed(order,event.sourceRef(),now);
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
    @Override public void send(FeedbackService.Cue cue,String ref,long tick) {
        if (entity(ref).isPresent()) cues.put(cue.name()+"/"+ref,tick);
    }
    @Override public void issue(String key,String ref,long tick) {
        if (online(ref)) echoes.issue(new FeedbackServiceImpl.Key(auth.scopes().queenEpoch(),key,FeedbackServiceImpl.Kind.RESEARCH_SETTLED),
                FeedbackServiceImpl.Guess.WATCH,config.current().mycelialEchoMode(),tick);
    }
    @Override public void finish(long tick) {
        cues.values().removeIf(t -> tick-t>20);
        if (dirty) { dirty=false; cues.put("echo",tick); }
    }
}
