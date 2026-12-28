package dev.matriarchwill.economy;

import com.google.gson.JsonObject;
import dev.matriarchwill.api.EconomyService;
import dev.matriarchwill.mind.SupplyNetwork;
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
        public Income { require(tick >= -1 && fraction >= 0 && fraction < 12*FIXED_SCALE); }
    }
    public record PriorReview(List<Hold> holds,long unresolvedB,long unresolvedE) {
        public PriorReview { holds=List.copyOf(holds); }
    }
    private final List<PriorReview> archived=new ArrayList<>();
    public record State(long vault, long energy, long lastTick, long serial, List<Hold> holds,
                        Map<String,Income> sources, UpkeepTracker.State upkeep, Map<String,Long> recycling,
                        long unresolvedB, long unresolvedE, long cradleRemainder,
                        long lastRefundedB, long lastFreedEnergy, Tribute lastTribute, List<PriorReview> archived) {
        public State(long vault,long energy,long lastTick,long serial,List<Hold> holds,Map<String,Income> sources,
                     UpkeepTracker.State upkeep,Map<String,Long> recycling,long unresolvedB,long unresolvedE,
                     long cradleRemainder,long lastRefundedB,long lastFreedEnergy,Tribute lastTribute) {
            this(vault,energy,lastTick,serial,holds,sources,upkeep,recycling,unresolvedB,unresolvedE,cradleRemainder,
                    lastRefundedB,lastFreedEnergy,lastTribute,List.of());
        }
        public State { archived=archived==null ? List.of() : List.copyOf(archived); holds = List.copyOf(holds); sources = Map.copyOf(sources); recycling = Map.copyOf(recycling); }
    }
    public record Tribute(long tick, long gross, long credited, long loss, String mode, int hops) {
        public Tribute { require(tick>=0 && gross==FIXED_SCALE && loss>=0 && credited>=0 && gross-loss==credited
                && ("direct".equals(mode) || "relay".equals(mode)) && hops>=0); }
        public JsonObject json() {
            var row=new JsonObject();
            row.addProperty("tick",encodeTick(tick));
            row.addProperty("local_debited_b",encodeFixed(gross));
            row.addProperty("vault_credited_b",encodeFixed(credited));
            row.addProperty("distance_loss_b",encodeFixed(loss));
            row.addProperty("route_mode",mode);
            row.addProperty("relay_hops",hops);
            return row;
        }
    }
    private Tribute lastTribute;
    private LongSupplier inbound = () -> 0;
    private Supplier<JsonObject> logistics=JsonObject::new;
    private BiFunction<String,GovernanceSnapshot,SupplyNetwork.Route> incomeRoute;
    private final GovernanceProvider config;
    private final ToolRegistry registry;
    private final Map<String,Income> sources = new HashMap<>();
    private final Map<String,Hold> holds = new HashMap<>();
    private final Map<Key,BudgetReservation> requests = new HashMap<>();
    private final UpkeepTracker upkeep = new UpkeepTracker();
    private final RecycleGuard recycling = new RecycleGuard();
    private long vault, energy, heldB, heldE, cap, energyCap, serial, lastTick = -1;
    private int minds, cradles, towers, eligible;
    private long cradleRemainder, refunded, freed;
    private final SortedSet<String> onlineCradles = new TreeSet<>();
    private final Map<String,Integer> sustained = new LinkedHashMap<>();
    private record OrganDebit(Set<String> refs,long base) {}
    private final Map<String,OrganDebit> organDebits = new HashMap<>();
    private IntSupplier activeHatches = () -> 0;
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
            archived.addAll(saved.archived());
            vault = saved.vault();
            energy = saved.energy();
            serial = saved.serial();
            lastTick = saved.lastTick();
            require(vault >= 0 && energy >= 0 && serial >= 0);
            require(saved.cradleRemainder >= 0 && saved.cradleRemainder < 1200);
            cradleRemainder = saved.cradleRemainder;
            require(saved.lastRefundedB>=0 && saved.lastFreedEnergy>=0);
            lastTribute=saved.lastTribute;
            refunded=saved.lastRefundedB;
            freed=saved.lastFreedEnergy;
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
            upkeep.save(),recycling.save(),unresolvedB,unresolvedE,cradleRemainder,refunded,freed,lastTribute,archived); }
    public boolean holds(BudgetReservation ticket) { return lookup(ticket) != null; }
    public long capacityB() { return cap; }
    public long capacityE() { return energyCap; }
    public long biomass() { return vault; }
    public long energy() { return energy; }
    public long availableB() { return vault - heldB; }
    public long availableE() { return energy - heldE; }
    /** Incoming shipments have priority over new credits. Outgoing reservations remain unspendable. */
    public long space() { return Math.max(0,Math.max(0,cap-vault)-inbound.getAsLong()); }
    public boolean acceptInbound(long amount) {
        if (amount < 0 || amount>inbound.getAsLong() || amount>Math.max(0,cap-vault)) return false;
        vault+=amount;
        return true;
    }
    public void logistics(LongSupplier pending, Supplier<JsonObject> summary) {
        inbound=Objects.requireNonNull(pending);
        logistics=Objects.requireNonNull(summary);
    }
    public void incomeRoute(BiFunction<String,GovernanceSnapshot,SupplyNetwork.Route> router) {
        incomeRoute=Objects.requireNonNull(router);
    }
    public Optional<Tribute> lastTribute() { return Optional.ofNullable(lastTribute); }
    public UpkeepTracker upkeep() { return upkeep; }
    public RecycleGuard recycling() { return recycling; }
    public void towers(int active) { require(active >= 0); towers = active; }
    public void telemetry(IntSupplier queue, Supplier<Float> reading, BooleanSupplier hot) {
        queueSize = queue;
        heat = reading;
        opening = hot;
    }
    public void hatchTelemetry(IntSupplier active) { activeHatches = Objects.requireNonNull(active); }
    public int onlineCradles() { return onlineCradles.size(); }
    public int sustainedCradles() { return cradles; }
    public boolean sustained(String ref) { return sustained.containsKey(ref); }
    public int maxHatchSlots() { return config.current().hatchSlots(minds,cradles); }

    /** Losing a paid facility frees its slot immediately. A replacement first pays on the next START. */
    public void cradle(String ref, boolean online) {
        id(ref);
        if (online) {
            if (onlineCradles.add(ref)) eligible++;
        } else if (onlineCradles.remove(ref)) {
            eligible--;
            if (sustained.remove(ref) != null) cradles--;
        }
    }
    public JsonObject productionTelemetry() {
        var g = config.current();
        var out = new JsonObject();
        out.addProperty("active_hatch_slots",activeHatches.getAsInt());
        out.addProperty("max_hatch_slots",g.hatchSlots(minds,cradles));
        out.addProperty("active_cradles",cradles);
        out.addProperty("suspended_cradles",Math.max(0,eligible-cradles));
        out.addProperty("cradle_energy_upkeep_per_min",encodeFixed(cradles*toFixed(g.cradleEnergyUpkeepPerMin())));
        out.addProperty("refunded_b",encodeFixed(refunded));
        out.addProperty("freed_energy_upkeep_per_min",encodeFixed(freed));
        return out;
    }
    public void cooling(Supplier<JsonObject> status) { cooling = Objects.requireNonNull(status); }
    public int slots(GovernanceSnapshot g) {
        return g.directSlots(minds,towers);
    }
    public boolean enroll(String ref, UpkeepTracker.Member member) {
        return upkeep.enroll(ref, member, config.current(), b -> spend(b, 0));
    }
    public long recycle(String ref, boolean nativeSalvage) {
        var g=config.current();
        double ratio=Math.min(0.60,Math.min(g.recycleRefundCap(),g.cradleRecycleRefundRatio()));
        long credit = Math.min(space(), recycling.claim(ref,nativeSalvage,ratio));
        vault += credit;
        return credit;
    }
    /** A successful world insertion alone never establishes a refund right. Settle the ticket first. */
    public void stageOrgans(BudgetReservation ticket, Set<String> refs, long base) {
        if (base==0) return;
        var h=lookup(ticket);
        require(h!=null && !h.settled && base>0 && !refs.isEmpty() && base<=h.b/refs.size());
        for (String ref : refs) id(ref);
        require(organDebits.putIfAbsent(ticket.reservationId(),new OrganDebit(Set.copyOf(refs),base))==null);
    }
    public void newReign() { resetForNewReign(config.current()); }
    public void resetForNewReign(GovernanceSnapshot g) {
        if (!holds.isEmpty() || unresolvedB!=0 || unresolvedE!=0)
            archived.add(new PriorReview(List.copyOf(holds.values()),unresolvedB,unresolvedE));
        holds.clear();
        requests.clear();
        organDebits.clear();
        sources.clear();
        upkeep.reset();
        sustained.clear();
        onlineCradles.clear();
        minds=cradles=towers=eligible=0;
        heldB=heldE=unresolvedB=unresolvedE=cradleRemainder=0;
        lastTick=-1;
        capacities(g);
        vault=toFixed(g.vaultInitialB());
        energy=toFixed(g.energyInitial());
        recycling.newReign();
        refunded=freed=0;
        lastTribute=null;
    }
    public void recycledOrgan(String ref, boolean wasSustained) {
        var g=config.current();
        refunded=recycle(ref,false);
        freed=wasSustained ? toFixed(g.cradleEnergyUpkeepPerMin()) : 0;
        cradle(ref,false);
    }
    private void capacities(GovernanceSnapshot g) {
        cap = scaled(g.vaultBaseCapB(),g.vaultPerMindCapB());
        energyCap = scaled(g.energyBaseCap(),g.energyPerMindCap());
    }
    private long scaled(double base,double perMind) {
        long b=toFixed(base), m=toFixed(perMind);
        return m>0 && minds>(Long.MAX_VALUE-b)/m ? Long.MAX_VALUE : b+m*minds;
    }
    private long energyRate(GovernanceSnapshot g) {
        return toFixed(g.energyBaseRegenPerSec()+minds*g.energyPerMindRegenPerSec());
    }
    @Override public void advance(long now, int onlineMinds, int activeCradles) {
        require(now >= 0 && onlineMinds >= 0 && activeCradles >= 0);
        if (now <= lastTick) return;
        lastTick = now;
        minds = onlineMinds;
        eligible = activeCradles;
        var g = config.current();
        capacities(g);
        vault += Math.min(space(), toFixed(g.queenPassiveBPerMin()) / 1200);
        energy += Math.min(Math.max(0, energyCap - energy), energyRate(g) / 20);
        long cost = toFixed(g.cradleEnergyUpkeepPerMin());
        long available = Math.min(availableE(),Long.MAX_VALUE/1200) * 1200;
        cradles = cost == 0 ? eligible
                : (int)Math.min(eligible,Math.max(0,available-cradleRemainder)/cost);
        long total = cradleRemainder + cradles*cost;
        energy -= total/1200;
        cradleRemainder = total%1200;
        sustained.clear();
        for (String ref : onlineCradles) {
            if (sustained.size() >= cradles) break;
            sustained.put(ref,sustained.size()+1);
        }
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
        Integer rank = sustained.get(ref);
        if (!mind && rank == null) return false;
        int period = mind ? 6 : Math.toIntExact(12*FIXED_SCALE);
        int step = mind ? Math.min(period,g.mindTributeBPerMin()) : Math.toIntExact(toFixed(
                rank <= 3 ? g.cradleTributeTier1BPerMin() : rank <= 6 ? g.cradleTributeTier2BPerMin()
                        : g.cradleTributeTier3BPerMin()));
        int part = previous.fraction + step;
        sources.put(source, new Income(tick, part % period, receipt));
        if (part < period || incomeRoute==null) return false;
        var route=incomeRoute.apply(ref,g);
        long loss=route.loss(FIXED_SCALE), net=FIXED_SCALE-loss;
        if (space()<net || !debitLocalPoint.getAsBoolean()) return false;
        vault += net;
        lastTribute=new Tribute(tick,FIXED_SCALE,net,loss,route.mode(),route.relayNodeRefs().size());
        return true;
    }
    @Override public void recordNaturalIncome(String receipt, IncomeSource kind, String ref, int gain, long tick) {
        // A notification is not a debit receipt. Only tribute(..., takePoint) may mint a credit.
        throw new ProtocolException(PublicError.CAPABILITY_UNAVAILABLE);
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
    /** An undrawn mutation claim is removed from the lab only after both balances accept it. */
    public boolean refundResearch(long b,long e) {
        if (b<0 || e<0 || b>space() || e>Math.max(0,energyCap-energy)) return false;
        vault+=b;
        energy+=e;
        return true;
    }
    /** Only the current, synchronously settled read can be reversed before the next command. */
    public boolean refundEnergy(long amount) {
        if (amount<=0 || amount>Math.max(0,energyCap-energy)) return false;
        energy+=amount;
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
    /** A cancelled legacy tail cannot be repriced. Keep only the still-owed product charges. */
    public void retainPending(BudgetReservation t,long b,long e) {
        var h=lookup(t);
        require(h!=null && b>=0 && e>=0 && b<=h.b && e<=h.e);
        unreserve(t,h.b-b,h.e-e);
    }
    @Override public void settle(BudgetReservation t, ToolOutcome out) {
        var h = lookup(t);
        if (h == null || h.settled) return;
        debit(t, out.chargedB(), out.chargedE());
        var placed=organDebits.remove(t.reservationId());
        if (placed!=null && out.accepted() && out.chargedB() >= placed.base*placed.refs.size())
            placed.refs.forEach(ref -> recycling.produced(ref,placed.base));
        h = lookup(t);
        holds.put(t.reservationId(), new Hold(h.key, t, h.b, h.e, true));
        if (!out.accepted() || (h.b == 0 && h.e == 0) || (Boolean.TRUE.equals(out.applied()) && out.error() == null)) release(t);
    }
    @Override public void release(BudgetReservation t) {
        var h = lookup(t);
        if (h == null) return;
        heldB -= h.b;
        heldE -= h.e;
        organDebits.remove(t.reservationId());
        holds.remove(t.reservationId());
        requests.remove(h.key);
    }
    public Totals totals(GovernanceSnapshot g) {
        Float current;
        boolean hot=false;
        try {
            current=heat.get();
            if (current==null || !Float.isFinite(current) || current<0) current=null;
            else hot=opening.getAsBoolean();
        } catch (RuntimeException | LinkageError unavailable) { current=null; }
        JsonObject telemetry;
        try { telemetry=cooling.get().deepCopy(); }
        catch (RuntimeException | LinkageError unavailable) { telemetry=new JsonObject(); }
        final var status=telemetry;
        status.addProperty("heat_readable",current!=null);
        if (current==null) {
            status.add("heat",com.google.gson.JsonNull.INSTANCE);
            status.add("heat_opening",com.google.gson.JsonNull.INSTANCE);
        }
        status.add("active_vent_state",status.get("vent_state"));
        var breakdown=status.get("cooling_breakdown");
        status.add("cooling_per_sec",breakdown!=null && breakdown.isJsonObject()
                ? breakdown.getAsJsonObject().get("total_per_sec") : null);
        logistics.get().entrySet().forEach(e -> status.add(e.getKey(),e.getValue()));
        if (lastTribute!=null) telemetry.add("last_tribute",lastTribute.json());
        productionTelemetry().entrySet().forEach(e -> status.add(e.getKey(),e.getValue()));
        return new Totals(vault, heldB, cap, toFixed(g.queenPassiveBPerMin()), upkeep.rate(g),
                energy, heldE, energyCap, energyRate(g), current == null ? 0 : current, hot,
                upkeep.used(), slots(g), minds, cradles,
                g.hatchSlots(minds,cradles), queueSize.getAsInt(), telemetry);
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

    /** Local read-only spectator projection of online Cradles, upkeep and tribute tier. */
    public com.google.gson.JsonArray spectatorCradles(GovernanceSnapshot g) {
        var out = new com.google.gson.JsonArray();
        int idx = 0;
        for (String ref : onlineCradles) {
            idx++;
            boolean active = sustained.containsKey(ref);
            int tier = active ? sustained.get(ref) : 0;
            double tribute = !active ? 0.0
                    : tier == 1 ? g.cradleTributeTier1BPerMin()
                    : tier == 2 ? g.cradleTributeTier2BPerMin()
                    : g.cradleTributeTier3BPerMin();
            var row = new JsonObject();
            row.addProperty("unit_ref", ref);
            row.addProperty("order_index", idx);
            row.addProperty("active", active);
            row.addProperty("tribute_tier", tier);
            row.addProperty("tribute_b_per_min", tribute);
            row.addProperty("energy_upkeep_per_min", active ? g.cradleEnergyUpkeepPerMin() : 0.0);
            out.add(row);
        }
        return out;
    }
}
