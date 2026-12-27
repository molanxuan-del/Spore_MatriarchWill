package dev.matriarchwill.hatch;

import com.google.gson.*;
import dev.matriarchwill.api.*;
import dev.matriarchwill.core.Envelope.*;
import dev.matriarchwill.hatch.DeploymentQuoter.*;
import dev.matriarchwill.mind.MindNetworkManager;
import dev.matriarchwill.registry.*;
import java.util.*;
import java.util.function.Supplier;
import static dev.matriarchwill.core.Protocol.*;

/** Spawn callbacks run on the main thread. Unknown outcomes retain their original hold. */
public final class ProductionManager implements ProductionService, MindNetworkManager.Support {
    public interface Port {
        SpawnReceipt spawn(Plan plan, SpawnParams params);
        boolean bind(String product, String template, int version);
        /** Revalidate incarnation, current authority and life before a drop-free main-thread removal. */
        boolean discardOrgan(String ref);
        boolean heatFits(float delta);
        boolean heat(float delta);
    }
    /** Adapter must recheck the producer, protection and placement at the actual spawn tick. */
    public abstract static class AdapterPort implements Port {
        private final WorldBridgePort world;
        private final ModAdapter adapter;
        protected AdapterPort(WorldBridgePort world, ModAdapter adapter) { this.world=world; this.adapter=adapter; }
        public SpawnReceipt spawn(Plan plan, SpawnParams p) {
            world.requireMainThread();
            Object level = world.level(plan.site().dimension()).orElse(null);
            Object producer = world.entity(plan.site().producer()).orElse(null);
            if (level == null || producer == null || !world.isLoaded(level,plan.pos()) || !adapter.isAvailable()
                    || adapter.isProtectedBlock(level,plan.pos(),producer))
                return new SpawnReceipt(p.orderId(),p.line(),p.attempt(),false,null,false,List.of(),PublicError.NOT_AVAILABLE);
            return adapter.spawnControlledOrgan(level,plan.kind(),plan.pos(),p);
        }
    }
    private static final class Order {
        final Plan plan;
        final BudgetReservation ticket;
        final Set<Integer> started = new HashSet<>(), recorded = new HashSet<>();
        final Set<String> pending = new HashSet<>();
        int remaining;
        int added;
        Order(Plan p, BudgetReservation t) {
            plan=p; ticket=t; remaining=p.count();
        }
    }
    public record SavedOrder(Plan plan, BudgetReservation ticket, Set<Integer> started, Set<Integer> recorded,
                             Set<String> pending, int remaining, int added) {
        public SavedOrder {
            started=Set.copyOf(started);
            recorded=Set.copyOf(recorded);
            pending=Set.copyOf(pending);
            require(remaining>=0 && remaining<=plan.count() && started.containsAll(recorded));
        }
    }
    public record State(Map<String,SavedOrder> orders, HatchQueue.State queue, HatchOrders.State deliveries,
                        Set<String> review) {
        public State { orders=Map.copyOf(orders); review=Set.copyOf(review); }
    }
    public State save() {
        Map<String,SavedOrder> saved = new HashMap<>();
        orders.forEach((id,o) -> saved.put(id,new SavedOrder(o.plan,o.ticket,o.started,o.recorded,o.pending,
                o.remaining,o.added)));
        return new State(saved,queue.save(),carriers.save(),review);
    }
    /** Restore after ledger. Never issue a spawn, debit or refund during load. */
    public void restore(State state) {
        require(orders.isEmpty() && queue.size()==0);
        review.addAll(state.review);
        state.orders.forEach((key,s) -> {
            var o = new Order(s.plan,s.ticket);
            o.started.addAll(s.started);
            o.recorded.addAll(s.recorded);
            o.pending.addAll(s.pending);
            o.remaining=s.remaining;
            o.added=s.added;
            if (!o.started.equals(o.recorded) || !ledger.holds(o.ticket)) review.add(key);
            orders.put(id(key),o);
        });
        carriers.restore(state.deliveries);
        queue.restore(state.queue);
        var seen=new HashMap<String,Set<Integer>>();
        for (var line : queue.lines()) {
            Order o=orders.get(line.id());
            require(o!=null && o.plan.carrier() && line.number()<=o.plan.count()
                    && line.ticks()==o.plan.durationTicks() && !o.started.contains(line.number())
                    && seen.computeIfAbsent(line.id(),key->new HashSet<>()).add(line.number()));
        }
        orders.forEach((key,o) -> require(o.remaining==seen.getOrDefault(key,Set.of()).size()
                +o.started.size()-o.recorded.size()));
    }
    private final dev.matriarchwill.economy.QueenLedger ledger;
    private final GovernanceProvider config;
    private final Port port;
    private final DeploymentQuoter quoter;
    private final Supplier<Site> queen;
    private final DeployProduceToolHandler handler;
    private final HatchQueue queue = new HatchQueue();
    private final HatchOrders carriers = new HatchOrders();
    private final Map<String,Order> orders = new HashMap<>();
    private final Set<String> review = new HashSet<>();
    private MindNetworkManager.Support pulse;
    private SpawnParams dispatch;
    private BudgetReservation funding;
    public boolean authorized(SpawnParams params) {
        return params.equals(dispatch) && funding != null && (ledger.holds(funding)
                || funding.reservedB() == 0 && funding.reservedE() == 0);
    }
    private SpawnReceipt dispatch(Plan plan, SpawnParams params, BudgetReservation paid) {
        require(dispatch == null);
        dispatch = params;
        funding = paid;
        try { return port.spawn(plan,params); }
        finally { dispatch = null; funding = null; }
    }
    public boolean manages(BudgetReservation ticket) {
        return review.contains(ticket.requestId()) || orders.values().stream().anyMatch(o -> o.ticket.equals(ticket));
    }
    public Set<String> pendingReview() { return Set.copyOf(review); }
    public void revoke() {
        for (var entry : List.copyOf(orders.entrySet())) {
            var key = entry.getKey();
            var order = entry.getValue();
            int removed = queue.revoke(key);
            order.remaining -= removed;
            if (order.remaining == 0 && order.pending.isEmpty()) finish(key, order);
            else if (removed > 0) releaseLines(order, removed);
        }
    }

    public ProductionManager(ToolRegistry registry, GovernanceProvider config, dev.matriarchwill.economy.QueenLedger ledger,
                             DeploymentQuoter quoter, Supplier<Site> queen, Port port) {
        this.config=config; this.ledger=ledger; this.quoter=quoter; this.queen=queen; this.port=port;
        ledger.hatchTelemetry(queue::active);
        handler = new DeployProduceToolHandler(registry.spec("deploy_and_produce").orElseThrow(),this);
    }
    public void pulse(MindNetworkManager.Support authorizedPulse) { pulse = authorizedPulse; }
    @Override public List<QueenToolHandler> handlers() { return List.of(handler); }
    @Override public int onlineCradles() { return ledger.onlineCradles(); }
    @Override public int activeCradles() { return ledger.sustainedCradles(); }
    public void cradle(String ref, boolean effective) { ledger.cradle(ref,effective); }
    @Override public int queueLength() { return queue.size(); }
    public boolean needsReview(String order) { return review.contains(order); }
    public HatchOrders deliveries() { return carriers; }

    private Plan plan(ToolContext c, JsonObject a, Site site, BudgetReservation t) {
        int count = a.has("count") ? integer(a,"count") : 1;
        require(count >= 1 && count <= 32 && !a.has("unit_ref"));
        boolean shell = string(a,"action").equals("build_shell");
        long b = t == null ? Math.min(c.request().capB(), ledger.availableB()) : t.reservedB();
        long e = t == null ? Math.min(c.request().capE(), ledger.availableE()) : t.reservedE();
        Site origin = site == null ? queen.get() : site;
        if (origin == null) throw new ProtocolException(PublicError.NOT_AVAILABLE);
        while (count > 0) {
            Plan p = quoter.plan(c,a,origin,count--,site != null);
            if (!shell || p.price().costB() <= b && p.price().costE() <= e) return p;
        }
        throw new ProtocolException(PublicError.BUDGET_LIMIT);
    }
    ToolQuote price(ToolContext c, JsonObject a, Site site) {
        try {
            String action = string(a,"action");
            if (action.startsWith("queue_") || action.equals("recycle_organ")) {
                require(site==null);
                if (a.has("placement")) {
                    JsonObject placement=object(a,"placement");
                    only(placement,"mode");
                    require(string(placement,"mode").equals("program"));
                }
                if (action.equals("recycle_organ")) {
                    only(a,"action","placement","unit_ref");
                    id(a,"unit_ref");
                } else {
                    only(a,"action","placement","queue_id","new_priority");
                    if (!action.equals("queue_list")) id(a,"queue_id");
                    if (action.equals("queue_reorder")) require(integer(a,"new_priority")>=0);
                }
                return ToolQuote.free(c.request().expiresTick());
            }
            ToolQuote q = plan(c,a,site,null).price();
            return action.equals("quote") ? new ToolQuote(0,0,0,q.expiresTick(),null,q.details()) : q;
        } catch (ProtocolException ex) { return ToolQuote.denied(ex.error()); }
    }
    private static ToolOutcome receipt(JsonObject out, boolean done, long b, long e, float heat, PublicError error) {
        return new ToolOutcome(true,true,done ? Boolean.TRUE : null,null,null,b,e,heat,error,new JsonObject(),out);
    }
    private static SpawnParams params(String id, Plan p, int line) {
        return new SpawnParams(id,line,1,p.site().producer(),p.species(),p.variant(),p.template(),p.version(),
                p.shell() ? p.count() : 1);
    }
    ToolOutcome submit(ToolContext c, JsonObject a, BudgetReservation t, Site site) {
        require(ledger.authorized(c,t));
        String action = string(a,"action");
        if (action.startsWith("queue_")) return manage(a);
        if (action.equals("recycle_organ")) {
            c.world().requireMainThread();
            require(site==null);
            String ref=id(a,"unit_ref");
            boolean maintained=ledger.sustained(ref);
            if (!port.discardOrgan(ref)) return ToolOutcome.rejected(PublicError.NOT_AVAILABLE);
            ledger.recycledOrgan(ref,maintained);
            var result=ledger.productionTelemetry();
            result.addProperty("unit_ref",ref);
            result.addProperty("removed",true);
            return receipt(result,true,0,0,0,null);
        }
        var p = plan(c,a,site,t);
        var out = new JsonObject();
        out.add("quote",p.price().details());
        if (action.equals("quote")) return receipt(out,true,0,0,0,null);
        require(t.reservedB() == p.price().costB() && t.reservedE() == p.price().costE());
        String order = c.request().orderId() == null ? c.request().requestId() : c.request().orderId();
        if (orders.containsKey(order) || review.contains(order)) return ToolOutcome.rejected(PublicError.STALE_ORDER);
        out.addProperty("order_id",order);
        if (p.carrier()) {
            orders.put(order,new Order(p,t));
            for (int i=1;i<=p.count();i++) queue.add(new HatchQueue.Line(order,i,100,p.durationTicks()));
            out.addProperty("queue_id",order);
            return receipt(out,false,0,0,0,null);
        }
        if (!p.shell()) {
            var refs = new LinkedHashSet<String>();
            PublicError failure = PublicError.NOT_AVAILABLE;
            for (int line=1;line<=p.count();line++) {
                var attempt = dispatch(p,params(order,p,line),t);
                if (!attempt.orderId().equals(order) || attempt.line()!=line || attempt.attempt()!=1
                        || attempt.added()==null || attempt.builtShell()
                        || attempt.added() && (attempt.entityRef()==null || !refs.add(attempt.entityRef()))) {
                    review.add(order);
                    break;
                }
                if (!attempt.added() && attempt.error()!=null) failure=attempt.error();
            }
            if (refs.isEmpty()) return review.contains(order) ? receipt(out,false,0,0,0,PublicError.PENDING_REVIEW)
                    : ToolOutcome.rejected(failure);
            JsonArray added = new JsonArray();
            refs.forEach(added::add);
            out.add("entity_refs",added);
            if (refs.size()==1) out.addProperty("entity_ref",refs.iterator().next());
            ToolQuote actual = quoter.plan(c,a,p.site(),refs.size(),site!=null).price();
            ledger.stageOrgans(t,refs,p.baseB());
            boolean done = !review.contains(order);
            return receipt(out,done,actual.costB(),actual.costE(),actual.heatDelta(),done ? null : PublicError.PENDING_REVIEW);
        }
        var r = dispatch(p,params(order,p,1),t);
        if (!r.orderId().equals(order) || r.line()!=1 || r.attempt()!=1 || r.added()==null
                || r.wombRefs().size()>p.count() || r.builtShell() != (p.shell() && Boolean.TRUE.equals(r.added()))) {
            review.add(order);
            return receipt(out,false,0,0,0,PublicError.PENDING_REVIEW);
        }
        if (!r.added()) return ToolOutcome.rejected(r.error()==null ? PublicError.NOT_AVAILABLE : r.error());
        int built = r.wombRefs().size();
        if (built == 0 || !r.wombRefs().stream().allMatch(ref -> carriers.register(order,ref))) {
            review.add(order);
            return receipt(out,false,0,0,0,PublicError.PENDING_REVIEW);
        }
        out.addProperty("built_shell",true);
        out.addProperty("built_wombs",built);
        JsonArray refs = new JsonArray();
        r.wombRefs().forEach(refs::add);
        out.add("carrier_refs",refs);
        ToolQuote actual = quoter.plan(c,a,p.site(),built,site != null).price();
        return receipt(out,true,actual.costB(),actual.costE(),actual.heatDelta(),null);
    }
    private ToolOutcome manage(JsonObject a) {
        String action = string(a,"action");
        JsonObject out = new JsonObject();
        if (!action.equals("queue_list")) {
            String ref = id(a,"queue_id");
            var order = orders.get(ref);
            if (order == null) return ToolOutcome.rejected(PublicError.NOT_AVAILABLE);
            if (action.equals("queue_reorder")) {
                if (!queue.reorder(ref,integer(a,"new_priority"))) return ToolOutcome.rejected(PublicError.STALE_ORDER);
            } else {
                require(action.equals("queue_cancel"));
                int removed = queue.cancel(ref);
                if (removed == 0 && order.started.isEmpty() && order.pending.isEmpty())
                    return ToolOutcome.rejected(PublicError.STALE_ORDER);
                out.addProperty("cancelled_lines",removed);
                out.addProperty("native_carriers_kept",order.pending.size());
                out.addProperty("running_locked",queue.locked(ref));
                order.remaining -= removed;
                if (order.remaining == 0 && order.pending.isEmpty()) finish(ref,order);
                else if (removed > 0) releaseLines(order,removed);
            }
        }
        JsonArray rows = new JsonArray();
        for (var l : queue.lines()) {
            var row = new JsonObject();
            row.addProperty("queue_id",l.id());
            row.addProperty("line",l.number());
            row.addProperty("priority",l.priority());
            row.addProperty("locked",queue.locked(l));
            row.addProperty("hatch_ticks",l.ticks());
            row.addProperty("remaining_ticks",queue.remaining(l));
            var plan=orders.get(l.id()).plan;
            row.addProperty("carrier_kind",plan.kind().id());
            row.addProperty("species",plan.species());
            row.addProperty("reserved_unit_b",encodeFixed(plan.baseB()+plan.extraB()));
            row.addProperty("reserved_unit_e",encodeFixed(plan.extraE()));
            rows.add(row);
            if (rows.size()==100) break;
        }
        out.add("queue",rows);
        out.addProperty("queue_length",queue.size());
        ledger.productionTelemetry().entrySet().forEach(e -> out.add(e.getKey(),e.getValue()));
        return receipt(out,true,0,0,0,null);
    }
    @Override public void tickStart(long tick) {
        int permits=Math.min(4,config.current().maxCommandsPerTick());
        queue.advance(tick,ledger.maxHatchSlots(),permits,review::contains,line -> {
            Order order = orders.get(line.id());
            order.started.add(line.number());
            long placementE=order.added==0 ? order.plan.price().costE()-order.plan.count()*order.plan.extraE() : 0;
            if (!port.heatFits(heatShare(order,placementE))) {
                recordSpawn(new SpawnReceipt(line.id(),line.number(),1,false,null,false,List.of(),PublicError.HEAT_LIMIT),tick);
                return;
            }
            try {
                var r = dispatch(order.plan,params(line.id(),order.plan,line.number()),order.ticket);
                if (!r.orderId().equals(line.id()) || r.line()!=line.number() || r.attempt()!=1) review.add(line.id());
                else recordSpawn(r,tick);
            } catch (RuntimeException failure) { review.add(line.id()); }
        });
    }
    public boolean reconcile(SpawnReceipt receipt, long tick) {
        var order = orders.get(receipt.orderId());
        if (order == null || !order.started.contains(receipt.line()) || order.recorded.contains(receipt.line())
                || receipt.added() == null || receipt.attempt() != 1 || !review.remove(receipt.orderId())) return false;
        recordSpawn(receipt,tick);
        return order.recorded.contains(receipt.line()) && !review.contains(receipt.orderId());
    }
    @Override public void recordSpawn(SpawnReceipt r, long tick) {
        var o = orders.get(r.orderId());
        if (o == null || r.attempt()!=1 || !o.started.contains(r.line()) || o.recorded.contains(r.line())) return;
        if (r.added()==null || r.builtShell() || r.added() && (r.entityRef()==null || !carriers.register(r.orderId(),r.entityRef()))) {
            review.add(r.orderId());
            return;
        }
        o.recorded.add(r.line());
        o.remaining--;
        Plan p = o.plan;
        if (r.added()) {
            long surchargeB = p.surchargeB(o.added+1)-p.surchargeB(o.added);
            long surchargeE = o.added==0 ? p.price().costE()-p.count()*p.extraE() : 0;
            o.added++;
            o.pending.add(r.entityRef());
            charge(r.orderId(),o,p.baseB()+surchargeB,surchargeE);
        } else releaseLines(o,1);
        if (o.remaining == 0 && o.pending.isEmpty()) finish(r.orderId(),o);
    }
    private void releaseLines(Order o, int count) {
        Plan p=o.plan;
        int left=o.remaining+o.added;
        long surcharge=p.surchargeB(left+count)-p.surchargeB(left);
        ledger.unreserve(o.ticket,count*(p.baseB()+p.extraB())+surcharge,count*p.extraE());
    }
    private static float heatShare(Order o,long e) {
        return e==0 ? 0 : (float)(o.plan.price().heatDelta()*(e/(double)o.plan.price().costE()));
    }
    private void charge(String id, Order o, long b, long e) {
        ledger.debit(o.ticket,b,e);
        if (e > 0 && !port.heat(heatShare(o,e))) review.add(id);
    }
    @Override public void recordProduct(String carrier, String product, String species, long now) {
        carriers.product(carrier,product,species).ifPresent(d -> {
            Order o = orders.get(d.order());
            if (o == null || !o.pending.remove(carrier)) return;
            Plan p = o.plan;
            ledger.recycling().produced(product,p.baseB());
            if (p.template()!=null) {
                if (p.species().equals(species) && port.heatFits(heatShare(o,p.extraE())) && port.bind(product,p.template(),p.version()))
                    charge(d.order(),o,p.extraB(),p.extraE());
                else ledger.unreserve(o.ticket,p.extraB(),p.extraE());
            }
            if (o.remaining == 0 && o.pending.isEmpty()) finish(d.order(),o);
        });
    }
    private void finish(String id, Order o) {
        if (!review.contains(id)) {
            ledger.release(o.ticket);
            orders.remove(id);
        }
    }

    private static JsonObject supportArgs(String ability, JsonObject params) {
        var a = params.deepCopy();
        require(!a.has("action") && !a.has("allow_out_of_range"));
        a.addProperty("action",switch (ability) {
            case "deploy_organ" -> "deploy_organ";
            case "reinforce" -> "produce";
            default -> throw invalid();
        });
        if (!a.has("placement")) {
            JsonObject placement = new JsonObject();
            placement.addProperty("mode","program");
            a.add("placement",placement);
        }
        return a;
    }
    private static Site local(MindNetworkManager.Sample n) { return new Site(n.ref(),n.dimension(),n.pos()); }
    @Override public ToolQuote quote(ToolContext c, MindNetworkManager.Sample n, String ability, JsonObject params) {
        if (ability.equals("observe_pulse")) return pulse == null ? ToolQuote.denied(PublicError.CAPABILITY_UNAVAILABLE)
                : pulse.quote(c,n,ability,params);
        return price(c,supportArgs(ability,params),local(n));
    }
    @Override public ToolOutcome apply(ToolContext c, MindNetworkManager.Sample n, String ability, JsonObject params, BudgetReservation t) {
        if (ability.equals("observe_pulse")) return pulse.apply(c,n,ability,params,t);
        var result = submit(c,supportArgs(ability,params),t,local(n));
        JsonObject out = result.privateResult();
        out.add("receipt",result.privateResult());
        out.addProperty("node_ref",n.ref());
        out.addProperty("ability",ability);
        out.addProperty("charged_b",encodeFixed(result.chargedB()));
        out.addProperty("charged_e",encodeFixed(result.chargedE()));
        if (result.applied()!=null) out.addProperty("applied",result.applied());
        return new ToolOutcome(result.accepted(),result.delivered(),result.applied(),null,null,result.chargedB(),
                result.chargedE(),result.heatDelta(),result.error(),result.publicResult(),out);
    }
}
