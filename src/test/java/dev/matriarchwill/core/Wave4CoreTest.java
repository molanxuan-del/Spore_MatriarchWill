package dev.matriarchwill.core;

import com.google.gson.*;
import dev.matriarchwill.api.*;
import dev.matriarchwill.config.GovernanceSnapshot;
import dev.matriarchwill.core.Envelope.*;
import dev.matriarchwill.forge.SessionAuthManager;
import dev.matriarchwill.forge.Wire;
import dev.matriarchwill.registry.*;
import java.util.*;
import static dev.matriarchwill.core.Protocol.*;
import static dev.matriarchwill.core.Protocol.PublicError.*;

public final class Wave4CoreTest {
    private static final class Port implements WorldBridgePort {
        private final Thread owner = Thread.currentThread();
        public void requireMainThread() { if (Thread.currentThread() != owner) throw new IllegalStateException(); }
        public Optional<Object> level(String dimension) { throw new AssertionError(); }
        public Optional<Object> entity(String unitRef) { throw new AssertionError(); }
        public Optional<String> knownRef(Object entity) { throw new AssertionError(); }
        public boolean isLoaded(Object level, BlockPos pos) { throw new AssertionError(); }
        public boolean mobGriefing(Object level) { throw new AssertionError(); }
    }

    private static final class Fake implements EconomyService, ToolPipeline.Gates, QueenToolHandler {
        final ToolSpec spec;
        boolean oversized, failedHeat, failedWrite;
        int charges, releases, executions;
        Fake(ToolRegistry registry) { spec = registry.spec("manage_direct").orElseThrow(); }
        public ToolSpec spec() { return spec; }
        public List<QueenToolHandler> handlers() { return List.of(); }
        public void advance(long now, int minds, int cradles) {}
        public void recordNaturalIncome(String receipt, IncomeSource source, String ref, int points, long now) {}
        public boolean canReplay(ToolContext ctx, ToolResult result) { return true; }
        public ToolQuote quote(ToolContext ctx, JsonObject args) {
            return new ToolQuote(2, 3, 1, ctx.request().expiresTick(), null, new JsonObject());
        }
        public BudgetReservation reserve(ToolContext ctx, ToolQuote q) {
            String request = ctx.request().requestId();
            return new BudgetReservation("ticket"+request, request, 2, 3, q.expiresTick());
        }
        public boolean heatFits(ToolContext ctx, float heat) { return true; }
        public boolean applyHeat(ToolContext ctx, float heat) { return !failedHeat; }
        public ToolOutcome execute(ToolContext ctx, JsonObject args, BudgetReservation reservation) {
            executions++;
            var data = new JsonObject();
            data.addProperty("secret", "密".repeat(oversized ? 22000 : 512));
            return new ToolOutcome(true, true, true, null, null, 2, 3, 1, null, new JsonObject(), data);
        }
        public void settle(BudgetReservation hold, ToolOutcome outcome) { if (failedWrite) throw new IllegalStateException(); charges++; }
        public void release(BudgetReservation hold) { releases++; }
    }


    private static ToolRequest request(SessionAuthManager auth, String id) {
        return new ToolRequest(auth.scopes().sessionEpoch(), id, "manage_direct", null, null, null, null,
                100000, 5, 5, parse("{\"action\":\"assign_direct\",\"unit_ref\":\"u1\"}"));
    }

    private static int bytes(ToolResult result) {
        return result.toJson().toString().getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
    }

    private static void reads(ToolRegistry registry, SessionAuthManager auth, Fake fake) {
        var ledger = new IdempotencyLedger();
        var pipeline = new ToolPipeline(registry, GovernanceSnapshot::defaults, auth, new Port(), e -> false, ledger, fake, fake);
        var scope = auth.scopes();
        int[] marks = {0};
        for (String op : List.of("get_units", "read_intel")) {
            registry.register(new QueenToolHandler() {
                public ToolSpec spec() { return registry.spec(op).orElseThrow(); }
                public ToolQuote quote(ToolContext c, JsonObject args) { return fake.quote(c,args); }
                public ToolOutcome execute(ToolContext c, JsonObject args, BudgetReservation hold) {
                    if (spec().mutatesState()) c.afterRead(() -> marks[0]++);
                    var data = new JsonObject();
                    data.addProperty("text","密");
                    var preview = new ToolOutcome(true,true,null,true,null,2,3,1,null,new JsonObject(),data);
                    int size = Integer.parseInt(c.request().requestId().substring(1));
                    int padding = size - bytes(ToolResult.of(c.request(),preview,false,c.nowTick(),c.nowTick()));
                    data.addProperty("text","密"+"a".repeat(padding));
                    return new ToolOutcome(true,true,null,true,null,2,3,1,null,new JsonObject(),data);
                }
            });
            for (int size : List.of(65535,65536,65537)) {
                String id = op.charAt(0)+Integer.toString(size);
                var args = new JsonObject();
                if (op.equals("get_units")) args.addProperty("species","unknown_sample_01");
                else args.addProperty("mode","events");
                var r = new ToolRequest(scope.sessionEpoch(),id,op,null,null,null,null,100000,5,5,args);
                var result = pipeline.submit(r,10);
                if (size <= MAX_JSON_BYTES) {
                    assert result.accepted() && bytes(result)==size;
                    assert pipeline.submit(r,11).replay();
                } else {
                    assert !result.accepted() && result.error()==NOT_AVAILABLE && result.chargedE()==0;
                    assert !ledger.needsReview(scope,id);
                }
            }
        }
        assert marks[0]==2 && fake.charges==4 && fake.releases==2;
        assert ledger.save().getAsJsonArray("leases").isEmpty();
    }

    private static void transfers(ToolRegistry registry, SessionAuthManager auth) {
        registry.register(new QueenToolHandler() {
            public ToolSpec spec() { return registry.spec("transfer_biomass").orElseThrow(); }
            public ToolQuote quote(ToolContext c, JsonObject args) { return ToolQuote.free(c.request().expiresTick()); }
            public ToolOutcome execute(ToolContext c, JsonObject args, BudgetReservation hold) {
                var data = new JsonObject();
                var legs = new JsonArray();
                int sent = Integer.parseInt(c.request().requestId().substring(1));
                for (int i=0; i<2; i++) {
                    var item = new JsonObject();
                    item.addProperty("status", i<sent ? "in_transit" : i==sent ? "pending_review" : "rejected");
                    item.addProperty("before_b","100");
                    legs.add(item);
                }
                data.add("results",legs);
                return new ToolOutcome(true,true,null,null,null,0,0,0,sent<2?PENDING_REVIEW:null,new JsonObject(),data);
            }
        });
        var ledger = new IdempotencyLedger();
        var pipeline = new ToolPipeline(registry, GovernanceSnapshot::defaults, auth, new Port(), e -> false, ledger, null, new ToolPipeline.Gates(){});
        var args = parse("""
            {"transfers":[{"from":"m1","to":"m2","amount_b":"1"},{"from":"m2","to":"vault","amount_b":"1"}]}
            """);
        for (int sent=0; sent<=2; sent++) {
            var request = new ToolRequest(auth.scopes().sessionEpoch(),"t"+sent,"transfer_biomass",null,null,null,null,
                    1000,2,0,args);
            var result = pipeline.submit(request,12);
            assert result.accepted() && (result.error()==PENDING_REVIEW)==(sent<2);
            assert integer(result.publicResult(),"in_transit_count")==sent;
            assert integer(result.publicResult(),"transfer_review_count")==(sent<2?1:0);
            assert !result.toPublicJson().toString().contains("before_b");
        }
    }

    private static void retention(ToolRegistry registry, SessionAuthManager auth, Fake fake) {
        var scope = auth.scopes();
        var ledger = new IdempotencyLedger();
        var pipeline = new ToolPipeline(registry, GovernanceSnapshot::defaults, auth, new Port(), e -> false, ledger, fake, fake);
        var overview = new OverviewToolHandlers(registry);
        overview.reign(scope.queenEpoch());
        overview.handlers().forEach(registry::register);
        var paid = request(auth,"debit");
        assert pipeline.submit(paid,10).accepted();
        var write = new ToolRequest(scope.sessionEpoch(),"freeWrite","schedule_wakeup",null,null,null,null,
                100000,0,0,parse("{\"action\":\"cancel\"}"));
        assert pipeline.submit(write,10).accepted();
        fake.failedWrite = true;
        assert pipeline.submit(request(auth,"uncertain"),10).error()==PENDING_REVIEW;
        fake.failedWrite = false;
        long start = System.nanoTime();
        for (int i=0; i<2000; i++) {
            var read = new ToolRequest(scope.sessionEpoch(),"q"+i,"catalog",null,null,null,null,100000,0,0,new JsonObject());
            assert pipeline.submit(read,11).accepted();
            var denied = new ToolRequest(scope.sessionEpoch(),"d"+i,paid.op(),null,null,null,null,100000,0,0,paid.args());
            assert pipeline.submit(denied,11).error()==BUDGET_LIMIT;
        }
        long saving = System.nanoTime();
        var save = ledger.save();
        int length = save.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
        assert ledger.size()==3+IdempotencyLedger.MAX_DETAILS && length < 150000;
        System.out.printf("4000 temporary receipts: %d rows, %d JSON bytes, run %.1f ms, save %.1f ms%n",
                ledger.size(),length,(saving-start)/1e6,(System.nanoTime()-saving)/1e6);
        var rotated = IdempotencyLedger.restore(save);
        rotated.expire(scope,12,true,lease -> { throw new AssertionError(); });
        assert rotated.size()==3 && rotated.needsReview(scope,"uncertain");
        var restored = IdempotencyLedger.restore(JsonParser.parseString(save.toString()).getAsJsonObject());
        restored.expire(scope,1211,false,lease -> { throw new AssertionError(); });
        assert restored.size()==3 && restored.needsReview(scope,"uncertain");
        var restart = new ToolPipeline(registry, GovernanceSnapshot::defaults, auth, new Port(), e -> false, restored, fake, fake);
        assert restart.submit(paid,1212).error()==NOT_AVAILABLE && fake.charges==1;
        assert restart.submit(write,1212).error()==NOT_AVAILABLE;
        assert restart.submit(request(auth,"uncertain"),1212).error()==PENDING_REVIEW;
        assert fake.executions==2;
    }

    public static void main(String[] args) throws Exception {
        if (!Wave4CoreTest.class.desiredAssertionStatus()) throw new IllegalStateException("Enable -ea");
        var registry = ToolRegistry.fromManifest(Wire.manifest());
        var fake = new Fake(registry);
        registry.register(fake);
        var auth = new SessionAuthManager();
        auth.setup(null);
        auth.claim(UUID.randomUUID(), "overworld", false);
        reads(registry,auth,new Fake(registry));
        transfers(registry,auth);
        var second = ToolRegistry.fromManifest(Wire.manifest());
        var payer = new Fake(second);
        second.register(payer);
        retention(second,auth,payer);
        var scope = auth.scopes();
        var ledger = new IdempotencyLedger();
        var pipeline = new ToolPipeline(registry, GovernanceSnapshot::defaults, auth, new Port(), e -> false, ledger, fake, fake);
        for (int i=0; i<3; i++) {
            fake.failedHeat = i==0;
            fake.oversized = i==1;
            fake.failedWrite = i==2;
            var r = request(auth, "fail"+i);
            var receipt = pipeline.submit(r, 10);
            assert !receipt.accepted() && receipt.error() == PENDING_REVIEW && ledger.needsReview(scope, r.requestId());
            assert pipeline.submit(r, 100).replay() && fake.releases == 0 && fake.executions == i+1 && fake.charges == 0;
        }
        fake.failedWrite = false;
        for (int i=0; i<600; i++) assert pipeline.submit(request(auth,"paid"+i), i+20).accepted();
        var save = ledger.save();
        var leases = save.getAsJsonArray("leases");
        assert leases.size() == 3;
        for (var item : leases) {
            var row = item.getAsJsonObject();
            assert string(row,"id").equals(string(row,"order_id"));
            assert string(row,"reservation_id").equals("ticket"+string(row,"id"));
        }
        assert save.toString().split("secret",-1).length - 1 == IdempotencyLedger.MAX_DETAILS;
        var restored = IdempotencyLedger.restore(save);
        var restart = new ToolPipeline(registry, GovernanceSnapshot::defaults, auth, new Port(), e -> false, restored, fake, fake);
        assert restored.needsReview(scope,"fail0") && restored.needsReview(scope,"fail1") && restored.needsReview(scope,"fail2");
        assert restart.submit(request(auth,"paid0"),700).error() == NOT_AVAILABLE;
        assert restart.submit(request(auth,"paid599"),700).replay();
        restored.expire(scope,4000,false,lease -> { throw new AssertionError(); });
        assert !restored.save().toString().contains("secret");
        assert restart.submit(request(auth,"paid599"),4000).error() == NOT_AVAILABLE && fake.charges == 600;
        var overview = new OverviewToolHandlers(registry);
        overview.reign(scope.queenEpoch());
        for (int i=0; i<30; i++) overview.deliver(new OverviewToolHandlers.Entry("ev"+i,"event","m1",1,1,50,4,false),100);
        var rows = new JsonArray();
        for (int i=0; i<60; i++) rows.add("secret".repeat(100));
        var data = new JsonObject();
        data.add("transfers",rows);
        var totals = new OverviewToolHandlers.Totals(1,0,100,0,0,1,0,100,0,0,false,0,2,0,0,6,0,data);
        var brief = new WakeBriefComposer().compose(scope,true,2,totals,overview);
        assert !brief.toString().contains("secret") && integer(object(brief,"balance"),"transfer_count") == 60;
        assert flag(brief,"gap") && flag(brief,"truncated") && brief.getAsJsonArray("new_entries").size() <= 4;
        assert brief.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8).length <= WakeBriefComposer.MAX_BYTES;
        System.out.println("Wave4CoreTest PASS: heat, oversized UTF-8, settlement, pending owners, 600 receipts, wake");
    }
}
