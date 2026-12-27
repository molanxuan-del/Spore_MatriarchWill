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

    public static void main(String[] args) throws Exception {
        if (!Wave4CoreTest.class.desiredAssertionStatus()) throw new IllegalStateException("Enable -ea");
        var registry = ToolRegistry.fromManifest(Wire.manifest());
        var fake = new Fake(registry);
        registry.register(fake);
        var auth = new SessionAuthManager();
        auth.setup(null);
        auth.claim(UUID.randomUUID(), "overworld", false);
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
