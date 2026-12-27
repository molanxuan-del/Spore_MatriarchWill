package dev.matriarchwill.core;

import com.google.gson.*;
import dev.matriarchwill.api.*;
import dev.matriarchwill.config.GovernanceSnapshot;
import dev.matriarchwill.core.Envelope.*;
import dev.matriarchwill.forge.*;
import dev.matriarchwill.registry.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import static dev.matriarchwill.core.Protocol.*;
import static dev.matriarchwill.core.Protocol.PublicError.*;

public final class LaneACoreTest {
    private LaneACoreTest() {}
    public static void main(String[] args) throws Exception {
        if (!LaneACoreTest.class.desiredAssertionStatus()) throw new IllegalStateException("Enable -ea");
        pipeline();
        expiry();
        overview();
        rebirth(false);
        rebirth(true);
        fileBridge();
        System.out.println("LaneACoreTest PASS");
    }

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
        final List<String> log = new ArrayList<>();
        boolean hot, crash, deny, funds = true, permission = true;
        int charges;
        Fake(ToolRegistry registry) { spec = registry.spec("manage_direct").orElseThrow(); }
        public ToolSpec spec() { return spec; }
        public List<QueenToolHandler> handlers() { return List.of(); }
        public void advance(long now, int minds, int cradles) { log.add("advance"); }
        public void recordNaturalIncome(String receipt, IncomeSource source, String ref, int points, long now) {}
        public boolean capable(ToolContext ctx) { log.add("capability"); return !deny; }
        public boolean canReplay(ToolContext ctx, ToolResult result) { return permission; }
        public ToolQuote quote(ToolContext ctx, JsonObject args) {
            log.add("quote");
            return new ToolQuote(2, 3, 1, ctx.request().expiresTick(), null, new JsonObject());
        }
        public BudgetReservation reserve(ToolContext ctx, ToolQuote q) {
            log.add("reserve");
            return funds ? new BudgetReservation("ticket", ctx.request().requestId(), 2, 3, q.expiresTick()) : null;
        }
        public boolean heatFits(ToolContext ctx, float heat) { log.add("probe"); return !hot; }
        public boolean applyHeat(ToolContext ctx, float heat) { log.add("heat"); return true; }
        public ToolOutcome execute(ToolContext ctx, JsonObject args, BudgetReservation reservation) {
            log.add("execute");
            if (crash) throw new IllegalStateException("private error");
            return new ToolOutcome(true, null, null, null, null, 2, 3, 1, null, new JsonObject(), parse("{\"private\":true}"));
        }
        public void settle(BudgetReservation hold, ToolOutcome outcome) { charges++; log.add("settle"); }
        public void release(BudgetReservation hold) { log.add("release"); }
    }

    private static ToolRequest paid(SessionAuthManager auth, String id, int rev, long cap) {
        return new ToolRequest(auth.scopes().sessionEpoch(), id, "manage_direct", "orderA", rev, 2L, 30L,
                50, cap, cap, parse("{\"action\":\"assign_direct\",\"unit_ref\":\"u1\"}"));
    }

    private static ToolRequest free(SessionAuthManager auth, String id, String op, String args) {
        return new ToolRequest(auth.scopes().sessionEpoch(), id, op, null, null, null, null, 100000, 0, 0, parse(args));
    }

    private static void pipeline() throws Exception {
        var registry = ToolRegistry.fromManifest(Wire.manifest());
        var fake = new Fake(registry);
        registry.register(fake);
        var port = new Port();
        var ledger = new IdempotencyLedger();
        var auth = new SessionAuthManager();
        var p = new ToolPipeline(registry, GovernanceSnapshot::defaults, auth, port, e -> false, ledger, fake, fake);
        var old = paid(auth, "old", 0, 4);
        assert p.submit(old, 2).error() == NOT_AVAILABLE;
        auth.setup(null);
        var uuid = UUID.randomUUID();
        auth.claim(uuid, "overworld", false);
        assert p.submit(old, 2).error() == INVALID_REQUEST;
        assert p.submit("invalid", "{\"schema\":1,\"schema\":1}".getBytes(StandardCharsets.UTF_8), 2).error() == INVALID_REQUEST;
        assert p.submit(free(auth,"bad","manage_direct","{\"action\":\"assign_direct\"}"), 2).error() == INVALID_REQUEST;
        assert p.submit(free(auth,"badAxis","bombard_point",
                "{\"shooters\":[\"u\"],\"aim\":{\"kind\":\"XZ\",\"x\":1,\"z\":2,\"y\":3},\"max_rounds\":1}"), 2).error() == INVALID_REQUEST;
        assert p.submit(paid(auth, "early", 0, 4), 1).error() == NOT_AVAILABLE;
        assert p.submit(paid(auth, "late", 0, 4), 30).error() == NOT_AVAILABLE;
        assert fake.log.isEmpty();
        // No camera handler was installed. Authorization precedes renderer status on the real assembly.
        assert p.submit(free(auth, "render", "capture_image", "{\"unit_ref\":\"u\"}"), 2).error() == CAPABILITY_UNAVAILABLE;
        fake.deny = true;
        assert p.submit(paid(auth, "denied", 0, 4), 2).error() == CAPABILITY_UNAVAILABLE;
        fake.deny = false;
        assert p.submit(paid(auth, "cap", 0, 2), 2).error() == BUDGET_LIMIT;
        assert !fake.log.contains("reserve");
        fake.funds = false;
        assert p.submit(paid(auth, "empty", 0, 4), 2).error() == BUDGET_LIMIT;
        fake.funds = true;
        fake.hot = true;
        fake.log.clear();
        assert p.submit(paid(auth, "hot", 0, 4), 2).error() == HEAT_LIMIT;
        assert fake.log.equals(List.of("capability", "quote", "reserve", "probe", "release"));
        fake.hot = false;
        fake.log.clear();
        var r = paid(auth, "first", 0, 4);
        var receipt = p.submit(r, 2);
        assert receipt.accepted() && receipt.rev() == 1 && receipt.deliveredTick() == null && receipt.applied() == null;
        assert fake.log.equals(List.of("capability","quote","reserve","probe","execute","heat","settle"));
        assert fake.charges == 1;
        var replay = p.submit(r, 100);
        assert replay.replay() && replay.chargedE() == 3 && replay.receivedTick() == 2 && fake.charges == 1;
        fake.permission = false;
        assert p.submit(r, 100).error() == NOT_AVAILABLE;
        fake.permission = true;
        assert p.submit(paid(auth,"first",0,5), 3).error() == INVALID_REQUEST;
        assert p.submit(paid(auth,"stale",0,5), 3).error() == STALE_ORDER;
        assert fake.log.get(fake.log.size()-1).equals("release") && fake.charges == 1;
        fake.crash = true;
        assert p.submit(paid(auth,"crash",1,5), 3).error() == PENDING_REVIEW;
        assert ledger.needsReview(auth.scopes(),"orderA") && !fake.log.get(fake.log.size()-1).equals("release");
        assert p.submit(paid(auth,"blocked",1,5), 3).error() == PENDING_REVIEW;
        var restored = SessionAuthManager.restore(auth.save());
        assert !restored.active() && !restored.claim(UUID.randomUUID(),"overworld",false);
        assert restored.claim(uuid,"overworld",false);
        var persisted = IdempotencyLedger.restore(ledger.save());
        var restart = new ToolPipeline(registry, GovernanceSnapshot::defaults, restored, port, e -> false, persisted, fake, fake);
        assert restart.submit(r, 4).error() == INVALID_REQUEST;
        assert restart.submit(paid(restored,"first",0,4), 4).replay() && fake.charges == 1;
        assert persisted.needsReview(restored.scopes(),"orderA");
        var denied = new AtomicBoolean();
        var thread = new Thread(() -> {
            try { p.submit(r, 2); } catch (IllegalStateException expected) { denied.set(true); }
        });
        thread.start();
        thread.join();
        assert denied.get();
        System.out.println("10 gates, main thread, replay/alias collision, restart, stale_order, heat, ambiguity OK");
    }

    private static Path world() throws Exception {
        var work = Files.createDirectories(Path.of("build-work","lane-a"));
        return Files.createTempDirectory(work, "world-");
    }

    private static void expiry() throws Exception {
        var auth = new SessionAuthManager();
        auth.setup(null);
        auth.claim(UUID.randomUUID(), "overworld", false);
        var log = new ArrayList<String>();
        var ledger = new IdempotencyLedger();
        var request = paid(auth, "deferred", 0, 4);
        var outcome = new ToolOutcome(true,null,null,null,1,0,0,0,null,new JsonObject(),new JsonObject());
        var hold = new BudgetReservation("ticket","deferred",2,3,40);
        ledger.track(auth.scopes(), request, outcome, hold);
        var restored = IdempotencyLedger.restore(ledger.save());
        restored.expire(auth.scopes(), 29, false, lease -> { throw new AssertionError(); });
        restored.awaitingEntity(auth.scopes(), "orderA");
        restored.expire(auth.scopes(), 30, false, lease -> { throw new AssertionError(); });
        restored.verified(auth.scopes(), "orderA");
        restored.expire(auth.scopes(), 31, false, lease -> log.add(lease.hold().reservationId()));
        restored.expire(auth.scopes(), 32, false, lease -> { throw new AssertionError(); });
        assert log.equals(List.of("ticket"));
        restored.track(auth.scopes(), request, outcome, hold);
        restored.expire(auth.scopes(), 4, true, lease -> log.add(lease.order()));
        assert log.equals(List.of("ticket","orderA"));
        System.out.println("Deferred expiry, pending verification, revocation and no duplicate release OK");
    }

    private static void overview() throws Exception {
        try (var driver = new CoreDriver(world(), false, false)) {
            var core = driver.core();
            var auth = core.auth();
            var p = core.pipeline();
            var index = core.overview();
            for (int i = 0; i < 3; ++i)
                index.deliver(new OverviewToolHandlers.Entry("ev"+i, "event", "m1", 1, 1, 50, 4, false), 2);
            var result = p.submit(free(auth,"cat","catalog","{\"limit\":1}"), 1);
            var catalog = result.publicResult();
            assert result.chargedE() == 0 && flag(catalog, "gap") && integer(catalog, "total") == 2;
            assert catalog.getAsJsonArray("entries").get(0).getAsJsonObject().size() == 8;
            var more = p.submit(free(auth,"next","catalog","{\"cursor\":\""+string(catalog,"next_cursor")+"\"}"), 1);
            assert more.publicResult().getAsJsonArray("entries").size() == 1;
            assert p.submit(free(auth,"no","balance","{\"extra\":1}"), 1).error() == INVALID_REQUEST;
            assert p.submit(free(auth,"no2","catalog","{\"kinds\":[\"event\",\"event\"]}"), 1).error() == INVALID_REQUEST;
            assert p.submit(free(auth,"no3","schedule_wakeup","{\"action\":\"set\"}"), 1).error() == INVALID_REQUEST;
            assert p.submit(free(auth,"no4","catalog","{\"limit\":51}"), 1).error() == INVALID_REQUEST;
            var balance = p.submit(free(auth,"money","balance","{}"),1).publicResult();
            assert amount(balance,"energy") == 18 * FIXED_SCALE && integer(balance,"direct_free") == 2;
            String set = "{\"action\":\"set\",\"wake_tick\":\"3\",\"reason\":\"PRIVATE\",\"hypotheses\":[{\"text\":\"SECRET\"}]}";
            var plan = p.submit(free(auth,"set","schedule_wakeup",set),1);
            assert !plan.toPublicJson().toString().contains("SECRET") && plan.privateResult().toString().contains("SECRET");
            assert flag(p.submit(free(auth,"same","schedule_wakeup",set),1).publicResult(),"coalesced");
            var wake = new WakeBriefComposer();
            var first = wake.compose(auth.scopes(),true,1,core.balance(),index);
            assert first.equals(wake.compose(auth.scopes(),true,2,core.balance(),index));
            var due = wake.compose(auth.scopes(),true,3,core.balance(),index);
            assert due.toString().contains("scheduled") && !due.toString().contains("SECRET") && !due.toString().contains("PRIVATE");
            assert due.equals(wake.compose(auth.scopes(),true,4,core.balance(),index));
            var low = new OverviewToolHandlers.Totals(0,0,100,0,0,0,0,100,0,0,false,0,2,0,0,6,0);
            var warning = wake.compose(auth.scopes(),true,5,low,index);
            assert warning.getAsJsonArray("reasons").contains(new JsonPrimitive("low_balance"));
            assert warning.equals(wake.compose(auth.scopes(),true,6,low,index));
            var privatePlan = p.submit(free(auth,"read","schedule_wakeup","{\"action\":\"read\"}"),4).privateResult();
            assert privatePlan.toString().contains("SECRET") && string(privatePlan,"reason").equals("PRIVATE");
            assert !p.submit(free(auth,"cancel","schedule_wakeup","{\"action\":\"cancel\"}"),4).privateResult().toString().contains("SECRET");
            core.start(5);
            for (int i=0; i<8; i++) {
                var req = free(auth,"q"+i,"balance","{}");
                assert core.accept(req.requestId(),req.toJson().toString().getBytes(StandardCharsets.UTF_8)).accepted();
            }
            assert !core.hasCapacity();
            core.end();
            System.out.println("catalog gap/page, aggregate balance, private schedule, timer/low-balance coalescing, START cap 8 OK");
        }
    }

    private static void rebirth(boolean inherit) throws Exception {
        try (var driver = new CoreDriver(world(), true, inherit)) {
            var auth = driver.core().auth();
            assert auth.reignMode().equals("waiting_matriarch");
            driver.step();
            driver.birth();
            var old = auth.scopes();
            var request = free(auth,"memo","schedule_wakeup","{\"action\":\"set\",\"wake_tick\":\"1000\"}");
            assert driver.core().pipeline().submit(request,2).accepted();
            auth.pause();
            assert !auth.active();
            auth.resume();
            driver.death();
            assert !auth.active();
            driver.birth();
            assert auth.active() && !auth.scopes().queenEpoch().equals(old.queenEpoch());
            assert driver.core().overview().savePlan().size() == 0;
            assert auth.memoryPolicy().equals(inherit ? "inherit" : "reset");
            assert driver.core().pipeline().submit(request,3).error() == INVALID_REQUEST;
            auth.revoke();
            assert auth.requiresSetup() && !auth.active();
            System.out.println("reign_" + auth.memoryPolicy() + " waiting, claim, pause/resume, death, isolation, revoke OK");
        }
    }

    private static void await(CoreDriver driver, java.util.function.BooleanSupplier condition) throws Exception {
        for (int i = 0; i < 300; i++) {
            driver.step();
            Thread.sleep(10);
            if (condition.getAsBoolean()) return;
        }
        throw new AssertionError("File bridge timeout");
    }

    private static void fileBridge() throws Exception {
        Path world = world();
        try (var driver = new CoreDriver(world,false,false)) {
            Path root = world.resolve("matriarchwill");
            Path header = root.resolve("session.json");
            await(driver, () -> Files.exists(header));
            var session = parse(Files.readAllBytes(header));
            assert string(session,"tools_manifest_sha256").equals(Wire.digest(Wire.manifest()));
            Path dir = root.resolve(string(session,"session_epoch"));
            for (String name : List.of("inbox","outbox","received","images","state.json","desk.json","wake.json"))
                assert Files.exists(dir.resolve(name));
            var request = free(driver.core().auth(),"req1","balance","{}");
            var tmp = dir.resolve("inbox/req1.tmp");
            var inbox = dir.resolve("inbox/req1.json");
            var received = dir.resolve("received/req1.json");
            var out = dir.resolve("outbox/req1.json");
            Files.writeString(tmp,request.toJson().toString());
            driver.step();
            Thread.sleep(60);
            assert !Files.exists(out) && !Files.exists(received);
            Files.move(tmp,inbox,StandardCopyOption.ATOMIC_MOVE);
            await(driver,() -> Files.exists(out));
            assert Files.exists(received) && !Files.exists(inbox);
            assert ToolResult.parse(Files.readAllBytes(out)).accepted();
            Files.move(out,dir.resolve("first.json"),StandardCopyOption.ATOMIC_MOVE);
            Files.writeString(tmp,request.toJson().toString());
            Files.move(tmp,inbox,StandardCopyOption.ATOMIC_MOVE);
            await(driver,() -> Files.exists(out));
            assert ToolResult.parse(Files.readAllBytes(out)).replay();
            Files.writeString(tmp,"{\"schema\":1,\"schema\":1}");
            Files.move(tmp,dir.resolve("inbox/bad.json"),StandardCopyOption.ATOMIC_MOVE);
            Path bad = dir.resolve("outbox/bad.json");
            await(driver,() -> Files.exists(bad));
            assert ToolResult.parse(Files.readAllBytes(bad)).error() == INVALID_REQUEST;
            assert !Files.readString(dir.resolve("desk.json")).contains("private");
            System.out.println("CoreDriver real inbox atomic claim, receipt, replay, malformed JSON, desk OK");
        }
    }
}
