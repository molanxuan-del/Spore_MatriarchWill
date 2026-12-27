package dev.matriarchwill.tactics;

import com.google.gson.*;
import dev.matriarchwill.api.*;
import dev.matriarchwill.behavior.*;
import dev.matriarchwill.config.GovernanceSnapshot;
import dev.matriarchwill.core.*;
import dev.matriarchwill.core.Envelope.*;
import dev.matriarchwill.fire.*;
import dev.matriarchwill.registry.*;
import dev.matriarchwill.tactics.FormationPlanner.Point;
import dev.matriarchwill.tactics.LegionManager.*;
import java.util.*;
import static dev.matriarchwill.core.Protocol.*;

/** Main-thread fixture. All seven tools use the frozen manifest. */
public final class LaneDWorld implements WorldBridgePort, LegionManager.Field, BombardmentManager.Battery,
        BehaviorEngine.Access, StructureGriefGuard.Surface, ModAdapter, PerceptionService {
    public final ToolRegistry tools;
    public final AdapterRegistry adapters = new AdapterRegistry();
    public final BehaviorBlockRegistry blocks = new BehaviorBlockRegistry();
    public final StructureGriefGuard guard;
    public final BehaviorEngine engine;
    public final BombardmentManager fire;
    public final LegionManager legion;
    public final Map<String,Soldier> units = new LinkedHashMap<>();
    public final Map<String,Command> commands = new HashMap<>();
    public final List<EventBusSink.Event> events = new ArrayList<>();
    public GovernanceSnapshot config = GovernanceSnapshot.defaults();
    public boolean grief = true, claim, inventory, loaded = true, online = true, connected = true,
            armed, ready = true, intact = true, allowRoster = true, blocked, newborn = true;
    public Boolean launched = true;
    public long now = 1, b, e;
    public int paths, releases, calls, inspected,expansions,issues,rosterCalls;
    public boolean priorityContainer = true,canPost = true,continuing;
    public String researchSeat="world/queen/mind/1";
    public boolean continuesLeg(String unit,String order,int revision) { return continuing; }
    public long takeoverEnergy, prep, funded;
    public double takeoverHeat;
    public boolean isPriorityContainerOrBed(Object level,BlockPos pos) { return priorityContainer; }
    public boolean canTakeover(String unit) { return true; }
    public boolean postTakeover(String unit,String order,long tick,QueenHeat.Charge charge) {
        if (!canPost) return false;
        takeoverEnergy += charge.energy();
        takeoverHeat += charge.heat();
        return true;
    }
    public boolean canExpand(String unit) { return true; }
    public Execution expandAt(String unit,Command command) { expansions++; return Execution.APPLIED; }
    public long quotePreparation(Set<String> army,Set<String> direct,GovernanceSnapshot g) {
        return army.contains("u") || direct.contains("u") ? prep : 0;
    }
    public boolean rosterFunded(Set<String> army,Set<String> seats,Set<String> retired,long fee) {
        if (!allowRoster || fee!=quotePreparation(army,seats,config)) return false;
        funded += fee;
        if (fee>0) prep=0;
        return true;
    }
    public float heat;
    public Set<UnitCapability> caps = EnumSet.allOf(UnitCapability.class);
    public StructureGriefGuard.Evidence proof = StructureGriefGuard.Evidence.VISIBLE_OBSTRUCTION;
    public String kind = "spore:howitzer";
    public String material="create:andesite_casing";
    public Set<String> tags=Set.of();
    public float strength=1;
    public int materialReads,protectionChecks;
    public String adapterKey="test";
    public BlockPos veto,unloaded;
    @Override public StructureGriefGuard.ObservedBlock observedBlock(Object level,BlockPos pos) {
        materialReads++;
        return new StructureGriefGuard.ObservedBlock(material,strength,tags::contains);
    }
    private int seq;
    public LaneDWorld() throws Exception {
        tools = ToolRegistry.loadManifest();
        adapters.register(this);
        guard = new StructureGriefGuard(this,adapters,this,() -> config);
        fire = new BombardmentManager(tools,this,guard,this,() -> config);
        legion = new LegionManager(tools,this,() -> config,fire);
        engine = new BehaviorEngine(tools,blocks,this,guard,this);
        engine.bindLegion(legion);
        for (var set : List.of(fire.handlers(),legion.handlers(),engine.handlers())) set.forEach(tools::register);
        add("u",0);
        add("v",1);
    }
    public void add(String unit, int x) {
        units.put(unit,new Soldier(unit,UnitTier.NORMAL,false,new Point(x,0,0),true,false,true,List.of()));
    }
    public void mode(String mode) {
        var json = config.toJson();
        json.addProperty("structure_grief_mode",mode);
        config = GovernanceSnapshot.fromJson(json);
    }
    public ToolOutcome call(String op,String body) { return call(op,body,null,1000); }
    public ToolOutcome call(String op,String body,String order,long expires) {
        return call(op,body,order,expires,null,null,Long.MAX_VALUE);
    }
    public ToolOutcome call(String op,String body,String order,long expires,Long start,Long end,long capB) {
        return call(op,body,order,expires,start,end,capB,Long.MAX_VALUE);
    }
    public ToolOutcome call(String op,String body,String order,long expires,Long start,Long end,long capB,long capE) {
        JsonObject args = parse(body.replace((char)39,(char)34));
        var req = new ToolRequest("session","req" + ++seq,op,order,order == null ? null : 0,start,end,
                expires,capB,capE,args);
        var c = new ToolContext(new ReignScopes("world","session","queen"),req,now,config,this,event -> true);
        var h = tools.find(op).orElseThrow();
        var q = h.quote(c,args);
        if (!q.permitted()) return ToolOutcome.rejected(q.error());
        if (q.costB()>capB) return ToolOutcome.rejected(PublicError.BUDGET_LIMIT);
        var result = h.execute(c,args,new BudgetReservation("hold" + seq,req.requestId(),q.costB(),q.costE(),expires));
        assert result.accepted() && result.chargedB() <= q.costB() && result.chargedE() <= q.costE() : result;
        ToolResult.parse(ToolResult.of(req,result,false,now,null).toJson().toString());
        return result;
    }
    public JsonObject ok(String op,String body) {
        var result = call(op,body);
        assert result.accepted() : result;
        return result.privateResult();
    }

    public void requireMainThread() {}
    public Optional<Object> level(String dimension) { return Optional.of(this); }
    public Optional<Object> entity(String unit) { return Optional.ofNullable(units.get(unit)); }
    public Optional<String> knownRef(Object entity) { return Optional.of(((Soldier)entity).root()); }
    public boolean isLoaded(Object level, BlockPos pos) { return loaded && !pos.equals(unloaded); }
    public boolean mobGriefing(Object level) { return grief; }
    public boolean isProtectedBlock(Object level, BlockPos pos, Object actor) {
        protectionChecks++;
        return claim || pos.equals(veto);
    }
    public boolean sensitive(Object level, BlockPos pos) { inspected++; return inventory && pos.x() == 1; }
    public StructureGriefGuard.Evidence evidence(Object level, BlockPos pos, Object actor) { return proof; }
    public Optional<Soldier> unit(String ref) { return Optional.ofNullable(units.get(ref)); }
    public List<String> inArea(Point point,double r) {
        return units.values().stream().filter(s -> s.pos().distance(point) <= r).map(Soldier::root).toList();
    }
    public int onlineMinds() { return 0; }
    public int towers() { return 0; }
    public boolean roster(Set<String> army,Set<String> direct,Set<String> retired) { rosterCalls++; return allowRoster; }
    public long normalPreparationTicks(String ref) { return 40; }
    public Execution issue(String ref,Command order,boolean permit) {
        issues++;
        commands.put(ref,order);
        if (permit) paths++;
        return blocked ? Execution.BLOCKED : permit || order.hold() ? Execution.APPLIED : Execution.UNKNOWN;
    }
    public void clear(String ref) { commands.remove(ref); }
    public List<String> expand(String ref) { return legion.expand(ref); }
    public Optional<BombardmentManager.Mount> inspect(String ref,FireSupport.Point at) {
        return entity(ref).map(actor -> new BombardmentManager.Mount(this,this,actor,intact,ready,armed,1));
    }
    public int advances;
    public void advance(String unit, FireSupport.Point point, BombardConfig config) { advances++; }
    public boolean heatFits(float heat) { return true; }
    public void debit(BudgetReservation t,long b,long e,float heat) { this.b += b; this.e += e; this.heat += heat; }
    public void unreserve(BudgetReservation t,long b,long e) { assert b >= 0 && e >= 0; }
    public void release(BudgetReservation t) { releases++; }
    public String adapterId() { return adapterKey; }
    public boolean isAvailable() { return true; }
    public SpeciesClassification classify(Object unit) {
        return new SpeciesClassification(kind,UnitTier.CALAMITY,caps,false,false,false,true);
    }
    public boolean isInMatriarchMentalDomain(Object queen,Object player) { return false; }
    public boolean wearsMentalProtectionHelmet(Object player) { return false; }
    public Optional<Float> readMatriarchHeat(Object queen) { return Optional.of(heat); }
    public boolean tryAddMatriarchHeat(Object queen,float h) { throw new AssertionError("quote mutated heat"); }
    public SpawnReceipt spawnControlledOrgan(Object level,OrganKind kind,BlockPos pos,SpawnParams params) {
        throw new AssertionError();
    }
    public BombardReceipt fireEmptyPoint(Object level,Object shooter,BombardAim aim,BombardConfig cfg) {
        calls++;
        assert aim.kind() == AimKind.XYZ;
        return new BombardReceipt(cfg.orderId(),knownRef(shooter).orElseThrow(),cfg.round(),launched,armed,
                launched == null ? PublicError.PENDING_REVIEW : null);
    }
    public boolean researchOnline() { return online; }
    public boolean allowSecondTrial;
    public String trialSeat(String ref) { return online ? researchSeat : null; }
    public boolean directOrTrial(String ref) { return ref.equals("u") || legion.isDirect(ref) || allowSecondTrial; }
    public boolean connected(String ref) { return connected && units.containsKey(ref); }
    public String species(String ref) { return kind; }
    public UnitTier tier(String species) { return dev.matriarchwill.spore.SporeCapabilityCatalog.classify(species).tier(); }
    public Set<UnitCapability> capabilities(String species) { return caps; }
    public JsonObject comparison(JsonObject filter) { return parse("{\"state\":\"unknown\"}"); }
    public boolean eligibleNewborn(String unit,String species) { return newborn; }
    public List<QueenToolHandler> handlers() { return List.of(); }
    public boolean authorized(String ref,SensoryChannel channel) { return connected; }
    public void stage(EventBusSink.Event event) { events.add(event); }
    public void tickEnd(long now) {}
}
