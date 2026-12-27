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
    private static boolean helmet, outside, blocked;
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
            tracker.begin(unit, source);
            tracker.observe(unit, source, pair[0], 100, () -> false, readings::add);
            tracker.beforeWrite(unit, pair[0], 100);
            tracker.afterWrite(unit, pair[1]);
            tracker.end(unit, source);
        }
        tracker.beforeWrite(unit, 0, 100);
        tracker.afterWrite(unit, 1); // totem outside actuallyHurt
        assert readings.stream().map(NetHurtTracker.Reading::netHpLoss).toList().equals(List.of(4f,0f,13f,30f,3f));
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
        assert readings.size() == 7 && readings.get(5).netHpLoss() == 4 && readings.get(6).netHpLoss() == 1;
        assert readings.get(6).hpAtEvent() == 11 && !tracker.active();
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
        engine.refresh(all, NOW, false);
    }

    private static void intel() {
        JsonObject raw = JsonParser.parseString("{hp_at_event:15,hp_max:20,net_hp_loss:5,damage_kind:'fall',"
                + "attacker_uuid:'secret',x:999,hash:'secret',inventory:[1]}").getAsJsonObject();
        engine.stage(new Event("no", "damage", "n", "r", NOW, raw));
        engine.record("h", "damage", NOW, raw, () -> false);
        engine.stage(new Event("hit", "damage", "h", "r", NOW, raw));
        VibrationRelay.receive(engine, "c", 20, NOW);
        VibrationRelay.receive(engine, "c", 21, NOW);
        VibrationRelay.receive(engine, "g", 10, NOW);
        assert sent.isEmpty();
        engine.tickEnd(NOW);
        assert sent.size() == 2 && sent.get(1).payload().size() == 0;
        var first = call("read_intel", "{mode:'events'}");
        assert first.chargedE() == toFixed(1);
        String data = first.privateResult().toString();
        assert data.contains("before_write") && data.contains("net_hp_loss") && !data.contains("secret")
                && !data.contains("999") && !data.contains("inventory");
        assert call("read_intel", "{mode:'events',event_ids:['hit']}").chargedE() == 0;
        String domain = "{mode:'mental_domain',target_ref:'player'}";
        JsonObject request = JsonParser.parseString(domain).getAsJsonObject();
        ToolContext context = ctx(SCOPE, "read_intel", request, NOW, config);
        var reader = tools.find("read_intel").orElseThrow();
        assert reader.quote(context, request).costE() == toFixed(1) && bags == 0;
        helmet = true;
        assert reader.execute(context, request, new BudgetReservation("r", "req", 0, toFixed(1), NOW+1))
                .error() == NOT_AVAILABLE && bags == 0;
        helmet = false;
        var mental = call("read_intel", domain);
        assert mental.chargedE() == toFixed(1) && mental.privateResult().toString().contains("minecraft:apple");
        assert mental.privateResult().getAsJsonArray("inventory").get(0).getAsJsonObject().size() == 2;
        assert call("read_intel", domain).chargedE() == 0;
        int before = bags;
        helmet = true;
        assert call("read_intel", domain).error() == NOT_AVAILABLE;
        helmet = false;
        outside = true;
        assert call("read_intel", domain).error() == NOT_AVAILABLE;
        assert bags == before;
        outside = false;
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
        for (int i = 0; i < 2; i++) {
            tracker.projectile(shot, "g", "spore:bomb", pos, "up", 1.5f, NOW, () -> true, () -> ContactOutcome.BROKEN);
            tracker.attemptedBreak("g", pos, "up", 1.5f, false, ContactOutcome.RESISTED, NOW);
        }
        tracker.projectile(new Object(), "g", "spore:bomb", pos, "up", 1.5f, NOW, () -> false, () -> ContactOutcome.BROKEN);
        tracker.attemptedBreak("g", pos, "up", -1, false, ContactOutcome.PROTECTED, NOW);
        tracker.tickEnd();
        engine.tickEnd(NOW);
        var result = call("read_intel", "{mode:'block_contacts'}");
        assert result.chargedE() == toFixed(1);
        var rows = result.privateResult().getAsJsonArray("block_contacts");
        assert rows.size() == 4;
        assert sent.get(2).payload().equals(sent.get(3).payload());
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
        engine.refresh(List.of(), NOW, false);
        int count = sent.size();
        engine.tickEnd(NOW);
        assert sent.size() == count && call("read_intel", "{mode:'events',event_ids:['late']}").error() == NOT_AVAILABLE;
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
        var sight = new SeeThroughEvaluator(new SeeThroughEvaluator.Sight() {
            public boolean visible(Object a, Object b) { return !blocked; }
            public SeeThroughEvaluator.Visible equipment(Object player) {
                var gear = new SeeThroughEvaluator.Gear("minecraft:air", false);
                return new SeeThroughEvaluator.Visible("Steve", 16, 20, List.of("speed"), gear, gear,
                        List.of(gear, gear, gear, gear));
            }
        });
        engine = new PerceptionEngine(SCOPE, tools, () -> config, sent::add, domain, sight, () -> false);
        engine.handlers().forEach(tools::register);
        wounds();
        matrix();
        intel();
        contacts();
        System.out.println("PASS wounds, matrix, pricing, delivery, domain, sight, contact, vibration, overflow");
    }
}
