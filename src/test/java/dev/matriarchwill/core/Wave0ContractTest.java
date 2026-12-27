package dev.matriarchwill.core;

import com.google.gson.JsonObject;
import dev.matriarchwill.api.WorldBridgePort.BlockPos;
import dev.matriarchwill.config.GovernanceSnapshot;
import dev.matriarchwill.core.Envelope.BudgetReservation;
import dev.matriarchwill.core.Envelope.ToolOutcome;
import dev.matriarchwill.core.Envelope.ToolQuote;
import dev.matriarchwill.core.Envelope.ToolRequest;
import dev.matriarchwill.core.Envelope.ToolResult;
import dev.matriarchwill.core.Protocol.ProtocolException;
import dev.matriarchwill.core.Protocol.PublicError;
import dev.matriarchwill.registry.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import static dev.matriarchwill.core.Protocol.*;

/** Executable with only JDK 17 + Gson 2.10. No Forge, game runtime, JUnit or network. */
public final class Wave0ContractTest {
    private Wave0ContractTest() {}

    public static void main(String[] args) throws Exception {
        strictJson();
        decimalWire();
        envelopes();
        governance();
        tools();
        blocks();
        adapters();
        System.out.println("Wave0ContractTest OK: strict JSON, envelope, governance, 4 registries and 31 tools");
    }

    private static void check(boolean result, String message) {
        if (!result) throw new AssertionError(message);
    }

    private static void reject(Runnable action) {
        try {
            action.run();
        } catch (ProtocolException expected) {
            check(expected.error() == PublicError.INVALID_REQUEST, "unexpected public error");
            check("invalid_request".equals(expected.getMessage()), "diagnostic leak");
            return;
        }
        throw new AssertionError("Invalid input was accepted");
    }

    private static void strictJson() {
        String text = " {\"s\":\"\\\"\\\\\\/\\b\\f\\n\\r\\t\\uD83C\\uDF31\","
                + "\"a\":[true,false,null,-1.25e+2,{},[]]} \n";
        JsonObject parsed = parse(text.getBytes(StandardCharsets.UTF_8));
        check(string(parsed, "s").equals("\"\\/\b\f\n\r\t🌱"), "JSON escape decoding");
        check(parsed.getAsJsonArray("a").get(3).getAsDouble() == -125, "finite number");
        for (String invalid : List.of(
                "", "null", "[]", "true", "1", "{\"a\":1}{}", "/* comment */{}", "{a:1}", "{'a':1}",
                "{\"a\":1,\"a\":2}", "{\"a\":null,\"\\u0061\":3}", "{\"o\":[{\"x\":0,\"x\":1}]}",
                "{\"x\":NaN}", "{\"x\":Infinity}", "{\"x\":-Infinity}", "{\"x\":1e999}", "{\"x\":01}",
                "{\"x\":+1}", "{\"x\":1.}", "{\"x\":.1}", "{\"x\":TRUE}", "{\"x\":[1,]}",
                "{\"x\":true,}", "{\"x\":\"bad\nline\"}", "{\"x\":\"\\q\"}", "{\"x\":\"\\uD800\"}",
                "{\"x\":\"\\udc00\"}", "{\"x\":\"\\u0g11\"}", "{\"x\":\"\\u000\"}", "\uFEFF{}")) {
            reject(() -> parse(invalid));
        }
        reject(() -> parse(new byte[]{'{', '"', (byte) 0xc3, '"', ':', '0', '}'}));
        String deep = "{\"x\":".repeat(MAX_DEPTH) + "0" + "}".repeat(MAX_DEPTH);
        parse(deep);
        reject(() -> parse("{\"x\":" + deep + "}"));
        reject(() -> parse("{\"x\":" + "[".repeat(MAX_DEPTH) + "0" + "]".repeat(MAX_DEPTH) + "}"));
        String full = "{\"a\":\"" + "a".repeat(MAX_JSON_BYTES - 8) + "\"}";
        parse(full);
        reject(() -> parse(full + " "));
        reject(() -> parse("{\"a\":\"" + "中".repeat(22_000) + "\"}"));
        reject(() -> reading(parse("{\"x\":1e40}"), "x"));
        reject(() -> integer(parse("{\"x\":\"1\"}"), "x"));
        reject(() -> flag(parse("{\"x\":\"true\"}"), "x"));
        reject(() -> only(parse("{\"extra\":0}"), "known"));
        check(alias("A" + "_".repeat(31)) && !alias("A" + "_".repeat(32)), "id length");
        check(!alias("0id") && !alias("A/b") && !alias("A\n") && !alias("u.2"), "id syntax");
    }

    private static void decimalWire() {
        for (long value : new long[]{0, 1, 120_000, 2_160_000, 9_007_199_254_740_993L, Long.MAX_VALUE}) {
            check(decodeTick(encodeTick(value)) == value, "tick precision");
            check(decodeFixed(encodeFixed(value)) == value, "fixed precision");
        }
        for (String bad : List.of("", "01", "-0", "-1", "+1", " 1", "1 ", "1.0", "1e2",
                "１２", "9223372036854775808", "18446744073709551615")) {
            reject(() -> decodeFixed(bad));
            reject(() -> decodeTick(bad));
        }
        reject(() -> encodeTick(-1));
        reject(() -> encodeFixed(Long.MIN_VALUE));
        reject(() -> amount(parse("{\"b\":120000}"), "b"));
        for (PublicError error : PublicError.values()) check(PublicError.fromCode(error.code()) == error, "error codec");
        reject(() -> PublicError.fromCode("server_trace"));
        check(PublicError.values().length == 9 && FIXED_SCALE == 120_000, "wire constants");
    }

    private static void envelopes() {
        String requestJson = """
                {"schema":1,"kind":"tool_request","session_epoch":"ep_a91f0c","request_id":"req_0042",
                 "op":"transfer_biomass","order_id":"ord_019","expected_rev":0,
                 "start_tick":"12400","end_tick":"12600","expires_tick":"12600",
                 "cap_b":"2160000","cap_e":"120000",
                 "args":{"transfers":[{"from":"vault","to":"mind_1","amount_b":"2160000"}]}}
                """;
        JsonObject source = parse(requestJson);
        ToolRequest request = ToolRequest.fromJson(source);
        source.getAsJsonObject("args").remove("transfers");
        request.args().getAsJsonArray("transfers").get(0).getAsJsonObject().addProperty("from", "other");
        check(request.toJson().equals(parse(requestJson)), "request defensive copy");
        check(request.equals(ToolRequest.parse(requestJson.getBytes(StandardCharsets.UTF_8))), "request round-trip");
        reject(() -> ToolRequest.parse(requestJson.replace("\"schema\":1", "\"schema\":2")));
        reject(() -> ToolRequest.parse(requestJson.replace("\"12600\"", "12600")));
        reject(() -> ToolRequest.parse(requestJson.replace("\"12400\"", "\"12600\"")));
        reject(() -> ToolRequest.parse(requestJson.replace("\"expected_rev\":0,", "")));
        reject(() -> ToolRequest.parse(requestJson.replace("\"args\":", "\"bad\":0,\"args\":")));
        reject(() -> ToolRequest.parse(requestJson.replace("\"120000\"", "120000")));
        String resultJson = """
                {"schema":1,"kind":"tool_result","session_epoch":"ep_a91f0c","request_id":"req_0042",
                 "accepted":true,"delivered":true,"applied":true,"observed":true,"replay":false,"rev":1,
                 "charged_b":"0","charged_e":"120000","heat_delta":0.5,"received_tick":"12401",
                 "delivered_tick":"12401","error":null,"public_result":{"transfer_count":1,"status":"applied"},
                 "private_result":{"vault_after_b":"9840000","minds":[{"node_ref":"mind_1","balance_b":"2880000"}]}}
                """;
        ToolResult result = ToolResult.parse(resultJson);
        result.privateResult().remove("minds");
        check(result.toJson().equals(parse(resultJson)), "result round-trip");
        check(!result.toPublicJson().has("private_result") && !result.toString().contains("mind_1"), "private projection");
        reject(() -> ToolResult.parse(resultJson.replace("\"12401\",\"error\"", "\"12400\",\"error\"")));
        reject(() -> ToolResult.parse(resultJson.replace("\"error\":null", "\"error\":\"private\"")));
        var failure = ToolResult.of(request, ToolOutcome.rejected(PublicError.RENDERER_UNAVAILABLE), false, 12401L, null);
        check(!failure.toJson().has("applied") && !failure.toJson().has("delivered_tick"), "unknown stage omitted");
        check(failure.equals(ToolResult.parse(failure.toJson().toString())), "rejection round-trip");
        check(failure.chargedB() == 0 && failure.chargedE() == 0, "unavailable renderer must not charge");
        reject(() -> ToolResult.parse(failure.toJson().toString().replace("\"charged_b\":\"0\"", "\"charged_b\":\"1\"")));
    }

    private static void governance() throws Exception {
        var g = GovernanceSnapshot.defaults();
        var json = g.toJson();
        check(json.size() == 132 && json.size() == GovernanceSnapshot.class.getRecordComponents().length, "config coverage");
        var guide = Path.of("docs","SERVER-ADMIN-GUIDE.md");
        if (Files.exists(guide)) {
            var listed = new JsonObject();
            for (String line : Files.readAllLines(guide)) {
                if (!line.startsWith("| `") || !line.contains("` | `")) continue;
                var parts = line.split("`");
                check(!listed.has(parts[1]), "duplicate governance documentation " + parts[1]);
                listed.add(parts[1], com.google.gson.JsonParser.parseString(parts[3]));
            }
            check(json.equals(listed) && List.copyOf(json.keySet()).equals(List.copyOf(listed.keySet())),
                    "default keys, order or values differ in the admin guide");
            var toml=new JsonObject();
            for (String line : Files.readAllLines(guide.resolveSibling("matriarchwill-common.toml"))) {
                if (line.isBlank() || line.startsWith("#")) continue;
                var pair=line.split(" = ",2);
                check(pair.length==2 && !toml.has(pair[0]),"bad TOML example");
                toml.add(pair[0],com.google.gson.JsonParser.parseString(pair[1]));
            }
            check(json.equals(toml) && List.copyOf(json.keySet()).equals(List.copyOf(toml.keySet())),
                    "default keys, order or values differ in the TOML example");
        }
        for (var component : GovernanceSnapshot.class.getRecordComponents()) {
            Object value = component.getAccessor().invoke(g);
            check(value != null, "missing " + component.getName());
            if (value instanceof Number number) {
                check(Double.isFinite(number.doubleValue()) && number.doubleValue() >= 0, "bad " + component.getName());
            }
        }
        check(g.structureGriefMode() == GriefMode.STANDARD && g.rendererMode() == RendererMode.AUTO
                && g.mycelialEchoMode() == EchoMode.ITEM && !g.inheritMemoryOnRebirth()
                && !g.allowArmedNukeBombard(), "governance defaults");
        check(g.costQueryDirectE() == 0 && g.costGetUnitsE() == 0 && g.costQueryNondirectBatchE() == 1
                && g.costReadIntelBatchE() == 1 && g.batchMaxItems() == 20 && g.costReadImageFirstE() == 8
                && g.costTransferE() == 1 && g.costAssignResearchE() == 4, "reference query prices");
        check(g.vaultInitialB() == 120 && g.vaultBaseCapB() + g.vaultPerMindCapB() * 2 == 2400
                && g.queenPassiveBPerMin() + 2 * g.mindTributeBPerMin() + 3 * g.cradleTributeTier1BPerMin() == 46,
                "vault and income");
        check(g.supplyFreeRadiusBlocks()==256 && g.supplyLossStepBlocks()==256
                && g.supplyLossPerStep()==0.08 && g.supplyLossMax()==0.40 && g.relayHopLoss()==0.03
                && g.relayLossMax()==0.20 && g.transferSpeedBlocksPerSec()==40.0 && g.relaySpeedBlocksPerSec()==80.0
                && g.transferMinDelayTicks()==40 && g.transferAbortLossRatio()==0.50,"supply network defaults");
        for (String field:List.of("transfer_min_delay_ticks","relay_speed_blocks_per_sec",
                "supply_free_radius_blocks","supply_loss_step_blocks","transfer_speed_blocks_per_sec")) {
            var bad=json.deepCopy();
            bad.addProperty(field,0);
            reject(() -> GovernanceSnapshot.fromJson(bad));
        }
        for (String field:List.of("supply_loss_per_step","supply_loss_max","relay_hop_loss","relay_loss_max","transfer_abort_loss_ratio")) {
            var bad=json.deepCopy();
            bad.addProperty(field,1.01);
            reject(() -> GovernanceSnapshot.fromJson(bad));
        }
        check(g.hatchSlots(2,10) == 17 && g.hatchSlots(0,0)==3 && g.hatchMaxConcurrentSlots()==0
                && g.hatchTicks(UnitTier.NORMAL)==200 && g.hatchTicks(UnitTier.EVOLVED)==400
                && g.hatchTicks(UnitTier.SPECIAL)==500 && g.hatchTicks(UnitTier.HYPER)==800
                && g.hatchTicks(UnitTier.CALAMITY)==2400, "independent hatch defaults");
        check(g.cradleTributeTier2BPerMin()==3.0 && g.cradleTributeTier3BPerMin()==1.5
                && g.costOrganCradle()==80 && g.costOrganCradleE()==10 && g.cradleRecycleRefundRatio()==0.60
                && GovernanceSnapshot.toFixed(g.cradleEnergyUpkeepPerMin())/1200==100 && g.wombUnitB() == 60
                && g.shellBaseB() == 40 && g.placementAreaB() == 4 && g.placementExactB() == 10
                && g.outOfRangeBMult() == 0.5 && g.outOfRangeBMin() == 8, "construction defaults");
        check(g.mutationCostFactorB() * 5 * 6 == 180 && g.mutationCostFactorE() * 5 * 6 == 60
                && g.mutationBatchSize() == 20 && g.mutationTotalCap() == 0.50, "mutation defaults");
        check(g.mindCoolingPerSec() == 1.5 && g.chestOpenBonusCoolingPerSec() == 10.0
                && g.chestCloseDelayTicks() == 80, "cooling defaults");
        check(g.maxCommandsPerTick() == 8 && g.maxPathOpsPerTick() == 12 && g.maxFeedbackPerTick() == 16,
                "tick budgets");
        check(GovernanceSnapshot.toFixed(g.energyInitial()) == 2_160_000
                && GovernanceSnapshot.toFixed(g.energyBaseRegenPerSec()) / 20 == 1200
                && GovernanceSnapshot.toFixed(g.upkeepNormal()) == 3600, "fixed-point conversion");
        reject(() -> GovernanceSnapshot.toFixed(Double.NaN));
        reject(() -> GovernanceSnapshot.toFixed(-0.5));
        reject(() -> GovernanceSnapshot.toFixed(Double.MAX_VALUE));
        check(GovernanceSnapshot.fromJson(json.toString()).equals(g), "governance round-trip");
        check(string(json, "structure_grief_mode").equals("standard") && integer(json, "cost_bombard_2d_b") == 8,
                "snake_case configuration");
        for (String field : List.copyOf(json.keySet())) {
            var incomplete = json.deepCopy();
            incomplete.remove(field);
            reject(() -> GovernanceSnapshot.fromJson(incomplete));
        }
        json.addProperty("cost_transfer_e", "1");
        reject(() -> GovernanceSnapshot.fromJson(json));
        json.addProperty("cost_transfer_e", -1);
        reject(() -> GovernanceSnapshot.fromJson(json));
        json.addProperty("cost_transfer_e", 0);
        var registry = new GovernanceRegistry();
        GovernanceProvider reader = registry;
        check(reader.current().costTransferE() == 1, "snapshot isolation");
        registry.register(GovernanceSnapshot.fromJson(json));
        check(reader.current().costTransferE() == 0 && g.costTransferE() == 1, "snapshot publication");
        json.addProperty("mutation_total_cap", 0.51);
        reject(() -> GovernanceSnapshot.fromJson(json));
    }

    private static void tools() throws Exception {
        byte[] bytes = Files.readAllBytes(Path.of("shared", "tools-manifest.json"));
        ToolRegistry registry = ToolRegistry.fromManifest(bytes);
        if (ToolRegistry.class.getResource("/shared/tools-manifest.json") != null) {
            check(ToolRegistry.loadManifest().listSpecs().equals(registry.listSpecs()), "packaged manifest drift");
        }
        check(registry.listSpecs().size() == 31 && registry.manifestNames().size() == 31, "tool inventory");
        check(registry.listSpecs().stream().filter(t -> t.layer().equals(ToolSpec.JAVA_BRIDGE)).count() == 24,
                "bridge count");
        check(registry.listSpecs().stream().filter(t -> !t.layer().equals(ToolSpec.NODE_LOCAL)).count() == 30
                && registry.spec("math_sandbox").orElseThrow().layer().equals(ToolSpec.NODE_LOCAL), "30 legacy plus math");
        var spec = registry.spec("catalog").orElseThrow();
        spec.parameters().remove("type");
        check(spec.parameters().has("type"), "schema isolation");
        var handler = new TestHandler(spec);
        registry.register(handler);
        check(registry.find("catalog").orElseThrow() == handler && registry.find("unknown").isEmpty(), "tool lookup");
        reject(() -> registry.register(handler));
        reject(() -> registry.register(new TestHandler(registry.spec("doc_read").orElseThrow())));
        var manifest = parse(bytes);
        var declarations = manifest.getAsJsonArray("tools");
        var extension = declarations.get(0).getAsJsonObject().deepCopy();
        extension.addProperty("op","extra_catalog");
        declarations.add(extension);
        var extended = ToolRegistry.fromManifest(manifest.toString().getBytes(StandardCharsets.UTF_8));
        var blocks = new BehaviorBlockRegistry();
        dev.matriarchwill.behavior.DefaultBehaviorBlocks.register(blocks);
        reject(() -> QueenCore.verifyRegistry(extended, blocks));
        for (var declared : extended.listSpecs()) if (ToolSpec.JAVA_BRIDGE.equals(declared.layer()))
            extended.register(new TestHandler(declared));
        QueenCore.verifyRegistry(extended, blocks);
        check(extended.listSpecs().size() == 32, "approved extension");
        reject(() -> registry.register(new TestHandler(extended.spec("extra_catalog").orElseThrow())));
        var dynamic = new ToolRegistry();
        dynamic.register(handler);
        check(dynamic.manifestNames().equals(Set.of("catalog")), "dynamic registration");
        var duplicate = parse(bytes);
        duplicate.getAsJsonArray("tools").get(1).getAsJsonObject().addProperty("op","catalog");
        reject(() -> ToolRegistry.fromManifest(duplicate.toString().getBytes(StandardCharsets.UTF_8)));

        // Race registrations for a single name. The snapshot and live handler must agree.
        var concurrent = new ToolRegistry();
        var start = new CountDownLatch(1);
        var pool = Executors.newFixedThreadPool(4);
        List<Future<Boolean>> winners = new ArrayList<>();
        try {
            for (int i = 0; i < 8; i++) {
                winners.add(pool.submit(() -> {
                    start.await();
                    try {
                        concurrent.register(new TestHandler(spec));
                        return true;
                    } catch (ProtocolException duplicateName) {
                        return false;
                    }
                }));
            }
            start.countDown();
            int count = 0;
            for (var winner : winners) if (winner.get()) count++;
            check(count == 1 && concurrent.listSpecs().equals(List.of(spec)), "concurrent registration");
        } finally {
            pool.shutdownNow();
        }
    }

    private record TestHandler(ToolSpec spec) implements QueenToolHandler {
        @Override public ToolQuote quote(ToolContext ctx, JsonObject args) {
            return ToolQuote.free(ctx.request().expiresTick());
        }

        @Override public ToolOutcome execute(ToolContext ctx, JsonObject args, BudgetReservation ticket) {
            return ToolOutcome.rejected(PublicError.CAPABILITY_UNAVAILABLE);
        }
    }

    private static void blocks() {
        var registry = new BehaviorBlockRegistry();
        ConditionBlock condition = new ConditionBlock() {
            @Override public String id() { return "test_always"; }
            @Override public JsonObject paramSchema() { return new JsonObject(); }
            @Override public Set<SensoryChannel> requiredChannels() { return Set.of(); }
            @Override public boolean evaluate(RuleEvalContext ctx, JsonObject params) { return true; }
        };
        ActionBlock action = new ActionBlock() {
            @Override public String id() { return "test_hold"; }
            @Override public JsonObject paramSchema() { return new JsonObject(); }
            @Override public Set<UnitCapability> requiredCapabilities() { return Set.of(UnitCapability.CAN_MOVE); }
            @Override public Set<String> conflictTags() { return Set.of("MOVE_CONTROL"); }
            @Override public boolean griefSensitive() { return false; }
            @Override public PricingTier pricingTier() { return PricingTier.TWEAK; }
            @Override public TacticalDirective compile(RuleEvalContext ctx, JsonObject params) {
                return new TacticalDirective(ctx.unitRef(), id(), params, ctx.nowTick() + 5);
            }
        };
        dev.matriarchwill.behavior.DefaultBehaviorBlocks.register(registry);
        check(registry.listConditions().size() == 16 && registry.listActions().size() == 12, "published blocks");
        registry.register(condition);
        registry.register(action);
        var ctx = new RuleEvalContext("u1", 100, Set.of(), Set.of(UnitCapability.CAN_MOVE),
                GovernanceSnapshot.defaults(), new JsonObject());
        check(registry.findCondition("test_always").orElseThrow().evaluate(ctx, new JsonObject()), "IF lookup");
        check(registry.findAction(action.id()).orElseThrow().compile(ctx, new JsonObject()).expiresTick() == 105,
                "THEN lookup");
        var tools = new ToolRegistry();
        var extra = new ToolSpec("test_extension", ToolGroup.fromCode("A"), ToolSpec.JAVA_BRIDGE, "test",
                parse("{\"type\":\"object\",\"properties\":{},\"additionalProperties\":false}"),
                false, true, false, 0, 0, "free", List.of(), Set.of(PublicError.INVALID_REQUEST));
        tools.register(new TestHandler(extra));
        QueenCore.verifyRegistry(tools, registry);
        reject(() -> registry.register(condition));
        reject(() -> registry.register(action));
    }

    private static void adapters() {
        check(OrganKind.values().length == 12 && OrganKind.fromId("sinker") == OrganKind.SINKER
                && OrganKind.fromId("spore:sinker") == OrganKind.SINKER && OrganKind.fromId("spore:verva") == OrganKind.VERVA
                && OrganKind.fromId("spore:reconstructor") == OrganKind.RECONSTRUCTOR, "organ registry ids");
        reject(() -> OrganKind.fromId("spore:verwa"));
        var registry = new AdapterRegistry();
        BlockPos pos = new BlockPos(0, 80, 1);
        Object level = new Object();
        check(registry.isProtectedBlock(level, pos, null), "unknown protection fails closed");
        var adapter = new TestAdapter("spore_core", true, false);
        registry.register(adapter);
        registry.register(new TestAdapter("passive_compat", false, true));
        check(registry.find("spore_core").orElseThrow() == adapter && registry.list().size() == 2, "adapter lookup");
        check(!registry.isProtectedBlock(level, pos, null), "unavailable adapter skipped");
        registry.register(new TestAdapter("claim", true, true));
        check(registry.isProtectedBlock(level, pos, null), "active veto");
        reject(() -> registry.register(adapter));
        new BombardAim(AimKind.XZ, 0.0, null, -1.0, -64.0, 12.0);
        reject(() -> new BombardAim(AimKind.XZ, 0.0, null, -1.0, 1.0, 1.0));
        reject(() -> new BombardAim(AimKind.XYZ, 0.0, 0.0, -1.0, null, 1.0));
        reject(() -> new BombardAim(AimKind.XZ, 0.0, 0.0, -1.0, null, null));
        reject(() -> new BombardAim(AimKind.XYZ, Double.NaN, 0.0, -1.0, null, null));
        check(!new BombardConfig("o1", 1, true, GovernanceSnapshot.defaults()).armedNukePermitted(), "nuke gate");
    }

    private record TestAdapter(String adapterId, boolean isAvailable, boolean protect) implements ModAdapter {
        @Override public SpeciesClassification classify(Object entity) {
            return new SpeciesClassification("spore:knight", UnitTier.EVOLVED, Set.of(), false, false, false, true);
        }
        @Override public boolean isInMatriarchMentalDomain(Object matriarch, Object player) { return false; }
        @Override public boolean wearsMentalProtectionHelmet(Object player) { return true; }
        @Override public Optional<Float> readMatriarchHeat(Object matriarch) { return Optional.empty(); }
        @Override public boolean tryAddMatriarchHeat(Object matriarch, float delta) { return false; }
        @Override public boolean isProtectedBlock(Object level, BlockPos pos, Object actor) { return protect; }
        @Override public SpawnReceipt spawnControlledOrgan(Object level, OrganKind kind, BlockPos pos, SpawnParams params) {
            throw new UnsupportedOperationException();
        }
        @Override public BombardReceipt fireEmptyPoint(Object level, Object shooter, BombardAim aim, BombardConfig cfg) {
            throw new UnsupportedOperationException();
        }
    }
}
