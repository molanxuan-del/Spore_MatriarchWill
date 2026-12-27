package dev.matriarchwill.perception;

import com.google.gson.*;
import dev.matriarchwill.api.EventBusSink.Event;
import dev.matriarchwill.api.WorldBridgePort;
import dev.matriarchwill.config.GovernanceSnapshot;
import dev.matriarchwill.core.*;
import dev.matriarchwill.core.Envelope.*;
import dev.matriarchwill.registry.*;
import java.lang.reflect.Proxy;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import static dev.matriarchwill.core.UnitCapability.*;
import static dev.matriarchwill.core.SensoryChannel.*;
import static dev.matriarchwill.core.UnitTier.*;
import static dev.matriarchwill.core.Protocol.*;
import static dev.matriarchwill.core.Protocol.PublicError.*;
import static dev.matriarchwill.config.GovernanceSnapshot.toFixed;

public final class PerceptionTest {
    public static final ReignScopes SCOPE = new ReignScopes("world", "session", "queen");
    public static final WorldBridgePort WORLD = new WorldBridgePort() {
        @Override public void requireMainThread() {}
        @Override public Optional<Object> level(String dim) { return Optional.empty(); }
        @Override public Optional<Object> entity(String ref) { return Optional.of(ref); }
        @Override public Optional<String> knownRef(Object entity) { return Optional.of(entity.toString()); }
        @Override public boolean isLoaded(Object level, BlockPos pos) { return true; }
        @Override public boolean mobGriefing(Object level) { return true; }
    };

    private static GovernanceSnapshot config = GovernanceSnapshot.defaults();
    private static ToolRegistry tools;
    private static PerceptionEngine engine;
    private static final List<Event> sent = new ArrayList<>();
    private static boolean helmet, outside, blocked, spectator;
    private static int bags;
    private static final int NOW = 40;

    public static ToolContext ctx(ReignScopes scope, String op, JsonObject data, long now, GovernanceSnapshot gov) {
        var request = new ToolRequest(scope.sessionEpoch(), "req", op, null, null, null, null, now + 20,
                0, toFixed(100), data);
        return new ToolContext(scope, request, now, gov, WORLD, event -> true);
    }

    public static ToolOutcome run(ToolRegistry registry, ToolContext context) {
        var req = context.request();
        var handler = registry.find(req.op()).orElseThrow();
        ToolQuote quote = handler.quote(context, req.args());
        var result = handler.execute(context, req.args(),
                new BudgetReservation("r", req.requestId(), 0, quote.costE(), req.expiresTick()));
        assert quote.permitted() || result.error() == quote.error();
        assert result.chargedE() <= quote.costE() && result.chargedB() == 0 && result.publicResult().size() == 0;
        return result;
    }

    private static ToolOutcome call(String op, String args) {
        return run(tools, ctx(SCOPE, op, JsonParser.parseString(args).getAsJsonObject(), NOW, config));
    }

    private static PerceptionEngine.Unit unit(String ref, UnitTier tier, String name, String region, boolean linked,
                                              boolean observed, boolean direct, UnitCapability... capabilities) {
        var type = new SpeciesClassification("spore:" + name, tier, Set.of(capabilities), false, false,
                tier == ORGANOID, true);
        return new PerceptionEngine.Unit(ref, 1, type, region, direct, false, null, null,
                linked, observed, false, 1.25, 62.5, -9.75, 15, 20);
    }

    private static void wounds() throws InterruptedException {
        var tracker = new NetHurtTracker();
        Object unit = new Object(), source = new Object();
        List<NetHurtTracker.Reading> readings = new ArrayList<>();
        // Only the actual writes survive armor, absorption, DefenseBypass and the 30 point queen limit.
        for (float[] pair : new float[][]{{20, 16}, {16, 16}, {16, 3}, {98, 68}, {3, 0}}) {
            tracker.beginOuter(unit, source);
            tracker.begin(unit, source);
            tracker.observe(unit, source, pair[0], 100, () -> false, readings::add);
            tracker.beforeWrite(unit, pair[0], 100);
            tracker.afterWrite(unit, pair[1]);
            tracker.end(unit, source);
            if (pair[1] == 0) {
                tracker.beforeWrite(unit, 0, 100);
                tracker.afterWrite(unit, 1);
            }
            tracker.endOuter(unit, source);
        }
        assert readings.stream().map(NetHurtTracker.Reading::netHpLoss).toList().equals(List.of(4f,0f,13f,30f,2f));
        tracker.begin(unit, source);
        tracker.observe(unit, source, 10, 20, () -> false, readings::add);
        tracker.beforeWrite(unit, 10, 20);
        tracker.afterWrite(unit, 15); // heal, not another hit
        tracker.begin(unit, source);
        tracker.observe(unit, source, 15, 20, () -> false, readings::add);
        tracker.beforeWrite(unit, 15, 20);
        tracker.afterWrite(unit, 11);
        tracker.end(unit, source);
        tracker.beforeWrite(unit, 11, 20);
        tracker.afterWrite(unit, 10);
        AtomicBoolean separate = new AtomicBoolean();
        Thread other = new Thread(() -> separate.set(!tracker.active()));
        other.start();
        other.join();
        assert separate.get();
        tracker.end(unit, source);
        assert readings.size() == 7 && readings.get(5).netHpLoss() == 4 && readings.get(6).netHpLoss() == 0;
        assert readings.get(6).hpAtEvent() == 10 && !tracker.active();
        tracker.begin(unit, source);
        tracker.observe(unit, source, 10, 20, () -> false, readings::add);
        tracker.end(unit, source);
        tracker.observe(unit, source, 9, 20, () -> false, readings::add);
        assert readings.get(7).netHpLoss() == null && readings.get(8).netHpLoss() == null;
        tracker.begin(unit, source);
        tracker.observe(unit, source, 10, 20, () -> true, readings::add);
        tracker.end(unit, source);
        assert readings.size() == 9;
        tracker.begin(unit, source);
        tracker.observe(unit, source, 20, 20, () -> false, readings::add);
        tracker.beforeWrite(unit, 20, 20);
        tracker.begin(unit, source);
        tracker.observe(unit, source, 17, 20, () -> false, readings::add);
        tracker.beforeWrite(unit, 17, 20);
        tracker.afterWrite(unit, 13);
        tracker.end(unit, source);
        tracker.afterWrite(unit, 13);
        tracker.end(unit, source);
        assert readings.get(9).netHpLoss() == 4 && readings.get(10).netHpLoss() == 3;
        tracker.begin(unit, source);
        tracker.observe(unit, source, 7, 20, () -> false, readings::add);
        tracker.beforeWrite(unit, 7, 20);
        tracker.tickEnd();
        assert !tracker.active() && readings.get(11).netHpLoss() == null && readings.get(11).hpAtEvent() == 7;
        tracker.begin(unit, source);
        tracker.observe(unit, source, 20, 20, () -> false, readings::add);
        tracker.observe(unit, source, 20, 20, () -> false, readings::add);
        for (float[] pair : new float[][]{{20,15},{15,12},{12,14}}) {
            tracker.beforeWrite(unit, pair[0], 20);
            tracker.afterWrite(unit, pair[1]);
        }
        assert readings.size() == 12;
        tracker.end(unit, source);
        assert readings.size() == 13 && readings.get(12).netHpLoss() == 6;
        tracker.beginOuter(unit,source);
        tracker.observe(unit, source, 3, 20, () -> false, readings::add);
        tracker.beforeWrite(unit,3,20);
        tracker.afterWrite(unit,0);
        tracker.endOuter(unit,source,1); // unhooked last write
        assert readings.size()==14 && readings.get(13).netHpLoss()==null;
        tracker.begin(unit,source);
        tracker.observe(unit,source,20,20,()->false,readings::add);
        tracker.beforeWrite(unit,20,20);
        tracker.beforeWrite(unit,15,20);
        tracker.afterWrite(unit,12);
        tracker.afterWrite(unit,14);
        tracker.end(unit,source);
        assert readings.size()==15 && readings.get(14).netHpLoss()==6;
        System.out.println("PASS R10 final loss 6, totem 2, nested isolation, missing RETURN and count");
    }

    private static void matrix() {
        var normal = unit("n", NORMAL, "inf_human", "r", true, false, true, HAS_UPLINK, HAS_EYE_VIEW);
        var high = unit("h", HYPER, "berserker", "r", true, false, true, CAN_SEE_THROUGH, HAS_UPLINK,
                HAS_EYE_VIEW, HAS_VIBRATION);
        var vigil = unit("v", ORGANOID, "vigil", "r", false, false, true, CAN_SEE_THROUGH);
        var worker = unit("w", SPECIAL, "worker", "r", true, false, false, HAS_UPLINK, HAS_EYE_VIEW);
        var charger = unit("c", EVOLVED, "charger", "r", true, true, false, HAS_VIBRATION, HAS_UPLINK);
        var gun = unit("g", CALAMITY, "howitzer", "r", true, false, false, HAS_EXPLOSIVE_RANGED, HAS_UPLINK,
                CAN_BREAK_BLOCK, CAN_SEE_THROUGH);
        var all = new ArrayList<>(List.of(normal, high, vigil, worker, charger, gun));
        for (boolean part : new boolean[]{true, false}) {
            var type = new SpeciesClassification("spore:fragment", CALAMITY, Set.of(), part, !part, false, false);
            all.add(new PerceptionEngine.Unit(part ? "part" : "shot", 0, type, null, false, false, null, null,
                    true, true, false, 0, 0, 0, 1, 1));
        }
        engine.refresh(all, NOW - 1, false);
        assert !engine.authorized("n", SELF_DAMAGE_EVENT) && !engine.authorized("n", EYE_VIEW);
        assert !engine.authorized("n", SELF_POS) && !engine.authorized("part", SELF_POS);
        assert engine.ally("n").orElseThrow().hp()==0 && engine.ally("n").orElseThrow().x()==0;
        assert call("observe_unit","{unit_ref:'n'}").error() == NOT_AVAILABLE;
        var q = call("query_units", "{unit_refs:['n','h']}");
        assert q.chargedE() == 0 && q.privateResult().getAsJsonArray("units").get(0).getAsJsonObject().size() == 2;
        assert call("get_units", "{}").privateResult().getAsJsonObject("summary").get("total").getAsInt() == 5;
        all.set(0, unit("n", NORMAL, "inf_human", "r", false, true, true));
        all.add(unit("n", NORMAL, "inf_human", "other", false, true, true));
        engine.refresh(all, NOW, true);
        assert engine.authorized("n", SELF_POS) && !engine.authorized("n", NET_HP_LOSS);
        var page = call("get_units", "{limit:1}");
        assert page.chargedE() == 0;
        var summary = page.privateResult().getAsJsonObject("summary");
        assert integer(summary, "total") == 6 && flag(summary, "lower_bound") && page.privateResult().has("next_cursor");
        String cursor = string(page.privateResult(),"next_cursor");
        assert cursor.matches("[0-9]+:1") && flag(summary,"partial");
        assert page.privateResult().getAsJsonArray("units").get(0).getAsJsonObject().getAsJsonArray("region_refs").size()==2;
        assert call("get_units","{cursor:'" + cursor + "',limit:1}").accepted();
        engine.refresh(all, NOW, true);
        assert call("get_units","{cursor:'" + cursor + "',limit:1}").accepted();
        assert call("get_units","{cursor:'" + cursor + "',tier:'normal'}").error()==INVALID_REQUEST;
        assert integer(call("get_units", "{region_ref:'other',tier:'normal'}").privateResult()
                .getAsJsonObject("summary"), "matched") == 1;
        q = call("query_units", "{unit_refs:['n','w','v','g']}");
        assert q.chargedE() == toFixed(1) && q.privateResult().toString().contains("-9.75");
        assert call("query_units", "{unit_refs:[]}").error() == INVALID_REQUEST;
        assert call("query_units", "{unit_refs:['n','n']}").error() == INVALID_REQUEST;
        assert flag(call("observe_unit", "{unit_ref:'v'}").privateResult(), "is_vigil_exempt");
        assert engine.authorized("v", SEE_THROUGH) && engine.authorized("v", EYE_VIEW);
        assert engine.authorized("w", EYE_VIEW) && !engine.authorized("w", SEE_THROUGH);
        assert engine.authorized("h", VIBRATION) && engine.authorized("c", VIBRATION);
        assert !engine.authorized("g", VIBRATION) && engine.authorized("g", SEE_THROUGH);
        var modified = config.toJson();
        modified.addProperty("cost_query_nondirect_batch_e", 3);
        config = GovernanceSnapshot.fromJson(modified);
        assert call("query_units", "{unit_refs:['g','w']}").chargedE() == toFixed(3);
        config = GovernanceSnapshot.defaults();
        all.set(4, unit("c", EVOLVED, "charger", "r", false, false, false, HAS_UPLINK));
        engine.refresh(all, NOW + 1, false);
        assert !engine.authorized("c", SELF_POS);
        assert run(tools, ctx(SCOPE, "query_units", JsonParser.parseString("{unit_refs:['c']}").getAsJsonObject(),
                NOW + 1, config)).privateResult().toString().contains("stale");
        all.set(4, charger);
        all.remove(all.size()-1);
        all.set(0,normal);
        engine.refresh(all, NOW, false);
        assert call("query_units","{unit_refs:['n']}").privateResult().toString().contains("unknown");
        assert !call("query_units","{unit_refs:['n']}").privateResult().toString().contains("hp");
        assert !engine.mayReplay(ctx(SCOPE,"get_units",new JsonObject(),NOW,config),page.privateResult());
        var seats = new HashSet<>(List.of("offline","g"));
        engine.directSeats(seats::contains);
        assert call("query_units","{unit_refs:['offline','x']}").chargedE()==0;
        assert call("query_units","{unit_refs:['x']}").chargedE()==0;
        assert call("query_units","{unit_refs:['g']}").chargedE()==0;
        assert integer(call("get_units","{direct_only:true}").privateResult().getAsJsonObject("summary"),"matched")==1;
        var mixed = new JsonArray();
        mixed.add("g");
        mixed.add("w");
        for (int i=2; i<20; i++) mixed.add("missing"+i);
        assert call("query_units","{unit_refs:"+mixed+"}").chargedE()==toFixed(1);
        seats.clear();
        assert call("query_units","{unit_refs:['g','offline']}").chargedE()==toFixed(1);
        assert integer(call("get_units","{direct_only:true}").privateResult().getAsJsonObject("summary"),"matched")==0;
        System.out.println("PASS R01 R05 R53 normal LOS withdrawal, same-tick seats, unknown rows, multiregion cursor");
    }

    private static void intel() {
        JsonObject raw = JsonParser.parseString("{hp_at_event:15,hp_max:20,net_hp_loss:5,damage_kind:'fall',"
                + "attacker_uuid:'secret',x:999,hash:'secret',inventory:[1]}").getAsJsonObject();
        engine.stage(new Event("no", "damage", "n", "r", NOW, raw));
        engine.record("h", "damage", NOW, raw, () -> false);
        engine.stage(new Event("hit", "damage", "h", "r", NOW-7, raw));
        engine.stage(new Event("hit", "damage", "h", "r", NOW-7, raw));
        VibrationRelay.receive(engine, "c", 20, NOW);
        VibrationRelay.receive(engine, "c", 21, NOW);
        VibrationRelay.receive(engine, "g", 10, NOW);
        assert sent.isEmpty();
        engine.tickEnd(NOW);
        assert sent.size() == 2 && sent.get(1).payload().size() == 0;
        var first = call("read_intel", "{mode:'events'}");
        assert first.chargedE() == toFixed(1);
        var delayed = engine.catalog().stream().filter(row -> row.ref().equals("hit")).findFirst().orElseThrow();
        assert delayed.seen()==NOW-7 && delayed.receivedTick()==NOW && delayed.expiresTick()==NOW+1200;
        String data = first.privateResult().toString();
        assert data.contains("before_write") && data.contains("net_hp_loss") && !data.contains("secret")
                && !data.contains("999") && !data.contains("inventory");
        assert call("read_intel", "{mode:'events',event_ids:['hit']}").chargedE() == 0;
        var eventArgs = JsonParser.parseString("{mode:'events',event_ids:['hit']}").getAsJsonObject();
        for (long age : new long[]{-1,0,1199,1200,1201}) {
            var c = ctx(SCOPE,"read_intel",eventArgs,NOW+age,config);
            boolean live = age>=0 && age<1200;
            var eventRead = run(tools,c);
            assert eventRead.accepted()==live && eventRead.chargedE()==0;
            assert engine.mayReplay(c,first.privateResult())==live;
            assert engine.catalog(NOW+age).isEmpty()!=live;
            var region = run(tools,ctx(SCOPE,"read_intel",JsonParser.parseString("{mode:'region',region_ref:'r'}")
                    .getAsJsonObject(),NOW+age,config));
            assert region.privateResult().getAsJsonArray("events").isEmpty()!=live;
        }
        String domain = "{mode:'mental_domain',target_ref:'player'}";
        JsonObject request = JsonParser.parseString(domain).getAsJsonObject();
        ToolContext context = ctx(SCOPE, "read_intel", request, NOW, config);
        var reader = tools.find("read_intel").orElseThrow();
        assert reader.quote(context, request).costE() == toFixed(1) && bags == 0; // identity only until END
        helmet = true;
        assert reader.execute(context, request, new BudgetReservation("r", "req", 0, toFixed(1), NOW+1))
                .error() == NOT_AVAILABLE && bags == 0;
        helmet = false;
        var mental = call("read_intel", domain);
        assert mental.chargedE() == toFixed(1) && mental.privateResult().toString().contains("minecraft:apple");
        assert mental.privateResult().getAsJsonArray("inventory").get(0).getAsJsonObject().size() == 2;
        assert call("read_intel", domain).chargedE() == 0;
        var discovery = ctx(SCOPE,"read_intel",JsonParser.parseString("{mode:'mental_domain'}").getAsJsonObject(),NOW+1,config);
        var directory = run(tools,discovery);
        assert directory.chargedE()==toFixed(1) && directory.privateResult().getAsJsonArray("targets").size()==1;
        assert run(tools,discovery).chargedE()==0;
        assert engine.mayReplay(discovery,directory.privateResult());
        int before = bags;
        spectator = true;
        assert call("read_intel",domain).error()==NOT_AVAILABLE;
        assert !engine.mayReplay(context,mental.privateResult()) && !engine.mayReplay(discovery,directory.privateResult());
        assert run(tools,discovery).privateResult().getAsJsonArray("targets").isEmpty();
        spectator = false;
        helmet = true;
        assert call("read_intel", domain).error() == NOT_AVAILABLE;
        helmet = false;
        outside = true;
        assert call("read_intel", domain).error() == NOT_AVAILABLE;
        assert bags == before;
        assert !engine.mayReplay(discovery,directory.privateResult());
        outside = false;
        System.out.println("PASS R03 R04 directory, spectator, helmet, expiry [0,1200), replay and free reread");
        String sight = "{mode:'see_through',target_ref:'player',observer_ref:'h'}";
        assert call("read_intel", sight).error() == NOT_AVAILABLE;
        engine.sight.sample("h","player", NOW - 1, true);
        engine.sight.sample("h","player", NOW, true);
        var look = call("read_intel", sight);
        assert look.chargedE() == toFixed(4) && look.privateResult().getAsJsonArray("armor").size() == 4;
        assert !look.privateResult().has("inventory") && !look.privateResult().has("pos") && bags == before;
        blocked = true;
        assert call("read_intel", sight).error() == NOT_AVAILABLE;
        blocked = false;
        engine.sight.interrupt("h");
        assert call("read_intel", sight).error() == NOT_AVAILABLE;
    }

    private static void contacts() {
        var tracker = new ContactFeedbackTracker(engine);
        var pos = new WorldBridgePort.BlockPos(1,2,3);
        Object shot = new Object();
        var outcomes = new ArrayList<ContactOutcome>();
        tracker.onImpact((proof,block,result,tick) -> outcomes.add(result));
        assert tracker.beginBreak(new Object(),false,"g",pos,"up",null,false,NOW,()->true)
                == ContactFeedbackTracker.State.NOT_ATTEMPTED;
        tracker.attemptedBreak("g",pos,"up",Float.NaN,false,ContactOutcome.RESISTED,NOW);
        for (int i = 0; i < 2; i++) {
            tracker.projectile(shot, "g", "spore:bomb", pos, "up", 1.5f, NOW, () -> true, () -> ContactOutcome.BROKEN);
            Object event = new Object();
            assert tracker.beginBreak(event,true,"g",pos,"up",HardnessTier.MEDIUM,false,NOW,()->true)
                    == ContactFeedbackTracker.State.CONTACTED;
            assert tracker.confirmWrite(event,pos,NOW,ContactOutcome.RESISTED);
        }
        assert !tracker.confirmWrite(new Object(),pos,NOW,ContactOutcome.BROKEN);
        assert !tracker.confirmWrite(shot,pos,NOW+1,ContactOutcome.BROKEN);
        assert !tracker.confirmWrite(shot,new WorldBridgePort.BlockPos(0,0,0),NOW,ContactOutcome.BROKEN);
        assert tracker.confirmWrite(shot,pos,NOW,ContactOutcome.BROKEN);
        assert !tracker.confirmWrite(shot,pos,NOW,ContactOutcome.RESISTED);
        tracker.projectile(new Object(), "g", "spore:bomb", pos, "up", 1.5f, NOW, () -> false, () -> ContactOutcome.BROKEN);
        tracker.attemptedBreak("g", pos, "up", 9, false, ContactOutcome.PROTECTED, NOW);
        Object protection = new Object();
        tracker.beginBreak(protection,true,"g",pos,"up",HardnessTier.UNBREAKABLE,false,NOW,()->true);
        tracker.confirmedBreak("g",pos,"up",HardnessTier.UNBREAKABLE,false,ContactOutcome.BROKEN,NOW);
        tracker.withWriteEvidence(protection, () ->
                tracker.confirmedBreak("g",pos,"up",HardnessTier.UNBREAKABLE,false,ContactOutcome.PROTECTED,NOW));
        assert !tracker.confirmWrite(protection,pos,NOW,ContactOutcome.BROKEN);
        Object cancelled = new Object();
        var valid = new AtomicBoolean(true);
        tracker.projectile(cancelled,"g","spore:bomb",pos,"up",1.5f,NOW,valid::get);
        assert tracker.confirmWrite(cancelled,pos,NOW,ContactOutcome.RESISTED);
        valid.set(false);
        tracker.tickEnd();
        engine.tickEnd(NOW);
        var result = call("read_intel", "{mode:'block_contacts'}");
        assert result.chargedE() == toFixed(1);
        var rows = result.privateResult().getAsJsonArray("block_contacts");
        assert rows.size() == 4 && outcomes.equals(List.of(ContactOutcome.BROKEN));
        assert !tracker.confirmWrite(shot,pos,NOW,ContactOutcome.BROKEN);
        assert sent.get(3).payload().equals(sent.get(4).payload());
        var contact = sent.get(2).payload();
        assert string(contact,"attacker_species").equals("spore:howitzer")
                && string(contact,"coarse_hardness").equals("medium") && !contact.has("strength");
        assert rows.toString().contains("protected") && rows.toString().contains("unbreakable")
                && rows.toString().contains("projectile_type") && !rows.toString().contains("plugin");
        assert call("read_intel", "{mode:'block_contacts'}").chargedE() == 0;
        for (int i = 0; i < 130; i++) VibrationRelay.receive(engine, "c", 1, NOW);
        engine.tickEnd(NOW);
        var limited = call("read_intel","{mode:'events'}").privateResult();
        assert flag(limited,"gap") && limited.getAsJsonArray("events").size() == 20;
        engine.stage(new Event("late","damage","h","r",NOW,sent.get(0).payload()));
        var broken = new AtomicBoolean();
        tracker.projectile(new Object(),"g","spore:bomb",pos,"up",1.5f,NOW,()->true,
                () -> broken.get() ? ContactOutcome.BROKEN : ContactOutcome.RESISTED);
        broken.set(true);
        engine.refresh(List.of(), NOW, false);
        int count = sent.size();
        engine.tickEnd(NOW);
        assert !engine.confirmedContact(sent.get(count));
        assert sent.size() == count+1 && string(sent.get(count).payload(),"outcome").equals("unknown");
        var bomb = unit("bomb",CALAMITY,"griefer","r",true,false,false,CAN_EXPLODE);
        engine.refresh(List.of(bomb),NOW,false);
        Object blast = new Object();
        tracker.beginBreak(blast,true,"bomb",pos,"up",HardnessTier.HARD,true,NOW,()->true);
        engine.refresh(List.of(),NOW,false);
        assert tracker.confirmWrite(blast,pos,NOW,ContactOutcome.BROKEN);
        tracker.tickEnd();
        engine.tickEnd(NOW);
        assert string(sent.get(count+1).payload(),"outcome").equals("broken");
        System.out.println("PASS B04 no attempt, real write, cancellation, unrelated change, unknown, source lost");
        assert call("read_intel", "{mode:'events',event_ids:['late']}").error() == NOT_AVAILABLE;
    }

    private static void discovery() {
        var unit = unit("gun",CALAMITY,"howitzer","r",true,false,false,HAS_UPLINK,HAS_EYE_VIEW);
        engine.refresh(List.of(unit),NOW,false);
        assert !call("observe_unit","{unit_ref:'gun'}").privateResult().has("species");
        engine.blindSpeciesDiscovery(true);
        engine.refresh(List.of(unit),NOW,false);
        for (String op : List.of("observe_unit","get_units","query_units")) {
            var result = call(op, op.equals("get_units") ? "{}" : op.equals("query_units")
                    ? "{unit_refs:['gun']}" : "{unit_ref:'gun'}").privateResult().toString();
            assert result.contains("unknown_sample_01") && !result.contains("howitzer")
                    && !result.contains("has_eye_view") && !result.contains("sensors");
        }
        assert integer(call("get_units","{species:'spore:howitzer'}").privateResult().getAsJsonObject("summary"),"matched")==0;
        assert integer(call("get_units","{species:'matriarchwill:unknown_sample_01'}").privateResult()
                .getAsJsonObject("summary"),"matched")==1;
        assert integer(call("get_units","{species:'unknown_sample_01'}").privateResult()
                .getAsJsonObject("summary"),"matched")==1;
        assert call("query_units","{species:'unknown_sample_01',unit_refs:['gun']}").privateResult()
                .getAsJsonArray("units").size()==1;
        var guessed = call("query_units","{species:'spore:howitzer',unit_refs:['gun']}");
        assert guessed.privateResult().getAsJsonArray("units").isEmpty() && guessed.chargedE()==0;
        assert !engine.discovered("unknown_sample_01");
        var saved = engine.snapshot();
        assert engine.recordObservedSpecies("spore:howitzer") && !engine.recordObservedSpecies("spore:howitzer");
        assert call("query_units","{unit_refs:['gun']}").privateResult().toString().contains("newly_discovered");
        var restored = call("observe_unit","{unit_ref:'gun'}").privateResult();
        assert flag(restored,"has_eye_view") && !restored.has("newly_discovered");
        Gson gson = new Gson();
        engine.restore(gson.fromJson(gson.toJson(saved),PerceptionEngine.DiscoverySnapshot.class));
        assert engine.snapshot().equals(saved);
        engine.observedEye("gun");
        assert engine.snapshot().discovered().contains("spore:howitzer");
        engine.restore(saved);
        engine.stage(new Event("uncertain","damage","gun","r",NOW,new JsonObject()));
        engine.tickEnd(NOW);
        assert engine.snapshot().discovered().isEmpty();
        var wound = JsonParser.parseString("{hp_at_event:10,hp_max:20,net_hp_loss:2}").getAsJsonObject();
        engine.stage(new Event("observed","damage","gun","r",NOW,wound));
        engine.tickEnd(NOW);
        assert engine.snapshot().discovered().contains("spore:howitzer");
        assert call("read_intel","{mode:'events',event_ids:['observed']}").privateResult().toString().contains("newly_discovered");
        assert !call("read_intel","{mode:'events',event_ids:['observed']}").privateResult().toString().contains("newly_discovered");
        engine.restore(saved);
        engine.refresh(List.of(unit("gun",CALAMITY,"howitzer","r",true,true,false,HAS_UPLINK,HAS_EYE_VIEW)),NOW,false);
        assert engine.snapshot().discovered().contains("spore:howitzer");
        engine.restore(saved);
        engine.refresh(List.of(unit("gun",CALAMITY,"howitzer","r",true,false,false,CAN_BREAK_BLOCK)),NOW,false);
        var tracker = new ContactFeedbackTracker(engine);
        Object contact = new Object();
        var at = new WorldBridgePort.BlockPos(1,2,3);
        tracker.beginBreak(contact,true,"gun",at,"up",HardnessTier.HARD,false,NOW,()->true);
        assert tracker.confirmWrite(contact,at,NOW,ContactOutcome.PROTECTED);
        tracker.tickEnd();
        engine.tickEnd(NOW);
        assert engine.snapshot().discovered().contains("spore:howitzer");
        var next = new PerceptionEngine.DiscoverySnapshot("old",Map.of(),Set.of("spore:howitzer"),Set.of());
        engine.restore(next);
        assert engine.snapshot().discovered().isEmpty();
        engine.restore(next,true);
        assert engine.snapshot().discovered().contains("spore:howitzer");
        engine.blindSpeciesDiscovery(false);
        assert !call("observe_unit","{unit_ref:'gun'}").privateResult().has("species");
        System.out.println("PASS R28 frozen impact, self-destruction, preflight suppression and blind discovery/restore");
    }

    private static void pagesAndProofs() {
        var roster = new ArrayList<PerceptionEngine.Unit>();
        for (int i=0; i<51; i++) roster.add(unit("u"+i,SPECIAL,i==50 ? "worker" : "knight","r",true,false,false));
        engine.refresh(roster,100,false);
        var initial = call("get_units","{}").privateResult();
        String cursor = string(initial,"next_cursor");
        var ids = new HashSet<String>();
        for (var row : initial.getAsJsonArray("units")) assert ids.add(id(row.getAsJsonObject(),"unit_ref"));
        assert ids.size()==50 && !ids.contains("u50");
        Collections.reverse(roster);
        for (int i=0; i<8; i++) engine.refresh(roster,100+i/2,false);
        var nextArgs = JsonParser.parseString("{cursor:'"+cursor+"'}").getAsJsonObject();
        var next = run(tools, ctx(SCOPE,"get_units",nextArgs,104,config)).privateResult();
        assert next.getAsJsonArray("units").size()==1 && !next.has("next_cursor");
        for (var row : next.getAsJsonArray("units")) assert ids.add(id(row.getAsJsonObject(),"unit_ref"));
        assert ids.size()==51 && ids.contains("u50");
        roster.set(0,unit("u50",SPECIAL,"worker","r",false,false,false));
        engine.refresh(roster,105,false);
        assert !run(tools,ctx(SCOPE,"get_units",nextArgs,105,config)).accepted();
        roster.set(0,unit("u50",SPECIAL,"worker","r",true,false,false));
        engine.refresh(roster,106,false);
        engine.blindSpeciesDiscovery(true);
        var knight = new PerceptionEngine.DiscoveryProof(SCOPE,UUID.randomUUID(),"spore:knight",true,true);
        assert engine.recordDiscoveredFromHatch("spore:knight",knight);
        assert initial.getAsJsonObject("summary").getAsJsonObject("by_species").has("spore:worker");
        assert !engine.mayReplay(ctx(SCOPE,"get_units",new JsonObject(),106,config),initial);
        assert !engine.permitsSpeciesReplay(JsonParser.parseString("{queue:[{species:'spore:worker'}]}"));
        assert !run(tools,ctx(SCOPE,"get_units",nextArgs,106,config)).accepted();
        assert !call("get_units","{}").privateResult().toString().contains("worker");
        UUID child = UUID.randomUUID();
        for (var invalid : List.of(new PerceptionEngine.DiscoveryProof(SCOPE,child,"spore:worker",false,true),
                new PerceptionEngine.DiscoveryProof(SCOPE,child,"spore:worker",true,false),
                new PerceptionEngine.DiscoveryProof(new ReignScopes("world","session","next"),child,"spore:worker",true,true),
                new PerceptionEngine.DiscoveryProof(SCOPE,child,"spore:knight",true,true)))
            assert !engine.recordDiscoveredFromHatch("spore:worker",invalid);
        assert !engine.discovered("spore:worker");
        var worker = new PerceptionEngine.DiscoveryProof(SCOPE,child,"spore:worker",true,true);
        assert engine.recordDiscoveredFromHatch("spore:worker",worker);
        assert !engine.recordDiscoveredFromHatch("spore:worker",worker);
        assert !engine.recordDiscoveredFromSuccession("spore:charger",
                new PerceptionEngine.DiscoveryProof(SCOPE,child,"spore:charger",true,true));
        assert engine.recordDiscoveredFromSuccession("spore:charger",
                new PerceptionEngine.DiscoveryProof(SCOPE,UUID.randomUUID(),"spore:charger",true,true));
        assert engine.discovered("spore:charger");
        System.out.println("PASS A05 51=50+1 across 8 refreshes, revoke invalidates. D01 D02 D03 blind replay and proofs");
    }

    private static void domainPages() throws Exception {
        List<String> directory = new ArrayList<>();
        Set<String> helmets = new HashSet<>(), excluded = new HashSet<>(), away = new HashSet<>();
        var adapter = (ModAdapter) Proxy.newProxyInstance(ModAdapter.class.getClassLoader(),
                new Class<?>[]{ModAdapter.class}, (proxy, method, values) -> switch (method.getName()) {
                    case "isAvailable" -> true;
                    case "wearsMentalProtectionHelmet" -> helmets.contains(values[0]);
                    case "isInMatriarchMentalDomain" -> !away.contains(values[1]);
                    default -> throw new AssertionError(method);
                });
        int[] quantity = {1}, x = {1};
        var scanner = new MentalDomainScanner(adapter,"queen",p -> new MentalDomainScanner.Sample(x[0],0,0,
                Collections.nCopies(quantity[0],new MentalDomainScanner.Item("minecraft:apple",x[0]))));
        scanner.players(() -> directory,p -> directory.contains(p) && !excluded.contains(p));
        var registry = ToolRegistry.loadManifest();
        var service = new PerceptionEngine(SCOPE,registry,()->config,e->true,scanner,null,()->false);
        service.handlers().forEach(registry::register);
        var handler = registry.find("read_intel").orElseThrow();
        long tick = 200;
        for (int count : new int[]{0,1,20,21,23}) {
            while (directory.size()<count) directory.add("p"+(10+directory.size()));
            if (count==23) helmets.add("p32");
            int allowed = count - helmets.size();
            for (int cap : new int[]{20,3}) for (int limit : new int[]{1,20}) {
                var json = config.toJson();
                json.addProperty("batch_max_items",cap);
                var g = GovernanceSnapshot.fromJson(json);
                assert g.batchMaxItems()==cap;
                var args = JsonParser.parseString("{mode:'mental_domain',limit:"+limit+"}").getAsJsonObject();
                var context = ctx(SCOPE,"read_intel",args,++tick,g);
                var page = run(registry,context);
                var data = page.privateResult();
                int n = Math.min(allowed,Math.min(cap,limit));
                assert page.accepted() && data.getAsJsonArray("targets").size()==n;
                assert page.chargedE()==(n>0 ? toFixed(1) : 0) && run(registry,context).chargedE()==0;
                for (int i=0; i<count; i++) assert service.seen(tick,"mental_domain/p"+(10+i))==(i<n);
                if (allowed>n) {
                    assert flag(data,"truncated") && integer(data,"remaining")==allowed-n;
                    args.addProperty("cursor",string(data,"next_cursor"));
                    var next = run(registry,ctx(SCOPE,"read_intel",args,tick,g));
                    assert next.chargedE()==toFixed(1);
                    assert id(next.privateResult().getAsJsonArray("targets").get(0).getAsJsonObject(),"target_ref")
                            .equals("p"+(10+n));
                }
            }
        }
        var batch = JsonParser.parseString("{mode:'mental_domain',limit:2}").getAsJsonObject();
        quantity[0]=1000;
        var large = ctx(SCOPE,"read_intel",batch,++tick,config);
        var limited = run(registry,large);
        assert flag(limited.privateResult(),"truncated") && limited.privateResult().getAsJsonArray("targets").size()==1;
        ToolResult.parse(ToolResult.of(large.request(),limited,false,tick,null).toJson().toString());
        assert !service.seen(tick,"mental_domain/p11");
        var single = JsonParser.parseString("{mode:'mental_domain',target_ref:'p10',limit:1}").getAsJsonObject();
        quantity[0]=2000;
        var tooBig = run(registry,ctx(SCOPE,"read_intel",single,++tick,config));
        assert !tooBig.accepted() && tooBig.error()==NOT_AVAILABLE && tooBig.chargedE()==0
                && tooBig.privateResult().size()==0 && !service.seen(tick,"mental_domain/p10");
        quantity[0]=1;
        var read = ctx(SCOPE,"read_intel",batch,++tick,config);
        assert PerceptionEngine.requiresDomainRecheck(read.request());
        assert handler.quote(read,batch).costE()==toFixed(1);
        helmets.add("p10");
        x[0]=9;
        var ticket = new BudgetReservation("hold","req",0,toFixed(1),tick+1);
        var marks = new ArrayList<Runnable>();
        var end = new ToolContext(SCOPE,read.request(),tick,config,WORLD,e->true,marks::add);
        var committed = service.reverifyAndCommitDomainRead(end,ticket);
        var rows = committed.privateResult().getAsJsonArray("targets");
        assert rows.size()==1 && id(rows.get(0).getAsJsonObject(),"target_ref").equals("p11");
        assert integer(rows.get(0).getAsJsonObject().getAsJsonArray("inventory").get(0).getAsJsonObject(),"count")==9;
        assert !service.seen(tick,"mental_domain/p11");
        marks.forEach(Runnable::run);
        assert service.seen(tick,"mental_domain/p11") && !service.seen(tick,"mental_domain/p12");
        assert !service.reverifyAndCommitDomainRead(end,ticket).accepted();
        helmets.remove("p10");
        for (var revoked : List.of(helmets,excluded,away)) {
            var start = ctx(SCOPE,"read_intel",single,tick,config);
            assert handler.quote(start,single).costE()==toFixed(1);
            revoked.add("p10");
            var denied = service.reverifyAndCommitDomainRead(start,ticket);
            assert denied.error()==NOT_AVAILABLE && denied.chargedE()==0 && denied.privateResult().size()==0;
            revoked.remove("p10");
        }
        assert handler.quote(read,batch).permitted();
        directory.set(0,"newEncounter");
        var changed = service.reverifyAndCommitDomainRead(read,ticket);
        assert !changed.privateResult().toString().contains("p10") && !changed.privateResult().toString().contains("newEncounter");
        assert changed.chargedE()==0;
        excluded.add("p11");
        assert !service.mayReplay(read,committed.privateResult());
        System.out.println("PASS A02 0/1/20/21/23 helmet, caps 1/3/20, bytes and receipts. A03 END recheck, replay");
    }

    public static void main(String[] args) throws Exception {
        tools = ToolRegistry.loadManifest();
        ModAdapter adapter = (ModAdapter) Proxy.newProxyInstance(ModAdapter.class.getClassLoader(),
                new Class<?>[]{ModAdapter.class}, (proxy, method, values) -> switch (method.getName()) {
                    case "isAvailable" -> true;
                    case "wearsMentalProtectionHelmet" -> helmet;
                    case "isInMatriarchMentalDomain" -> !outside && values[0].equals("queen") && values[1].equals("player");
                    default -> throw new AssertionError(method);
                });
        var domain = new MentalDomainScanner(adapter, "queen", player -> {
            bags++;
            return new MentalDomainScanner.Sample(256, 64, -256, List.of(new MentalDomainScanner.Item("minecraft:apple", 4)));
        });
        domain.players(() -> List.of("player","stranger","player"), player -> !spectator);
        var sight = new SeeThroughEvaluator(new SeeThroughEvaluator.Sight() {
            public boolean visible(Object a, Object b) { return !blocked; }
            public SeeThroughEvaluator.Visible equipment(Object player) {
                var gear = new SeeThroughEvaluator.Gear("minecraft:air", false);
                return new SeeThroughEvaluator.Visible("Steve", 16, 20, List.of("speed"), gear, gear,
                        List.of(gear, gear, gear, gear));
            }
        });
        engine = new PerceptionEngine(SCOPE, tools, () -> config, e -> {
            if (e.kind().equals("block_contact")) assert engine.confirmedContact(e);
            return sent.add(e);
        }, domain, sight, () -> false);
        engine.handlers().forEach(tools::register);
        wounds();
        matrix();
        intel();
        contacts();
        discovery();
        pagesAndProofs();
        domainPages();
        System.out.println("PASS wounds, matrix, pricing, delivery, domain, sight, contact, vibration, overflow");
    }
}
