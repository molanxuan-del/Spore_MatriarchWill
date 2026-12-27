package dev.matriarchwill.economy;

import com.google.gson.JsonObject;
import dev.matriarchwill.api.EconomyService;
import dev.matriarchwill.config.GovernanceSnapshot;
import dev.matriarchwill.core.Envelope.*;
import dev.matriarchwill.core.OverviewToolHandlers.Totals;
import dev.matriarchwill.registry.*;
import java.util.*;
import java.util.function.*;
import static dev.matriarchwill.config.GovernanceSnapshot.toFixed;
import static dev.matriarchwill.core.Protocol.*;

/** Main thread. Construct once per world, restore the saved state before the first START. */
public final class QueenLedger implements EconomyService {
    public record Key(String world, String reign, String request) {
        public static Key of(ToolContext c) {
            return new Key(c.scopes().worldKey(), c.scopes().queenEpoch(), c.request().requestId());
        }
    }
    public record Hold(Key key, BudgetReservation ticket, long b, long e, boolean settled) {}
    public record Income(long tick, int fraction, String receipt) {
        public Income { require(tick >= -1 && fraction >= 0 && fraction < 12); }
    }
    public record State(long vault, long energy, long lastTick, long serial, List<Hold> holds,
                        Map<String,Income> sources, UpkeepTracker.State upkeep, Map<String,Long> recycling,
                        long unresolvedB, long unresolvedE) {
        public State { holds = List.copyOf(holds); sources = Map.copyOf(sources); recycling = Map.copyOf(recycling); }
    }
    private final GovernanceProvider config;
    private final ToolRegistry registry;
    private final Map<String,Income> sources = new HashMap<>();
    private final Map<String,Hold> holds = new HashMap<>();
    private final Map<Key,BudgetReservation> requests = new HashMap<>();
    private final UpkeepTracker upkeep = new UpkeepTracker();
    private final RecycleGuard recycling = new RecycleGuard();
    private long vault, energy, heldB, heldE, cap, energyCap, serial, lastTick = -1;
    private int minds, cradles, towers;
    private long unresolvedB, unresolvedE;
    private IntSupplier queueSize = () -> 0;
    private Supplier<JsonObject> cooling = JsonObject::new;
    private Supplier<Float> heat = () -> null;
    private BooleanSupplier opening = () -> false;

    public QueenLedger(ToolRegistry registry, GovernanceProvider config) { this(registry, config, null); }
    public QueenLedger(ToolRegistry registry, GovernanceProvider config, State saved) {
        this.registry = registry;
        this.config = config;
        var g = config.current();
        capacities(g);
        if (saved == null) {
            vault = toFixed(g.vaultInitialB());
            energy = toFixed(g.energyInitial());
        } else {
            vault = saved.vault();
            energy = saved.energy();
            serial = saved.serial();
            lastTick = saved.lastTick();
            require(vault >= 0 && energy >= 0 && serial >= 0);
            sources.putAll(saved.sources());
            upkeep.restore(saved.upkeep());
            recycling.restore(saved.recycling());
            require(saved.unresolvedB >= 0 && saved.unresolvedE >= 0);
            heldB = unresolvedB = saved.unresolvedB;
            heldE = unresolvedE = saved.unresolvedE;
            for (var h : saved.holds()) {
                require(h.b >= 0 && h.e >= 0 && h.b <= h.ticket.reservedB() && h.e <= h.ticket.reservedE());
                require(holds.putIfAbsent(h.ticket.reservationId(), h) == null);
                require(requests.putIfAbsent(h.key, h.ticket) == null);
                heldB = Math.addExact(heldB, h.b);
                heldE = Math.addExact(heldE, h.e);
            }
            require(heldB <= vault && heldE <= energy);
        }
    }
    public State save() { return new State(vault, energy, lastTick, serial, List.copyOf(holds.values()), sources,
            upkeep.save(),recycling.save(),unresolvedB,unresolvedE); }
    public boolean holds(BudgetReservation ticket) { return lookup(ticket) != null; }
    public long capacityB() { return cap; }
    public long capacityE() { return energyCap; }
    public long biomass() { return vault; }
    public long energy() { return energy; }
    public long availableB() { return vault - heldB; }
    public long availableE() { return energy - heldE; }
    public long space() { return Math.max(0, cap - vault); }
    public UpkeepTracker upkeep() { return upkeep; }
    public RecycleGuard recycling() { return recycling; }
    public void towers(int active) { require(active >= 0); towers = active; }
    public void telemetry(IntSupplier queue, Supplier<Float> reading, BooleanSupplier hot) {
        queueSize = queue;
        heat = reading;
        opening = hot;
    }
    public void cooling(Supplier<JsonObject> status) { cooling = Objects.requireNonNull(status); }
    public int slots(GovernanceSnapshot g) {
        return Math.toIntExact(g.directBaseSlots() + (long)minds*g.directPerMindSlots() + (long)towers*g.directPerTowerSlots());
    }
    public boolean enroll(String ref, UpkeepTracker.Member member) {
        return upkeep.enroll(ref, member, config.current(), b -> spend(b, 0));
    }
    public long recycle(String ref, boolean nativeSalvage) {
        long credit = Math.min(space(), recycling.claim(ref, nativeSalvage, config.current().recycleRefundCap()));
        vault += credit;
        return credit;
    }
    private void capacities(GovernanceSnapshot g) {
        cap = toFixed(g.vaultBaseCapB() + (double)minds * g.vaultPerMindCapB());
        energyCap = toFixed(g.energyBaseCap() + (double)minds * g.energyPerMindCap());
    }
    private long energyRate(GovernanceSnapshot g) {
        return toFixed(g.energyBaseRegenPerSec() + minds * g.energyPerMindRegenPerSec());
    }
    @Override public void advance(long now, int onlineMinds, int activeCradles) {
        require(now >= 0 && onlineMinds >= 0 && activeCradles >= 0);
        if (now <= lastTick) return;
        lastTick = now;
        minds = onlineMinds;
        cradles = activeCradles;
        var g = config.current();
        capacities(g);
        vault += Math.min(space(), toFixed(g.queenPassiveBPerMin()) / 1200);
        energy += Math.min(Math.max(0, energyCap - energy), energyRate(g) / 20);
        vault -= Math.min(availableB(), upkeep.next(g));
    }

    /** Whole native points. First point remains local. No debt accumulates when full. */
    public boolean tribute(IncomeSource kind, String ref, long tick, BooleanSupplier debitLocalPoint) {
        return tribute(kind,ref,tick,null,debitLocalPoint);
    }
    private boolean tribute(IncomeSource kind, String ref, long tick, String receipt, BooleanSupplier debitLocalPoint) {
        require(tick >= 0);
        String source = kind.name() + "/" + id(ref);
        var previous = sources.getOrDefault(source, new Income(-1, 0, null));
        if (previous.tick >= tick || receipt != null && receipt.equals(previous.receipt)) return false;
        var g = config.current();
        boolean mind = kind == IncomeSource.MIND;
        int period = mind ? 6 : 12;
        int part = previous.fraction + Math.min(period, mind ? g.mindTributeBPerMin() : g.cradleTributeBPerMin());
        sources.put(source, new Income(tick, part % period, receipt));
        if (part < period || space() < FIXED_SCALE || !debitLocalPoint.getAsBoolean()) return false;
        vault += FIXED_SCALE;
        return true;
    }
    @Override public void recordNaturalIncome(String receipt, IncomeSource kind, String ref, int gain, long tick) {
        if (gain == 1 && receipt != null && !receipt.isBlank()) tribute(kind, ref, tick, receipt, () -> true);
    }

    /** Reserve across native callbacks. An exception leaves the amount held for review. */
    public boolean nativeAction(long b, long e, BooleanSupplier action) {
        require(b >= 0 && e >= 0);
        if (b > availableB() || e > availableE()) return false;
        heldB += b;
        heldE += e;
        unresolvedB += b;
        unresolvedE += e;
        boolean added = action.getAsBoolean();
        unresolvedB -= b;
        unresolvedE -= e;
        heldB -= b;
        heldE -= e;
        if (added) require(spend(b,e));
        return added;
    }
    public boolean spend(long b, long e) {
        require(b >= 0 && e >= 0);
        if (b > availableB() || e > availableE()) return false;
        vault -= b;
        energy -= e;
        return true;
    }
    public boolean transferIn(long b) {
        require(b > 0);
        if (space() < b) return false;
        vault += b;
        return true;
    }
    @Override public BudgetReservation reserve(ToolContext ctx, ToolQuote q) {
        var k = Key.of(ctx);
        var prior = requests.get(k);
        if (prior != null) {
            require(prior.reservedB() == q.costB() && prior.reservedE() == q.costE());
            return prior;
        }
        long until = Math.min(ctx.request().expiresTick(), q.expiresTick());
        require(q.permitted() && ctx.nowTick() < until);
        if (q.costB() > Math.min(ctx.request().capB(), availableB()) ||
                q.costE() > Math.min(ctx.request().capE(), availableE())) throw new ProtocolException(PublicError.BUDGET_LIMIT);
        serial = Math.incrementExact(serial);
        var t = new BudgetReservation("b" + serial, k.request, q.costB(), q.costE(), until);
        requests.put(k, t);
        holds.put(t.reservationId(), new Hold(k, t, t.reservedB(), t.reservedE(), false));
        heldB += t.reservedB();
        heldE += t.reservedE();
        return t;
    }
    public boolean authorized(ToolContext ctx, BudgetReservation t) {
        if (t.reservedB() == 0 && t.reservedE() == 0)
            return t.requestId().equals(ctx.request().requestId()) && ctx.nowTick() < t.expiresTick();
        var h = holds.get(t.reservationId());
        return h != null && h.key.equals(Key.of(ctx)) && h.ticket.equals(t) && ctx.nowTick() < t.expiresTick();
    }
    private Hold lookup(BudgetReservation t) {
        var h = holds.get(t.reservationId());
        require(h == null || h.ticket.equals(t));
        return h;
    }
    /** Called once per proven partial delivery by the owning order state machine. */
    public void debit(BudgetReservation t, long b, long e) {
        var h = lookup(t);
        require(h != null && b >= 0 && e >= 0 && b <= h.b && e <= h.e);
        vault -= b;
        energy -= e;
        heldB -= b;
        heldE -= e;
        holds.put(t.reservationId(), new Hold(h.key, t, h.b-b, h.e-e, h.settled));
    }
    public void unreserve(BudgetReservation t, long b, long e) {
        var h = lookup(t);
        require(h != null && b >= 0 && e >= 0 && b <= h.b && e <= h.e);
        heldB -= b;
        heldE -= e;
        holds.put(t.reservationId(), new Hold(h.key, t, h.b-b, h.e-e, h.settled));
    }
    @Override public void settle(BudgetReservation t, ToolOutcome out) {
        var h = lookup(t);
        if (h == null || h.settled) return;
        debit(t, out.chargedB(), out.chargedE());
        h = lookup(t);
        holds.put(t.reservationId(), new Hold(h.key, t, h.b, h.e, true));
        if (!out.accepted() || (h.b == 0 && h.e == 0) || (Boolean.TRUE.equals(out.applied()) && out.error() == null)) release(t);
    }
    @Override public void release(BudgetReservation t) {
        var h = lookup(t);
        if (h == null) return;
        heldB -= h.b;
        heldE -= h.e;
        holds.remove(t.reservationId());
        requests.remove(h.key);
    }
    public Totals totals(GovernanceSnapshot g) {
        Float current = heat.get();
        return new Totals(vault, heldB, cap, toFixed(g.queenPassiveBPerMin()), upkeep.rate(g),
                energy, heldE, energyCap, energyRate(g), current == null ? 0 : current, opening.getAsBoolean(),
                upkeep.used(), slots(g), minds, cradles,
                Math.toIntExact(g.hatchBaseRate() + Math.min(cradles,g.hatchMaxCradles()) * (long)g.hatchPerCradle()),
                queueSize.getAsInt(), cooling.get());
    }
    public JsonObject balance(GovernanceSnapshot g) { return totals(g).json(); }
    @Override public List<QueenToolHandler> handlers() {
        return List.of(new QueenToolHandler() {
            public ToolSpec spec() { return registry.spec("balance").orElseThrow(); }
            public ToolQuote quote(ToolContext c, JsonObject a) { return ToolQuote.free(c.request().expiresTick()); }
            public ToolOutcome execute(ToolContext c, JsonObject a, BudgetReservation t) {
                var result = balance(c.governance());
                return new ToolOutcome(true,true,true,null,null,0,0,0,null,result,result);
            }
        });
    }
}
