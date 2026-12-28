package dev.matriarchwill.forge;

import com.google.gson.*;
import dev.matriarchwill.api.*;
import dev.matriarchwill.behavior.*;
import dev.matriarchwill.core.*;
import dev.matriarchwill.core.Envelope.*;
import dev.matriarchwill.core.OverviewToolHandlers.Entry;
import dev.matriarchwill.economy.QueenLedger;
import dev.matriarchwill.evolution.EvolutionLab;
import dev.matriarchwill.feedback.FeedbackServiceImpl;
import dev.matriarchwill.fire.BombardmentManager;
import dev.matriarchwill.hatch.*;
import dev.matriarchwill.mind.MindNetworkManager;
import dev.matriarchwill.perception.*;
import dev.matriarchwill.registry.*;
import dev.matriarchwill.spore.*;
import dev.matriarchwill.tactics.LegionManager;
import dev.matriarchwill.vision.*;
import java.io.IOException;
import java.util.*;
import static dev.matriarchwill.config.GovernanceSnapshot.toFixed;
import static dev.matriarchwill.core.Protocol.*;

/** One immutable authority scope. Both hosts create this exact graph, including free and paid tools. */
final class QueenAssembly implements QueenCore.Lifecycle, EventBusSink, AutoCloseable {
    final RuntimeWorld world;
    final ReignScopes scope;
    final GovernanceProvider config;
    final ToolRegistry tools;
    final AdapterRegistry adapters = new AdapterRegistry();
    final BehaviorBlockRegistry blocks = new BehaviorBlockRegistry();
    final StructureGriefGuard guard;
    final QueenLedger ledger;
    final MindNetworkManager minds;
    final ProductionManager production;
    final PerceptionEngine perception;
    private final SeeThroughEvaluator sight;
    final VisionDesk vision;
    final FeedbackServiceImpl feedback;
    final BombardmentManager fire;
    final LegionManager legion;
    final BehaviorEngine behavior;
    final EvolutionLab evolution;
    final SporeCoolingController cooling;
    final HeatPosting heat;
    final QueenCore core;
    private final DeskProjection desk;
    private final SpectatorProjection spectator;
    private final Map<String,Deque<Event>> contactBursts = new HashMap<>();
    private int publicationErrors;
    int publicationErrors() { return publicationErrors; }
    private final Set<String> listed = new HashSet<>();
    private final Map<String,Deque<Event>> recent = new HashMap<>();
    private final Map<String,Deque<Event>> wounds = new HashMap<>();
    private final Set<String> priorOnline = new HashSet<>();
    private SporeCoolingController.Saved suspended;
    private boolean closed;
    private long alertSeq;

    QueenAssembly(RuntimeWorld world, IdempotencyLedger tickets, Map<String,JsonObject> saved) {
        world.requireMainThread();
        this.world = world;
        scope = world.auth.scopes();
        config = world.config;
        world.stack = this;
        try {
            tools = ToolRegistry.fromManifest(Wire.manifest());
        } catch (IOException missing) { throw new IllegalStateException("Missing shared tool manifest",missing); }
        adapters.register(world.adapter());
        guard = new StructureGriefGuard(world,adapters,world.surface(),config);
        var state = new DomainState(saved);
        ledger = new QueenLedger(tools,config,state.ledger());
        minds = new MindNetworkManager(tools,config,ledger,world.accounts(),world,null);
        production = new ProductionManager(tools,config,ledger,new DeploymentQuoter(minds,world),world::queenSite,world);
        minds.support(production);
        production.pulse(world);
        feedback = new FeedbackServiceImpl(world.feedback());
        vision = new VisionDesk(scope,tools,config,world::eye,world.localRenderer(),
                new ExternalRendererBridge(world.root,System::currentTimeMillis,5000),world.root,1200,this::active);
        sight = new SeeThroughEvaluator(world.sight());
        perception = new PerceptionEngine(scope,tools,config,this,
                new MentalDomainScanner(world.primary(),"queen",world.inventory()),
                sight,vision::rendererAvailable);
        fire = new BombardmentManager(tools,world,guard,world,config);
        legion = new LegionManager(tools,world,config,fire);
        behavior = new BehaviorEngine(tools,blocks,world,guard,perception);
        behavior.bindLegion(legion);
        perception.directSeats(legion::isDirect);
        perception.contactReceivers(minds::online);
        perception.blindSpeciesDiscovery(config.current().blindSpeciesDiscovery());
        vision.onCaptured(perception::observedEye);
        behavior.speciesDiscovered(perception::discovered);
        minds.rules().generation(scope.queenEpoch(),0);
        minds.trialFree(world::trialFree);
        evolution = new EvolutionLab(tools,world,legion,new Random());
        cooling = world.controller(minds::onlineCount);
        heat = new HeatPosting(this);
        ledger.telemetry(production::queueLength,
                () -> status().map(s -> s.sample().heat()).orElse(null),
                () -> status().orElseThrow().sample().heatOpening());
        ledger.cooling(this::coolingJson);
        ledger.incomeRoute((ref,g) -> minds.toVault(world.supplyPosition(ref),g));
        var services = new QueenCore.Services(ledger,minds,production,perception,vision,legion,fire,behavior,
                evolution,feedback,new VentHeatToolHandler(tools,cooling));
        core = new QueenCore(tools,blocks,adapters,config,world.auth,world,this,tickets,services,this,heat,ledger::totals);
        core.registerHandlers();
        desk = new DeskProjection(this);
        spectator = new SpectatorProjection(this);
        state.restore(this);
        if (active()) {
            production.resume();
            world.install();
            restoreCooling();
        } else if (sameReign()) {
            production.pause();
            world.observeHatches();
        }
    }

    boolean sameReign() {
        return !closed && world.stack==this && !world.auth.requiresSetup() && world.auth.owner()!=null
                && scope.queenEpoch().equals(world.auth.scopes().queenEpoch());
    }
    boolean active() { return !closed && world.auth.active() && scope.equals(world.auth.scopes()) && world.stack == this; }
    private Optional<SporeCoolingController.Status> status() {
        return cooling.status(world.now,SporeCoolingController.Settings.from(config.current()));
    }
    JsonObject coolingJson() {
        var out = status().map(VentHeatToolHandler::status).orElseGet(JsonObject::new);
        out.addProperty("heat_readable",out.has("heat"));
        out.add("active_vent_state",out.get("vent_state"));
        out.add("cooling_per_sec",out.has("cooling_breakdown") ? object(out,"cooling_breakdown").get("total_per_sec") : null);
        if (!out.has("heat")) {
            out.add("heat",JsonNull.INSTANCE);
            out.add("heat_opening",JsonNull.INSTANCE);
        }
        out.addProperty("research_online",minds.researchNode().isPresent());
        return out;
    }
    void restoreVent(SporeCoolingController.Saved value) {
        suspended = value;
    }
    SporeCoolingController.Saved saveVent() { return suspended == null ? cooling.save() : suspended; }

    private void restoreCooling() {
        if (suspended==null) return;
        cooling.pause();
        if (world.resumeCooling(cooling) && cooling.restore(suspended)) suspended=null;
        else cooling.pause();
    }
    /** Keep private state on a transport rotation. A new reign starts with its own funds. */
    QueenAssembly current() {
        if (scope.equals(world.auth.scopes())) return this;
        var plan = core.overview().savePlan();
        var saved = DomainState.snapshot(this);
        close();
        var next = new QueenAssembly(world,core.ledger(),saved);
        if (scope.queenEpoch().equals(next.scope.queenEpoch())) next.core.overview().restorePlan(plan);
        return next;
    }

    @Override public boolean manages(BudgetReservation hold) {
        return production.manages(hold) || fire.manages(hold);
    }
    @Override public void cancel(String order, long tick) { legion.cancel(order,tick); }
    @Override public void expire(long tick) {
        world.now = tick;
        fire.releaseStopped();
        minds.connected(active());
        if (!active()) return;
        var origin=world.queenSite();
        if (origin!=null) minds.queen(origin.dimension(),origin.center());
        perception.blindSpeciesDiscovery(config.current().blindSpeciesDiscovery());
        world.refresh(false);
        restoreCooling();
        ledger.towers(world.towers());
        legion.beginPaths(tick);
        cooling.tick(tick,SporeCoolingController.Settings.from(config.current()));
        vision.tick(tick);
        syncCatalog(tick);
    }
    @Override public void reconcile(long tick) {
        if (!active()) return;
        world.refresh(true);
        vision.revokeInvalid(tick);
        for (String ref : priorOnline) if (!minds.online(ref)) feedback.cue(FeedbackService.Cue.RELAY_LOST,ref,tick);
        priorOnline.clear();
        priorOnline.addAll(minds.onlineRefs());
        recent.entrySet().removeIf(entry -> perception.ally(entry.getKey()).isEmpty());
        wounds.keySet().retainAll(recent.keySet());
        contactBursts.keySet().removeIf(node -> !minds.online(node));
    }
    @Override public void evaluate(long tick) {
        if (active()) {
            evolution.expire(tick);
            world.evaluate();
        }
    }
    @Override public void receipts(long tick) {
        if (!active()) return;
        world.confirmActions();
        syncCatalog(tick);
        for (String order : production.pendingReview()) world.review(order);
        for (String order : fire.ids()) if (fire.unknown(order)) world.review(order);
    }
    @Override public void revoke(ReignScopes old, long tick) {
        if (!old.queenEpoch().equals(scope.queenEpoch())) return;
        legion.stopAll(tick);
        if (sameReign()) {
            production.pause();
            world.observeHatches();
        }
        else production.revoke();
        if (world.auth.owner()==null || !old.queenEpoch().equals(world.auth.scopes().queenEpoch())) minds.reignChanged();
        else minds.connected(false);
        if (world.auth.owner()==null || world.auth.requiresSetup()
                || !scope.queenEpoch().equals(world.auth.scopes().queenEpoch())) cooling.closeOnReignEnd();
        else cooling.pause();
        vision.close();
        listed.forEach(core.overview()::revoke);
        listed.clear();
        recent.clear();
        wounds.clear();
    }
    @Override public void close() {
        if (closed) return;
        closed = true;
        world.uninstall();
        if (world.auth.owner()==null || world.auth.requiresSetup()
                || !scope.queenEpoch().equals(world.auth.scopes().queenEpoch())) cooling.closeOnReignEnd();
        else cooling.pause();
        vision.close();
    }

    @Override public boolean offer(Event e) {
        world.requireMainThread();
        if (!active() || e.seenTick()>world.now || perception.ally(e.sourceRef()).isEmpty()
                && !perception.confirmedContact(e)) return false;
        String node=e.nodeRef();
        if (node!=null) {
            if (!minds.online(node)) return false;
            var facts=e.payload();
            facts.addProperty("unit_ref",e.sourceRef());
            facts.addProperty("kind",e.kind());
            facts.addProperty("channel",switch(e.kind()) {
                case "damage" -> facts.has("net_hp_loss") ? "net_hp_loss" : "self_damage_event";
                case "enemy" -> "visible_target";
                default -> e.kind();
            });
            if (e.kind().equals("damage")) facts.addProperty("hit",true);
            minds.rules().signal(node,e.eventId(),facts,e.seenTick());
            if (e.kind().equals("block_contact") || e.kind().equals("vibration")) {
                var signals=contactBursts.computeIfAbsent(node,k->new ArrayDeque<>());
                while (signals.size()>=256) signals.removeFirst();
                signals.addLast(e);
            }
            feedback.firstReceipt(node,world.now);
        }
        remember(recent,e);
        // Vibration and contact bursts must not evict paid hit-count evidence.
        if (e.kind().equals("damage")) remember(wounds,e);
        return true;
    }
    private void remember(Map<String,Deque<Event>> history, Event e) {
        var queue = history.computeIfAbsent(e.sourceRef(), key -> new ArrayDeque<>());
        while (queue.size() >= Math.min(128,config.current().mindInboxCapacity())) queue.removeFirst();
        queue.addLast(e);
    }
    List<Event> recent(String ref) {
        return window(recent.get(ref));
    }
    private List<Event> window(Deque<Event> entries) {
        if (entries==null) return List.of();
        while (entries.size()>Math.min(128,config.current().mindInboxCapacity())) entries.removeFirst();
        return entries.stream().filter(e -> world.now-e.seenTick() < 200).toList();
    }
    void sampleSight(String observer,String target) {
        sight.sample(observer,target,world.now,perception.authorized(observer,SensoryChannel.SEE_THROUGH)
                && world.sight().visible(world.entity(observer).orElse(null),world.entity(target).orElse(null)));
    }
    RuleEvalContext ruleContext(String ref, JsonObject facts) {
        var channels = EnumSet.noneOf(SensoryChannel.class);
        for (var c : SensoryChannel.values()) if (perception.authorized(ref,c)) channels.add(c);
        var hits = new JsonArray();
        var losses = new JsonArray();
        var contacts = new JsonArray();
        if (channels.contains(SensoryChannel.SELF_DAMAGE_EVENT)) for (Event event : window(wounds.get(ref))) {
            var age = new JsonObject();
            age.addProperty("age",world.now - event.seenTick());
            var data = event.payload();
            hits.add(age);
            if (data.has("net_hp_loss")) {
                var loss = age.deepCopy();
                loss.add("loss",data.get("net_hp_loss"));
                losses.add(loss);
            }
        }
        if (channels.contains(SensoryChannel.BLOCK_CONTACT)) for (Event event : recent(ref)) {
            if (!event.kind().equals("block_contact")) continue;
            var age = new JsonObject();
            age.addProperty("age",world.now - event.seenTick());
            contacts.add(age);
            facts.add("outcome",event.payload().get("outcome"));
            facts.add("coarse_hardness",event.payload().get("coarse_hardness"));
        }
        facts.add("hits",hits);
        facts.add("losses",losses);
        facts.add("contacts",contacts);
        if (channels.contains(SensoryChannel.MIND_SIGNAL)) {
            var signals=new JsonArray();
            var ids=new HashSet<String>();
            for (String node:contactBursts.keySet()) {
                if (!minds.online(node) || !perception.inRegion(ref,node)) continue;
                for (var event:contactBursts.get(node)) {
                    long age=world.now-event.seenTick();
                    if (age<0 || age>=200 || !ids.add(event.eventId())) continue;
                    var row=new JsonObject();
                    row.addProperty("event_id",event.eventId());
                    row.addProperty("kind",event.kind());
                    row.addProperty("age",age);
                    signals.add(row);
                }
            }
            facts.add("mind_contacts",signals);
        }
        if (channels.contains(SensoryChannel.SQUAD_LEDGER))
            legion.confirmedLossRatio(ref).ifPresent(value -> facts.addProperty("loss_ratio",value));
        var ally = perception.ally(ref).orElse(null);
        if (ally != null && channels.contains(SensoryChannel.SELF_HP)) {
            facts.addProperty("hp",ally.hp());
            facts.addProperty("hp_max",ally.max());
        }
        return new RuleEvalContext(ref,world.now,channels,ally == null ? Set.of() : world.capabilities(ally.type().species()),config.current(),facts);
    }
    JsonObject comparison(JsonObject filter) {
        var rows = new JsonArray();
        for (var key : recent.keySet()) {
            if (filter.has("unit_ref") && !key.equals(id(filter,"unit_ref"))
                    || filter.has("species") && !world.species(key).equals(string(filter,"species"))
                    || !perception.authorized(key,SensoryChannel.NET_HP_LOSS)) continue;
            var events = window(wounds.get(key)).stream().filter(e -> e.payload().has("net_hp_loss")).toList();
            if (events.isEmpty()) continue;
            var row = new JsonObject();
            row.addProperty("unit_ref",key);
            row.addProperty("trial",behavior.trialUnits().contains(key));
            row.addProperty("hits",events.size());
            row.addProperty("net_hp_loss",events.stream().mapToDouble(e -> reading(e.payload(),"net_hp_loss")).sum());
            rows.add(row);
            if (rows.size() == 20) break;
        }
        var out = new JsonObject();
        out.add("samples",rows);
        return out;
    }
    boolean behaviorAlert(String node,String unit,String tag,long tick) {
        if (tick!=world.now || !minds.online(node) || !perception.inRegion(unit,node)) return false;
        String key="alert"+ ++alertSeq;
        core.overview().deliver(new Entry(key,"alert",node,tick,tick,tick+1200,0,false),capacity());
        var signal=new JsonObject();
        signal.addProperty("kind","alert");
        signal.addProperty("channel","mind_signal");
        signal.addProperty("unit_ref",unit);
        signal.addProperty("tag",tag);
        minds.rules().signal(node,key,signal,tick);
        minds.behaviorAlert(node,signal,tick);
        return true;
    }
    void alert(String ref, String kind, long now) {
        String key = "alert" + ++alertSeq;
        core.overview().deliver(new Entry(key,"alert",id(ref),now,now,now+1200,0,false),capacity());
        if (minds.online(ref)) {
            var facts = new JsonObject();
            facts.addProperty("kind",id(kind));
            minds.rules().signal(ref,key,facts,now);
        }
    }

    private int capacity() {
        return (int)Math.min(4096L, 256L + Math.min(128,config.current().mindInboxCapacity()) * (long)(1 + minds.onlineCount()));
    }
    private void syncCatalog(long now) {
        Set<String> valid = new HashSet<>();
        var index = core.overview();
        for (var row : perception.catalog(now)) {
            valid.add(row.ref());
            index.deliver(new Entry(row.ref(),"event",row.source(),row.seen(),row.receivedTick(),row.expiresTick(),
                    row.read() ? 0 : toFixed(config.current().costReadIntelBatchE()),row.read()),capacity());
        }
        for (var frame : vision.catalog(now)) {
            String ref = id(frame,"image_id");
            long seen = tick(frame,"captured_tick");
            valid.add(ref);
            index.deliver(new Entry(ref,"image",id(frame,"unit_ref"),seen,seen,tick(frame,"expires_tick"),
                    amount(frame,"price_e"),flag(frame,"read")),capacity());
        }
        for (String old : listed) if (!valid.contains(old)) index.revoke(old);
        listed.clear();
        listed.addAll(valid);
        if (perception.gap()) index.markGap();
    }
    boolean canReplayCatalog(JsonObject page) { return core.overview().current(page); }

    @Override public void committed(ToolRequest request, ToolResult result, long tick) {
        if (!active()) return;
        try {
            if (result.accepted() && !result.replay() && result.error()==null && Boolean.TRUE.equals(result.applied())
                    && (request.op().equals("deploy_and_produce") || request.op().equals("support_mind"))) {
                var data=result.privateResult();
                String order=request.orderId()==null ? request.requestId() : request.orderId();
                if (data.has("entity_refs") && order.equals(id(data,"order_id")))
                    world.settledOrgans(order,data.getAsJsonArray("entity_refs"));
            }
            desk.record(request,result,tick);
            if (result.accepted() && !result.replay()) publish(request,result,tick);
        } catch (RuntimeException | LinkageError invalidEvidence) {
            // The command already has a durable receipt. Never make the bridge repeat a native effect.
            publicationErrors++;
        }
    }
    private void publish(ToolRequest request,ToolResult result,long tick) {
        var data=result.privateResult();
        boolean intel=request.op().equals("read_intel") || request.op().equals("support_mind")
                && "observe_pulse".equals(string(request.args(),"ability"));
        if (request.op().equals("edit_behavior") && Set.of("template_create","template_update")
                .contains(string(request.args(),"action")) && data.has("available")
                && data.get("available").isJsonPrimitive() && data.getAsJsonPrimitive("available").isBoolean()
                && flag(data,"available") && (result.chargedE()>0 || result.chargedB()>0)) {
            minds.researchNode().ifPresent(ref -> world.settlement(request.requestId(),ref));
        }
        if (request.orderId() != null && Set.of("order_force","bombard_point").contains(request.op()))
            core.overview().deliver(new Entry(request.orderId(),"order","queen",tick,tick,request.expiresTick(),0,true),capacity());
        if (request.op().equals("read_image") || intel) syncCatalog(tick);
    }
    @Override public JsonObject panels() { return desk.panels(); }
    @Override public JsonObject spectator(long tick, String session, String renderer, JsonObject brief) {
        return spectator.snapshot(tick, session, renderer, brief);
    }
}
