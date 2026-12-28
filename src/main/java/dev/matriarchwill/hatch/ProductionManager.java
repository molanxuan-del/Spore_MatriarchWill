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
    public record Landing(WorldBridgePort.BlockPos pos,boolean supported,boolean protectedArea,boolean safeImpact) {}
    public interface Port {
        /** Resolve on the main thread without mutating the world. Do not reposition during spawn. */
        default Landing resolveLanding(Plan plan,int line) { return null; }
        /** Require a protected shell and one initially immature, interruptible directed Womb. */
        default SpawnReceipt spawnDirectedWomb(Plan plan,SpawnParams p) {
            return new SpawnReceipt(p.orderId(),p.line(),p.attempt(),false,null,false,List.of(),PublicError.CAPABILITY_UNAVAILABLE);
        }
        SpawnReceipt spawn(Plan plan, SpawnParams params);
        boolean lockTemplate(String order,String template,int version,int count);
        boolean templateLocked(String order,String species,String template,int version);
        boolean bind(String order,String product,String species);
        /** Null means a previous binding attempt cannot yet be proved or disproved. */
        default Boolean bindingApplied(String order,String product,String template,int version) { return null; }
        void releaseTemplate(String order,int count);
        String displayedSpecies(String species);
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
                        Set<String> review,List<Set<String>> archivedReview) {
        public State(Map<String,SavedOrder> orders,HatchQueue.State queue,HatchOrders.State deliveries,Set<String> review) {
            this(orders,queue,deliveries,review,List.of());
        }
        public State { archivedReview=archivedReview==null?List.of():List.copyOf(archivedReview); orders=Map.copyOf(orders); review=Set.copyOf(review); }
    }
    public State save() {
        Map<String,SavedOrder> saved = new HashMap<>();
        orders.forEach((id,o) -> saved.put(id,new SavedOrder(o.plan,o.ticket,o.started,o.recorded,o.pending,
                o.remaining,o.added)));
        return new State(saved,queue.save(),carriers.save(),review,archivedReview);
    }
    /** Restore after ledger. Never issue a spawn, debit or refund during load. */
    public void restore(State state) {
        require(orders.isEmpty() && queue.size()==0);
        archivedReview.addAll(state.archivedReview);
        review.addAll(state.review);
        state.orders.forEach((key,s) -> {
            Plan plan=s.plan.upgrade();
            var o = new Order(plan,s.ticket);
            o.started.addAll(s.started);
            o.recorded.addAll(s.recorded);
            o.pending.addAll(s.pending);
            o.remaining=s.remaining;
            o.added=s.added;
            if (!o.started.equals(o.recorded) || !ledger.holds(o.ticket)) review.add(key);
            String reason=plan.template()!=null && (o.remaining>0 || !state.deliveries.review().containsAll(o.pending))
                    && !locked(key,plan) ? "missing_template_lock"
                    : o.remaining==0 ? null
                    : plan.mode().equals("area") && (!(plan.radius()>0) || plan.center()==null) ? "missing_radius"
                    : !plan.price().details().has("zone_tier") ? "unproven_route" : null;
            if (reason!=null && o.started.equals(o.recorded) && ledger.holds(o.ticket)) {
                migration.put(key,reason);
                review.add(key);
            }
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
    private final Map<String,String> migration=new HashMap<>();
    private boolean missingLock(String key) { return "missing_template_lock".equals(migration.get(key)); }
    private boolean paused;
    public void pause() { paused=true; }
    public void resume() { paused=false; }
    private MindNetworkManager.Support pulse;
    private SpawnParams dispatch;
    private BudgetReservation funding;
    public boolean authorized(SpawnParams params) {
        return params.equals(dispatch) && funding != null && (ledger.holds(funding)
                || funding.reservedB() == 0 && funding.reservedE() == 0);
    }
    private SpawnReceipt dispatch(Plan plan, SpawnParams params, BudgetReservation paid) {
        require(dispatch == null);
        Landing landing;
        boolean samePrice;
        var g=config.current();
        try {
            landing=port.resolveLanding(plan,params.line());
            samePrice=landing!=null && quoter.samePriceAt(plan,landing.pos,g);
        } catch (ProtocolException denied) {
            return new SpawnReceipt(params.orderId(),params.line(),1,false,null,false,List.of(),denied.error());
        }
        if (landing==null || !landing.supported || landing.protectedArea || plan.kind()==dev.matriarchwill.core.OrganKind.SINKER
                && g.structureGriefMode()==dev.matriarchwill.core.GriefMode.SAFE_BASE && !landing.safeImpact)
            return new SpawnReceipt(params.orderId(),params.line(),1,false,null,false,List.of(),PublicError.NOT_AVAILABLE);
        if (!samePrice)
            return new SpawnReceipt(params.orderId(),params.line(),1,false,null,false,List.of(),PublicError.BUDGET_LIMIT);
        Plan resolved=plan.resolved(landing.pos);
        dispatch = params;
        funding = paid;
        try { return plan.directedWomb()?port.spawnDirectedWomb(resolved,params):port.spawn(resolved,params); }
        finally { dispatch = null; funding = null; }
    }
    public boolean manages(BudgetReservation ticket) {
        return review.contains(ticket.requestId()) || orders.values().stream().anyMatch(o -> o.ticket.equals(ticket));
    }
    /** Only ambiguous world insertions belong in Forge's awaiting-entity reconciliation ledger. */
    public Set<String> pendingReview() {
        var pending=new HashSet<>(review);
        pending.removeAll(migration.keySet());
        return Set.copyOf(pending);
    }
    private final List<Set<String>> archivedReview=new ArrayList<>();
    public void resetForNewReign(dev.matriarchwill.config.GovernanceSnapshot cfg) {
        require(dispatch==null);
        if (!review.isEmpty()) archivedReview.add(Set.copyOf(review));
        ledger.resetForNewReign(cfg);
        queue.reset();
        orders.clear();
        carriers.clear();
        review.clear();
        migration.clear();
        paused=false;
    }
    public void revoke() {
        for (var entry : List.copyOf(orders.entrySet())) {
            var key = entry.getKey();
            var order = entry.getValue();
            if (missingLock(key) && !order.pending.isEmpty()) continue;
            boolean legacy=migration.containsKey(key);
            int removed = queue.revoke(key);
            order.remaining -= removed;
            if (migration.remove(key)!=null) review.remove(key);
            if (order.remaining == 0 && order.pending.isEmpty()) {
                if (order.plan.template()!=null && removed>0 && locked(key,order.plan)) port.releaseTemplate(key,removed);
                finish(key,order);
            }
            else if (removed > 0) releaseCancelled(key,order,removed,legacy);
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
    public boolean needsReview(String order) { return review.contains(order) || carriers.orderUnderReview(order); }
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
            if (paused && !action.equals("queue_list")) return ToolQuote.denied(PublicError.NOT_AVAILABLE);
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
                } else if (action.equals("queue_list")) {
                    only(a,"action","placement","queue_id","new_priority","limit","cursor");
                    if (a.has("limit")) require(integer(a,"limit")>=1 && integer(a,"limit")<=100);
                    if (a.has("cursor")) require(string(a,"cursor").matches(
                            "[0-9]{1,9}|q![A-Za-z][A-Za-z0-9_-]{0,31}![0-9]{3}|r![A-Za-z][A-Za-z0-9_-]{0,31}"));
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
        if (paused && !action.equals("queue_list")) return ToolOutcome.rejected(PublicError.NOT_AVAILABLE);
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
        if (action.equals("quote")) {
            quoter.commitOffer(c,a,p);
            return receipt(out,true,0,0,0,null);
        }
        require(t.reservedB() == p.price().costB() && t.reservedE() == p.price().costE());
        String order = c.request().orderId() == null ? c.request().requestId() : c.request().orderId();
        if (orders.containsKey(order) || review.contains(order)) return ToolOutcome.rejected(PublicError.STALE_ORDER);
        out.addProperty("order_id",order);
        if (p.carrier()) {
            if (p.template()!=null && !port.lockTemplate(order,p.template(),p.version(),p.count()))
                return ToolOutcome.rejected(PublicError.NOT_AVAILABLE);
            if (p.template()!=null) out.addProperty("template_locked",p.count());
            quoter.consume(p);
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
                if (missingLock(ref) && !order.pending.isEmpty())
                    return ToolOutcome.rejected(PublicError.PENDING_REVIEW);
                boolean legacy=migration.remove(ref)!=null;
                if (legacy) review.remove(ref);
                int removed = legacy ? queue.revoke(ref) : queue.cancel(ref);
                if (removed == 0 && order.started.isEmpty() && order.pending.isEmpty())
                    return ToolOutcome.rejected(PublicError.STALE_ORDER);
                out.addProperty("cancelled_lines",removed);
                out.addProperty("native_carriers_kept",order.pending.size());
                out.addProperty("running_locked",queue.locked(ref));
                order.remaining -= removed;
                if (order.remaining == 0 && order.pending.isEmpty()) {
                    if (order.plan.template()!=null && removed>0 && locked(ref,order.plan)) port.releaseTemplate(ref,removed);
                    finish(ref,order);
                }
                else if (removed > 0) releaseCancelled(ref,order,removed,legacy);
            }
        }
        // A page spans waiting/running lines and reviews. Keyset cursors survive removals and reprioritization.
        int limit=a.has("limit")?integer(a,"limit"):100, remaining=0;
        String cursor=a.has("cursor")?string(a,"cursor"):"", last=null;
        int skip=cursor.matches("[0-9]{1,9}")?Integer.parseInt(cursor):0;
        JsonArray rows = new JsonArray();
        for (var l : queue.lines().stream().sorted(Comparator.comparing(HatchQueue.Line::id)
                .thenComparingInt(HatchQueue.Line::number)).toList()) {
            String key="q!"+l.id()+"!"+(100+l.number());
            if (key.compareTo(cursor)<=0) continue;
            if (skip>0) { skip--; continue; }
            if (rows.size()>=limit) { remaining++; continue; }
            last=key;
            var row = new JsonObject();
            row.addProperty("queue_id",l.id());
            if (review.contains(l.id())) {
                row.addProperty("status","pending_review");
                row.addProperty("reason",migration.getOrDefault(l.id(),"unresolved"));
            }
            row.addProperty("line",l.number());
            row.addProperty("priority",l.priority());
            row.addProperty("locked",queue.locked(l));
            row.addProperty("hatch_ticks",l.ticks());
            row.addProperty("remaining_ticks",queue.remaining(l));
            var plan=orders.get(l.id()).plan;
            row.addProperty("carrier_kind",plan.kind().id());
            row.addProperty("species",port.displayedSpecies(plan.species()));
            row.addProperty("reserved_unit_b",encodeFixed(plan.baseB()+plan.extraB()));
            row.addProperty("reserved_unit_e",encodeFixed(plan.extraE()));
            rows.add(row);
        }
        var custom=new JsonArray();
        for (var result:carriers.templates()) {
            var row=new JsonObject();
            row.addProperty("order_id",result.order());
            row.addProperty("template_id",result.template());
            row.addProperty("template_ver",result.version());
            row.addProperty("template_applied",result.applied());
            if (result.product()!=null) row.addProperty("unit_ref",result.product());
            row.addProperty("status",result.status());
            row.addProperty("charged_content_b",encodeFixed(result.contentB()));
            row.addProperty("charged_content_e",encodeFixed(result.contentE()));
            custom.add(row);
        }
        out.add("template_receipts",custom);
        out.addProperty("delivered_count",carriers.deliveredCount());
        out.addProperty("failed_count",carriers.failedCount());
        out.addProperty("pending_carriers",carriers.pendingCount());
        out.addProperty("offline_carriers",carriers.offlineCount());
        out.addProperty("review_carriers",carriers.reviewCount());
        var pending=new JsonArray();
        for (var proof:carriers.reviews()) {
            String key="r!"+proof.carrier();
            if (key.compareTo(cursor)<=0) continue;
            if (skip>0) { skip--; continue; }
            if (rows.size()+pending.size()>=limit) { remaining++; continue; }
            last=key;
            var row=new JsonObject();
            row.addProperty("order_id",proof.order());
            row.addProperty("carrier_ref",proof.carrier());
            row.addProperty("status","pending_review");
            row.addProperty("reason",proof.reason());
            pending.add(row);
        }
        out.add("product_reviews",pending);
        out.addProperty("remaining",remaining);
        if (remaining>0) out.addProperty("next_cursor",last);
        out.addProperty("shortfall_count",carriers.failedCount()+carriers.pendingCount());
        out.add("queue",rows);
        out.addProperty("queue_length",queue.size());
        ledger.productionTelemetry().entrySet().forEach(e -> out.add(e.getKey(),e.getValue()));
        return receipt(out,true,0,0,0,null);
    }
    @Override public void tickStart(long tick) {
        if (paused) return;
        int permits=Math.min(4,config.current().maxCommandsPerTick());
        queue.advance(tick,ledger.maxHatchSlots(),permits,review::contains,line -> {
            Order order = orders.get(line.id());
            order.started.add(line.number());
            if (order.plan.template()!=null && !locked(line.id(),order.plan)) {
                recordSpawn(new SpawnReceipt(line.id(),line.number(),1,false,null,false,List.of(),PublicError.NOT_AVAILABLE),tick);
                return;
            }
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
        boolean directed=o.plan.directedWomb();
        String carrier=r.entityRef();
        if (directed && r.wombRefs().size()==1 && (carrier==null || carrier.equals(r.wombRefs().get(0))))
            carrier=r.wombRefs().get(0);
        if (r.added()==null || r.builtShell()!=(directed && r.added())
                || directed && r.added() && (r.wombRefs().size()!=1 || !r.wombRefs().get(0).equals(carrier))
                || r.added() && (carrier==null || !carriers.register(r.orderId(),carrier))) {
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
            o.pending.add(carrier);
            charge(r.orderId(),o,p.baseB()+surchargeB,surchargeE);
        } else {
            String reason=r.error()==null?"not_added":r.error().code();
            carriers.failedLine(r.orderId(),r.line(),reason);
            if (p.template()!=null) carriers.template(new HatchOrders.TemplateReceipt(r.orderId(),p.template(),
                    p.version(),null,false,reason,0,0));
            releaseLines(r.orderId(),o,1);
        }
        if (o.remaining == 0 && o.pending.isEmpty()) finish(r.orderId(),o);
    }
    private void releaseCancelled(String order,Order o,int count,boolean legacy) {
        if (!legacy) { releaseLines(order,o,count); return; }
        // The carrier already paid for its placement. Never infer a missing legacy route or radius.
        require(o.remaining==0 && o.started.equals(o.recorded));
        int pending=o.pending.size();
        ledger.retainPending(o.ticket,Math.multiplyExact(pending,o.plan.extraB()),Math.multiplyExact(pending,o.plan.extraE()));
        if (o.plan.template()!=null && locked(order,o.plan)) port.releaseTemplate(order,count);
    }
    private void releaseLines(String order,Order o, int count) {
        if (o.plan.template()!=null && locked(order,o.plan)) port.releaseTemplate(order,count);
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
        if (e>0) try {
            if (!port.heat(heatShare(o,e))) review.add(id);
        } catch (RuntimeException | LinkageError unknown) { review.add(id); }
    }
    private boolean locked(String order,Plan plan) {
        return plan.version()!=null && port.templateLocked(order,plan.species(),plan.template(),plan.version());
    }
    /** Recheck the paid version before native insertion. A withdrawn template cannot produce a plain soldier. */
    public boolean beforeProduct(String carrier,String species,boolean requiresLock) {
        var id=carriers.pending(carrier).orElse(null);
        if (id==null) return !requiresLock && !carriers.known(carrier);
        if (missingLock(id) || carriers.underReview(carrier)) return false;
        var order=orders.get(id);
        if (order==null) return !requiresLock;
        if (!order.pending.contains(carrier)) return false;
        var p=order.plan;
        String reason=!p.species().equals(species) ? "species_mismatch"
                : p.template()==null ? null : !locked(id,p) ? "template_not_available"
                : !paused && !port.heatFits(heatShare(order,p.extraE())) ? "heat_limit" : null;
        if (reason==null) return true;
        recordCarrierFailed(carrier,reason);
        return false;
    }
    public void recordCarrierReview(String carrierRef) {
        recordCarrierReview(carrierRef,null,null);
    }
    public void recordCarrierReview(String carrierRef,String uuid,String species) {
        carriers.review(carrierRef,uuid,null,species,"identity_pending");
    }
    public void recordCarrierOffline(String carrierRef) { carriers.offline(carrierRef); }
    public void recordCarrierLost(String carrierRef,boolean killed) {
        if (killed) recordCarrierFailed(carrierRef,"killed");
        else recordCarrierOffline(carrierRef);
    }
    public void recordCarrierFailed(String carrierRef,String reason) {
        require(reason!=null && !reason.isBlank());
        if (carriers.underReview(carrierRef)) return;
        carriers.pending(carrierRef).ifPresent(order->{
            if (missingLock(order)) return;
            carriers.fail(carrierRef,reason);
            Order o=orders.get(order);
            if (o==null || !o.pending.remove(carrierRef)) return;
            if (o.plan.template()!=null) {
                carriers.template(new HatchOrders.TemplateReceipt(order,o.plan.template(),o.plan.version(),null,
                        false,reason,o.plan.baseB(),0));
                port.releaseTemplate(order,1);
                ledger.unreserve(o.ticket,o.plan.extraB(),o.plan.extraE());
            }
            if (o.remaining==0 && o.pending.isEmpty()) finish(order,o);
        });
    }
    @Override public void recordProduct(String carrier,String product,String species,long now) {
        recordProduct(carrier,null,product,species,now);
    }
    public void recordProduct(String carrier,String uuid,String product,String species,long now) {
        if (carriers.underReview(carrier)) return;
        settleProduct(carrier,uuid,product,species,false);
    }
    /** Main-thread evidence must identify the same inserted entity and the same incarnation of the carrier. */
    public boolean reconcileProduct(String order,String carrier,String uuid,String product,String species) {
        var row=carriers.evidence(carrier).orElse(null);
        if (paused || row==null || !row.order().equals(order) || !Objects.equals(row.uuid(),uuid)
                || row.product()==null && uuid==null || row.product()!=null && !row.product().equals(product)
                || row.species()!=null && !row.species().equals(species)
                || !carriers.available(carrier,uuid,product)) return false;
        return settleProduct(carrier,uuid,product,species,true);
    }
    private boolean settleProduct(String carrier,String uuid,String product,String species,boolean retry) {
        var order=carriers.pending(carrier).orElse(null);
        if (order==null || missingLock(order)) return false;
        Order o=orders.get(order);
        if (!carriers.available(carrier,uuid,product) || species==null) {
            carriers.review(carrier,uuid,alias(product)?product:null,species,"identity_pending");
            return false;
        }
        if (o==null) return carriers.confirm(carrier,uuid,product,species).isPresent();
        if (!o.pending.contains(carrier)) return false;
        Plan p=o.plan;
        if (!p.species().equals(species)) {
            if (uuid==null && !retry) recordCarrierFailed(carrier,"species_mismatch");
            else carriers.review(carrier,uuid,product,species,"species_mismatch");
            return false;
        }
        if (p.template()!=null) {
            try {
                boolean attempted=retry && carriers.evidence(carrier).map(r->r.reason().equals("binding_pending")).orElse(false);
                Boolean applied=attempted ? port.bindingApplied(order,product,p.template(),p.version()) : Boolean.FALSE;
                if (paused) {
                    carriers.review(carrier,uuid,product,species,"paused");
                    return false;
                }
                if (applied==null || !port.heatFits(heatShare(o,p.extraE()))
                        || !applied && (!locked(order,p) || !port.bind(order,product,species))) {
                    carriers.review(carrier,uuid,product,species,"binding_pending");
                    return false;
                }
            } catch (RuntimeException | LinkageError ambiguous) {
                carriers.review(carrier,uuid,product,species,"binding_pending");
                return false;
            }
            charge(order,o,p.extraB(),p.extraE());
            carriers.template(new HatchOrders.TemplateReceipt(order,p.template(),p.version(),product,true,
                    "delivered",p.baseB()+p.extraB(),p.extraE()));
        }
        require(carriers.confirm(carrier,uuid,product,species).isPresent());
        o.pending.remove(carrier);
        ledger.recycling().produced(product,p.baseB());
        if (o.remaining==0 && o.pending.isEmpty()) finish(order,o);
        return true;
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
        var result = ability.equals("observe_pulse") ? pulse.apply(c,n,ability,params,t)
                : submit(c,supportArgs(ability,params),t,local(n));
        JsonObject out = result.privateResult();
        if (ability.equals("observe_pulse")) {
            // Keep the event payload once. Replay authorization and clients read the top-level events.
            var receipt=new JsonObject();
            receipt.addProperty("event_count",out.has("events") ? out.getAsJsonArray("events").size() : 0);
            if (out.has("gap")) receipt.add("gap",out.get("gap"));
            out.add("receipt",receipt);
        } else out.add("receipt",result.privateResult());
        out.addProperty("node_ref",n.ref());
        out.addProperty("ability",ability);
        out.addProperty("charged_b",encodeFixed(result.chargedB()));
        out.addProperty("charged_e",encodeFixed(result.chargedE()));
        if (result.applied()!=null) out.addProperty("applied",result.applied());
        return new ToolOutcome(result.accepted(),result.delivered(),result.applied(),null,null,result.chargedB(),
                result.chargedE(),result.heatDelta(),result.error(),result.publicResult(),out);
    }

    /** Local read-only spectator projection of active hatch slots, waiting queue and physical carriers. */
    public JsonObject spectatorProduction() {
        JsonObject out = new JsonObject();
        JsonArray slotRows = new JsonArray();
        for (HatchQueue.Line l : queue.lines()) {
            Order o = orders.get(l.id());
            if (o == null) continue;
            Plan p = o.plan;
            JsonObject row = new JsonObject();
            row.addProperty("queue_id", l.id());
            row.addProperty("line", l.number());
            row.addProperty("locked", queue.locked(l));
            row.addProperty("priority", l.priority());
            row.addProperty("hatch_ticks", l.ticks());
            row.addProperty("remaining_ticks", queue.remaining(l));
            row.addProperty("species", p.species());
            row.addProperty("carrier_kind", p.kind().id());
            row.addProperty("placement_mode", p.mode());
            if (p.center() != null) {
                JsonObject pos = new JsonObject();
                pos.addProperty("x", p.center().x());
                pos.addProperty("y", p.center().y());
                pos.addProperty("z", p.center().z());
                row.add("target_pos", pos);
            }
            if (p.template() != null) {
                row.addProperty("template_id", p.template());
                row.addProperty("template_ver", p.version());
            }
            slotRows.add(row);
        }
        out.add("slots", slotRows);

        JsonArray carrierRows = new JsonArray();
        for (var entry : orders.entrySet()) {
            String orderId = entry.getKey();
            Order o = entry.getValue();
            Plan p = o.plan;
            for (String carrierRef : o.pending) {
                JsonObject row = new JsonObject();
                row.addProperty("carrier_ref", carrierRef);
                row.addProperty("order_id", orderId);
                row.addProperty("carrier_kind", p.kind().id());
                if (p.species() != null) row.addProperty("species", p.species());
                row.addProperty("status", carriers.underReview(carrierRef) ? "review" : "pending");
                if (p.template() != null) {
                    row.addProperty("template_id", p.template());
                    row.addProperty("template_ver", p.version());
                }
                carrierRows.add(row);
            }
        }
        out.add("carriers", carrierRows);
        out.addProperty("delivered_count", carriers.deliveredCount());
        out.addProperty("failed_count", carriers.failedCount());
        out.addProperty("pending_count", carriers.pendingCount());
        out.addProperty("offline_count", carriers.offlineCount());
        return out;
    }
}
