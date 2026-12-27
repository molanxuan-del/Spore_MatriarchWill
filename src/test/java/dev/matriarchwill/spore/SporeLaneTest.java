package dev.matriarchwill.spore;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.matriarchwill.api.WorldBridgePort;
import dev.matriarchwill.config.GovernanceSnapshot;
import dev.matriarchwill.core.Envelope.*;
import dev.matriarchwill.core.OrganKind;
import dev.matriarchwill.core.UnitTier;
import dev.matriarchwill.registry.ToolContext;
import dev.matriarchwill.registry.ToolRegistry;
import dev.matriarchwill.spore.SporeCoolingController.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

import static dev.matriarchwill.core.UnitCapability.*;

public final class SporeLaneTest {
    private static void catalog() throws Exception {
        Set<String> ids = SporeCapabilityCatalog.ids();
        assert ids.size() == 129 : ids.size();
        Path dump = Path.of("build-work/lane-e/Sentities.txt");
        if (Files.exists(dump)) {
            var lines = Files.readAllLines(dump).stream().filter(s -> s.contains("// String ")).toList();
            var actual = new TreeSet<String>();
            for (String line : lines.subList(lines.size()-129, lines.size()))
                actual.add("spore:" + line.substring(line.indexOf("// String ")+10));
            assert actual.equals(ids) : actual.removeAll(ids) + " " + actual;
        }
        var counts = new EnumMap<UnitTier,Integer>(UnitTier.class);
        int parts = 0, missiles = 0, explode = 0, breaks = 0, ranged = 0;
        for (String id : ids) {
            var s = SporeCapabilityCatalog.classify(id);
            var c = s.capabilities();
            counts.merge(s.tier(), 1, Integer::sum);
            assert s.directEligible() == (s.tier() != UnitTier.UNKNOWN && s.tier() != UnitTier.ORGANOID);
            assert c.contains(HAS_VIBRATION) == Set.of("spore:charger","spore:berserker").contains(id);
            assert c.contains(CAN_SEE_THROUGH) == (s.tier() == UnitTier.HYPER || s.tier() == UnitTier.CALAMITY
                    || Set.of("spore:vigil","spore:proto").contains(id));
            if (s.directEligible()) assert c.contains(HAS_UPLINK) == (s.tier() != UnitTier.NORMAL)
                    && c.contains(HAS_EYE_VIEW) == (s.tier() != UnitTier.NORMAL);
            if (s.multipart()) parts++;
            if (s.projectile()) missiles++;
            if (c.contains(CAN_EXPLODE)) explode++;
            if (c.contains(CAN_BREAK_BLOCK)) breaks++;
            if (c.contains(HAS_EXPLOSIVE_RANGED)) ranged++;
        }
        for (var k : OrganKind.values()) assert SporeCapabilityCatalog.classify(k.id()).organoid();
        assert SporeCapabilityCatalog.classify("spore:vigil").capabilities().contains(HAS_EYE_VIEW);
        assert SporeCapabilityCatalog.classify("spore:inf_contruct").directEligible();
        assert !SporeCapabilityCatalog.classify("spore:inf_construct").directEligible();
        assert parts == 9 && missiles == 28 && explode == 2 && breaks == 6 && ranged == 2;
        var mine = SporeCapabilityCatalog.classify("spore:sinker");
        assert mine.organoid() && mine.tier()==UnitTier.ORGANOID && mine.capabilities().contains(CAN_EXPLODE)
                && !mine.directEligible() && !mine.capabilities().contains(CAN_MOVE);
        assert SporeCapabilityCatalog.classify("spore:spitter").capabilities().contains(HAS_RANGED);
        assert !SporeCapabilityCatalog.classify("spore:sieger").capabilities().contains(HAS_EXPLOSIVE_RANGED);
        assert !SporeCapabilityCatalog.classify("spore:bloater").capabilities().contains(CAN_EXPLODE);
        assert counts.get(UnitTier.CALAMITY) == 9 && counts.get(UnitTier.EVOLVED) == 32 && counts.get(UnitTier.NORMAL) == 11;
        System.out.println("Catalog 129 OK " + counts);
    }

    private static final class Queen implements Body {
        float heat = 20;
        int groups = 4, minds = 2, calls, opens;
        boolean active = true, forced;
        public Optional<Sample> sample() {
            return active ? Optional.of(new Sample(heat, forced || heat >= 25, groups, minds)) : Optional.empty();
        }
        public boolean force(boolean enabled) { forced = enabled; return true; }
        public boolean remove(float value) { calls++; heat -= value; return true; }
        public void opened(long tick) { opens++; }
    }
    private static void cooling() {
        Queen q = new Queen();
        var c = new SporeCoolingController(q);
        var cfg = Settings.from(GovernanceSnapshot.defaults());
        assert cfg.equals(new Settings(1.5f,10,80));
        assert c.action("status",0,cfg).orElseThrow().cooling().chest() == 0;
        assert c.action("open",0,cfg).orElseThrow().sample().heatOpening();
        c.action("open",0,cfg);
        assert q.opens == 1;
        for (int i = 1; i <= 19; i++) assert c.tick(i,cfg);
        assert q.calls == 0 && !c.tick(19,cfg);
        assert c.tick(20,cfg) && q.heat == 7 && q.calls == 1;
        assert c.action("close",20,cfg).orElseThrow().closeReadyTick() == 100L;
        q.groups = 2;
        assert c.action("status",20,cfg).orElseThrow().cooling().chest() == 5;
        for (int i = 21; i <= 99; i++) {
            c.tick(i,cfg);
            assert q.forced && c.state() == State.CLOSING;
            assert c.action("close",i,cfg).orElseThrow().closeReadyTick() == 100L;
        }
        assert q.heat == 0;
        c.pause();
        assert !c.tick(100,cfg) && q.forced && c.save().remaining()==1;
        assert c.action("close",100,cfg).isEmpty();
        assert c.resumeBody(q) && c.save().remaining()==1 && q.forced;
        q.active = false;
        assert !c.tick(100,cfg) && q.forced;
        q.active = true;
        q.heat = 28;
        assert c.tick(101,cfg) && !q.forced && c.state() == State.CLOSED && q.heat == 20;
        q.heat = 25;
        assert c.action("status",101,cfg).orElseThrow().cooling().total() == 10;
        q.heat = 51;
        assert c.action("status",101,cfg).orElseThrow().cooling().nativeRate() == 4;
        q.groups = 0;
        assert c.action("open",102,cfg).orElseThrow().cooling().total() == 3;
        c.action("close",103,cfg);
        c.action("open",104,cfg);
        assert c.state() == State.OPEN;
        c.close();
        assert !q.forced;
        c.action("open",105,cfg);
        c.action("close",105,cfg);
        c.pause();
        var next = new Queen();
        assert c.resumeBody(next) && next.forced;
        for (int i=0;i<79;i++) assert c.tick(500+i,cfg) && next.forced;
        assert c.tick(579,cfg) && !next.forced;
        c.closeOnReignEnd();
        assert c.state()==State.CLOSED && c.save().remaining()==0;
        System.out.println("Cooling 20 active ticks, passive 25, native >50, damaged tendrils, 80 active ticks OK");
    }

    private static final class World implements WorldBridgePort {
        public void requireMainThread() {}
        public Optional<Object> level(String dim) { throw new AssertionError(); }
        public Optional<Object> entity(String ref) { throw new AssertionError(); }
        public Optional<String> knownRef(Object e) { throw new AssertionError(); }
        public boolean isLoaded(Object l, BlockPos p) { throw new AssertionError(); }
        public boolean mobGriefing(Object l) { throw new AssertionError(); }
    }
    private static void tool() throws Exception {
        var registry = ToolRegistry.loadManifest();
        var q = new Queen();
        var handler = new VentHeatToolHandler(registry, new SporeCoolingController(q));
        registry.register(handler);
        assert registry.find("vent_heat").orElseThrow() == handler;
        var args = new JsonObject();
        args.addProperty("action","open");
        args.addProperty("reason","cooling");
        var request = new ToolRequest("s1","r1",handler.op(),null,null,null,null,200,0,0,args);
        var ctx = new ToolContext(new ReignScopes("world","s1","q1"),request,1,GovernanceSnapshot.defaults(),new World(),e -> false);
        var ticket = new BudgetReservation("t1","r1",0,0,200);
        var quote = handler.quote(ctx,args);
        assert quote.costB() == 0 && quote.costE() == 0 && quote.heatDelta() == 0 && !q.forced;
        var result = handler.execute(ctx,args,ticket);
        assert result.accepted() && result.chargedE() == 0 && result.chargedB() == 0 && q.forced;
        var data = result.privateResult();
        assert data.get("vent_state").getAsString().equals("open") && data.get("heat_opening").getAsBoolean();
        assert data.getAsJsonObject("cooling_breakdown").get("total_per_sec").getAsFloat() == 17;
        args.addProperty("action","status");
        assert !handler.execute(ctx,args,ticket).privateResult().has("close_ready_tick");
        args.addProperty("action","close");
        var close = handler.execute(ctx,args,ticket).privateResult();
        assert close.get("close_ready_tick").getAsJsonPrimitive().isString() && close.get("close_ready_tick").getAsString().equals("81");
        args.addProperty("action","other");
        try { handler.quote(ctx,args); throw new AssertionError(); } catch (IllegalArgumentException expected) { }
        q.active = false;
        args.addProperty("action","open");
        args.addProperty("reason","cooling");
        assert !handler.execute(ctx,args,ticket).accepted();
        System.out.println("vent_heat free, pure quote, invalid action, disabled/unloaded, state JSON OK. Shared spec verified");
    }

    private static void mineMarks() {
        String reign="world/queen";
        var wild=new SporeCoreAdapter.MineMark(false,true,false,"","");
        var invalid=new SporeCoreAdapter.MineMark(true,false,false,reign,"");
        var pending=new SporeCoreAdapter.MineMark(true,true,false,reign,"one");
        var active=new SporeCoreAdapter.MineMark(true,false,true,reign,"one");
        assert wild.ready() && !wild.authorized(reign) && !invalid.ready() && !pending.ready();
        assert !pending.canConfirm(reign,"one",false) && !pending.canConfirm(reign,"two",true);
        assert !pending.canConfirm("world/next","one",true) && pending.canConfirm(reign,"one",true);
        assert active.authorized(reign) && !active.authorized("world/next") && !active.authorized(null);
        assert !active.canConfirm(reign,"one",true);
        assert !new SporeCoreAdapter.MineMark(true,true,true,reign,"one").ready();
        System.out.println("PASS wild, pending, ambiguous, wrong order, paid, revoked and new reign mine states");
    }
    public static void main(String[] args) throws Exception { catalog(); cooling(); tool(); mineMarks(); }
}
