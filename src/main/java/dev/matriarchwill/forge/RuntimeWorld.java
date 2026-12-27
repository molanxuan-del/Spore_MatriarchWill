package dev.matriarchwill.forge;

import com.google.gson.*;
import dev.matriarchwill.api.WorldBridgePort;
import dev.matriarchwill.behavior.*;
import dev.matriarchwill.config.GovernanceSnapshot;
import dev.matriarchwill.core.*;
import dev.matriarchwill.core.Envelope.*;
import dev.matriarchwill.economy.QueenLedger;
import dev.matriarchwill.evolution.EvolutionLab;
import dev.matriarchwill.feedback.FeedbackServiceImpl;
import dev.matriarchwill.fire.BombardmentManager;
import dev.matriarchwill.fire.FireSupport;
import dev.matriarchwill.hatch.*;
import dev.matriarchwill.mind.*;
import dev.matriarchwill.perception.*;
import dev.matriarchwill.registry.*;
import dev.matriarchwill.spore.*;
import dev.matriarchwill.tactics.LegionManager;
import dev.matriarchwill.vision.VisionDesk;
import java.nio.file.Path;
import java.util.*;
import java.util.function.IntSupplier;
import static dev.matriarchwill.core.Protocol.*;

/** World-dependent operations. Forge and the offline driver share all policy, pricing and settlement. */
abstract class RuntimeWorld implements WorldBridgePort, LegionManager.Field, BombardmentManager.Battery,
        BehaviorEngine.Access, EvolutionLab.Authority, DeploymentQuoter.Catalog, ProductionManager.Port,
        MindRuleEngine.Actions, MindNetworkManager.Support {
    final Path root;
    final SessionAuthManager auth;
    final GovernanceProvider config;
    QueenAssembly stack;
    long now;
    int towers;
    private SpawnParams local;

    RuntimeWorld(Path path, SessionAuthManager auth, GovernanceProvider config) {
        this.root = path.resolve("matriarchwill");
        this.auth = auth;
        this.config = config;
    }

    abstract ModAdapter adapter();
    abstract StructureGriefGuard.Surface surface();
    abstract MindNetworkManager.Accounts accounts();
    abstract FeedbackServiceImpl.Port feedback();
    abstract MentalDomainScanner.Inventory inventory();
    abstract SeeThroughEvaluator.Sight sight();
    abstract VisionDesk.Renderer localRenderer();
    abstract boolean undoReadHeat(float heat);
    abstract Optional<VisionDesk.Eye> eye(String ref);
    abstract SporeCoolingController controller(IntSupplier online);
    abstract DeploymentQuoter.Site queenSite();
    abstract BlockPos supplyPosition(String ref);
    abstract List<Boolean> tendrils();
    abstract boolean newborn(String unit);
    abstract void install();
    void observeHatches() { }
    void settledOrgans(String order,JsonArray refs) { }
    abstract void uninstall();
    abstract void refresh(boolean end);
    abstract void evaluate();
    abstract JsonObject privateState();
    abstract void restorePrivate(JsonObject state);
    abstract void newReign(JsonObject previous);
    abstract void review(String order);
    abstract void settlement(String key, String node);
    dev.matriarchwill.feedback.FeedbackServiceImpl.Evidence evidenceFor(String ref) {
        var recent=stack.recent(ref);
        for (int i=recent.size()-1;i>=0;i--) {
            var event=recent.get(i);
            if ("enemy".equals(event.kind())) return dev.matriarchwill.feedback.FeedbackServiceImpl.Evidence.OBSERVER_SEEN;
            if ("block_contact".equals(event.kind()) && "broken".equals(string(event.payload(),"outcome")))
                return dev.matriarchwill.feedback.FeedbackServiceImpl.Evidence.PASSAGE_SEEN;
        }
        return null;
    }

    private record ActionEvidence(String unit,LegionManager.Command command,long tick,boolean expanded) {}
    private final List<ActionEvidence> performed=new ArrayList<>();
    void performed(String ref,LegionManager.Command command,boolean expanded) {
        if (command.orderId()!=null && command.orderId().equals(stack.legion.orderOf(ref)))
            performed.add(new ActionEvidence(ref,command,now,expanded));
    }
    /** Submit only this tick's own action after the legion has recorded the matching execution. */
    void confirmActions() {
        for (var row : performed) {
            var command=row.command();
            if (row.tick()!=now || !connected(row.unit())) continue;
            String order=command.orderId();
            int rev=command.revision();
            if (row.expanded()) stack.legion.observed(order,rev,row.unit(),"expanded",null,now);
            else if (command.visibleTarget()!=null) {
                var seen=unit(row.unit()).orElseThrow().witnesses();
                if (seen.stream().anyMatch(w -> w.ref().equals(command.visibleTarget())))
                    stack.legion.observed(order,rev,row.unit(),"engaged",command.visibleTarget(),now);
            } else if (stack.perception.authorized(row.unit(),SensoryChannel.SELF_POS)) {
                if (command.type()==OrderType.RETREAT)
                    stack.legion.observed(order,rev,row.unit(),"retreated",null,now);
                else if (!stack.legion.observed(order,rev,row.unit(),"arrived",null,now))
                    stack.legion.observed(order,rev,row.unit(),"entered_area",null,now);
            }
        }
        performed.clear();
    }
    boolean resumeCooling(SporeCoolingController controller) {
        return entity("queen").filter(q -> controller.resume(q)).isPresent();
    }

    @Override public int onlineMinds() { return stack.minds.onlineCount(); }
    @Override public int towers() { return towers; }
    @Override public boolean online(String node) { return stack.active() && stack.minds.online(node); }
    @Override public boolean researchOnline() { return stack.minds.researchNode().isPresent(); }
    @Override public boolean connected(String ref) {
        return stack.active() && unit(ref).filter(LegionManager.Soldier::connected).isPresent();
    }
    ModAdapter primary() { return stack.adapters.find(adapter().adapterId()).orElseThrow(); }
    @Override public String species(String ref) {
        return entity(ref).map(stack.adapters::classify).map(SpeciesClassification::species).orElse("unknown");
    }
    @Override public Set<UnitCapability> capabilities(String species) {
        return stack.adapters.describe(species).capabilities();
    }
    @Override public UnitTier tier(String species) { return stack.adapters.describe(species).tier(); }
    @Override public boolean discovered(String species) { return stack.perception.discovered(species); }
    @Override public String displayedSpecies(String species) { return stack.perception.displayedSpecies(species); }
    @Override public int templateVersion(String species,String id) {
        int rev=stack.behavior.versions().getOrDefault(id,0);
        return finalized(species,id,rev) ? rev : 0;
    }
    @Override public boolean templateAvailable(String species,String id,int rev) { return finalized(species,id,rev); }
    @Override public boolean inherit(String unit,String id,int rev) { return stack.behavior.inherit(unit,id,rev); }
    @Override public boolean refundUndrawn(String node,String batch,long b,long e) {
        requireMainThread();
        return stack.active() && !stack.core.ledger().needsReview(stack.scope,batch) && stack.ledger.refundResearch(b,e);
    }
    @Override public boolean finalized(String species, String template, int version) {
        return stack.behavior.finalized(species,template,version);
    }
    @Override public boolean templateAvailable(String species, String template) {
        return finalized(species, template, stack.behavior.versions().getOrDefault(template,0));
    }
    @Override public void inherit(String successor, String template) {
        stack.behavior.inherit(successor,template);
    }
    @Override public boolean eligibleNewborn(String unit, String species) {
        return stack.active() && newborn(unit) && species.equals(species(unit))
                && stack.adapters.describe(species).directEligible();
    }
    @Override public boolean authorized(String source, String node, long tick) {
        return tick == now && online(node) && species(source).equals("spore:inf_human")
                && connected(source) && inRegion(node,source);
    }
    boolean inRegion(String node, String ref) {
        var ally = stack.perception.ally(ref).orElse(null);
        return ally != null && stack.minds.activeSample(node).filter(s -> stack.perception.inRegion(ref,s.region())).isPresent();
    }
    boolean trialFree() {
        return stack.behavior.trialUnits().stream().noneMatch(stack.behavior::trialOnly);
    }
    @Override public String trialSeat(String ref) {
        if (!connected(ref)) return null;
        return stack.minds.researchNode().filter(node -> inRegion(node,ref))
                .map(node -> stack.scope.worldKey()+"/"+stack.scope.queenEpoch()+"/"+node+"/"+stack.minds.researchRevision())
                .orElse(null);
    }
    @Override public boolean directOrTrial(String ref) {
        if (!connected(ref)) return false;
        if (stack.legion.isDirect(ref)) return !stack.ledger.upkeep().frozen(stack.ledger.slots(config.current())).contains(ref);
        return trialSeat(ref)!=null && (trialFree() || stack.behavior.trialOnly(ref));
    }
    @Override public JsonObject comparison(JsonObject filter) {
        return stack.comparison(filter);
    }
    @Override public long quotePreparation(Set<String> army, Set<String> direct, GovernanceSnapshot g) {
        var tiers=new HashMap<String,UnitTier>();
        for (var ref:army) tiers.put(ref,tier(species(ref)));
        for (var ref:direct) tiers.computeIfAbsent(ref,k -> tier(species(k)));
        return stack.ledger.upkeep().quotePreparation(army,direct,tiers,g);
    }
    @Override public boolean roster(Set<String> army, Set<String> direct, Set<String> retired) {
        return rosterFunded(army,direct,retired,0);
    }
    @Override public boolean rosterFunded(Set<String> army, Set<String> direct, Set<String> retired,long paid) {
        return stack.ledger.upkeep().replace(army,direct,retired,ref -> tier(species(ref)),config.current(),
                needed -> needed==paid);
    }
    @Override public boolean canTakeover(String unit) { return connected(unit); }
    boolean executing(String unit,String order) { return connected(unit); }
    @Override public boolean takeoverFits(String unit,String order,long tick,dev.matriarchwill.fire.QueenHeat.Charge cost) {
        return tick==now && executing(unit,order) && stack.heat.takeoverFits(order,tick,cost);
    }
    @Override public boolean postTakeover(String unit,String order,long tick,dev.matriarchwill.fire.QueenHeat.Charge cost) {
        return tick==now && executing(unit,order) && stack.heat.takeover(order,tick,cost);
    }
    @Override public long normalPreparationTicks(String ref) {
        return config.current().hatchTicks(tier(species(ref)));
    }

    @Override public List<String> expand(String unitOrTeam) { return stack.legion.expand(unitOrTeam); }
    @Override public boolean heatFits(float heat) { return stack.heat.fits(heat); }
    @Override public boolean heat(float delta) { return stack.heat.post(delta); }
    @Override public final Optional<BombardmentManager.Mount> inspect(String ref,FireSupport.Point point) {
        requireMainThread();
        if (!connected(ref)) return Optional.empty();
        var actor=entity(ref).orElse(null);
        var owner=stack.adapters.owner(species(ref)).orElse(null);
        if (actor==null || !(owner instanceof BombardmentManager.WeaponAdapter weapon) || !owner.isAvailable())
            return Optional.empty();
        return weapon.inspectWeapon(actor,point).filter(m -> m.actor()==actor && m.adapter()==owner
                && m.level()!=null && m.level()==level(auth.dimension()).orElse(null));
    }
    @Override public final void advance(String ref,FireSupport.Point point,BombardConfig cfg) {
        inspect(ref,point).filter(BombardmentManager.Mount::intact)
                .ifPresent(m -> ((BombardmentManager.WeaponAdapter)m.adapter()).advanceWeapon(m.actor(),point,cfg));
    }
    @Override public void debit(BudgetReservation ticket, long b, long e, float heat) {
        if (b != 0 || e != 0) stack.ledger.debit(ticket,b,e);
        if (!heat(heat)) review(ticket.requestId());
    }
    @Override public void unreserve(BudgetReservation ticket, long b, long e) {
        if (b != 0 || e != 0) stack.ledger.unreserve(ticket,b,e);
    }
    @Override public void release(BudgetReservation ticket) {
        if (ticket.reservedB()!=0 || ticket.reservedE()!=0) stack.ledger.release(ticket);
    }

    boolean producer(Object actor, OrganKind kind, SpawnParams p) {
        if (!stack.active() || entity(p.producerRef()).orElse(null) != actor) return false;
        boolean queen = p.producerRef().equals("queen");
        if (!queen && (!online(p.producerRef()) || kind == OrganKind.RECONSTRUCTOR)) return false;
        return stack.production.authorized(p) || !queen && p.equals(local) && kind == OrganKind.VERVA;
    }
    @Override public SpawnReceipt spawn(DeploymentQuoter.Plan plan, SpawnParams params) {
        requireMainThread();
        Object producer = entity(plan.site().producer()).orElse(null);
        var level = level(plan.site().dimension()).orElse(null);
        BlockPos at = plan.pos();
        if (producer == null || level == null || !producer(producer,plan.kind(),params) || at == null
                || !isLoaded(level,at) || stack.adapters.isProtectedBlock(level,at,producer))
            return new SpawnReceipt(params.orderId(),params.line(),params.attempt(),false,null,false,List.of(),PublicError.NOT_AVAILABLE);
        return stack.adapters.owner(plan.kind().id()).filter(ModAdapter::isAvailable)
                .map(port -> port.spawnControlledOrgan(level,plan.kind(),at,params))
                .orElseGet(() -> new SpawnReceipt(params.orderId(),params.line(),params.attempt(),false,null,false,List.of(),
                        PublicError.CAPABILITY_UNAVAILABLE));
    }
    @Override public SpawnReceipt spawnDirectedWomb(DeploymentQuoter.Plan plan,SpawnParams params) {
        require(plan.directedWomb() && params.count()==1 && params.producerRef().equals("queen"));
        return spawn(plan,params);
    }
    /** Only program placement may choose another site. Explicit points remain authoritative. */
    abstract BlockPos programSite(Object level, Object producer, BlockPos center, OrganKind kind, int line);
    private SpawnReceipt reinforceAt(Object level, MindNetworkManager.Sample node, SpawnParams params) {
        var actor = entity(node.ref()).orElse(null);
        var at = programSite(level,actor,node.pos(),OrganKind.VERVA,params.line());
        if (at == null || actor == null || stack.adapters.isProtectedBlock(level,at,actor))
            return new SpawnReceipt(params.orderId(),params.line(),params.attempt(),false,null,false,List.of(),PublicError.NOT_AVAILABLE);
        return stack.adapters.owner(OrganKind.VERVA.id()).orElseThrow().spawnControlledOrgan(level,OrganKind.VERVA,at,params);
    }
    @Override public boolean lockTemplate(String order,String template,int version,int count) {
        return stack.behavior.lockForProduction(order,template,version,count);
    }
    @Override public boolean templateLocked(String order,String species,String template,int version) {
        return stack.behavior.lockedFor(order,species,template,version);
    }
    @Override public boolean bind(String order,String unit,String species) {
        return stack.behavior.consumeProductionLock(order,unit,species);
    }
    @Override public Boolean bindingApplied(String order,String product,String template,int version) {
        return stack.behavior.bindingApplied(order,product,template,version);
    }
    @Override public void releaseTemplate(String order,int count) {
        stack.behavior.releaseProductionLock(order,count);
    }
    @Override public boolean captureAvailable(String node) {
        return captureAvailable(node,null);
    }
    @Override public boolean captureAvailable(String node,String requested) {
        return camera(node,requested).isPresent();
    }
    private Optional<String> camera(String node,String requested) {
        if (!online(node) || !stack.vision.rendererAvailable()) return Optional.empty();
        return stack.perception.eyes().stream().filter(ref -> requested==null || requested.equals(ref))
                .filter(ref -> inRegion(node,ref) && eye(ref).isPresent()).findFirst();
    }

    @Override public void alert(String region, String kind, long tick) { stack.alert(region,kind,tick); }
    @Override public boolean capture(String node, JsonObject condition, long tick) {
        String requested = condition.has("unit_ref") ? id(condition,"unit_ref") : null;
        return tick==now && camera(node,requested).flatMap(ref -> stack.vision.requestCapture(ref,tick)).isPresent();
    }
    @Override public long unitCost(String species, GovernanceSnapshot g) {
        if (!discovered(species) || !stack.adapters.describe(species).directEligible() || tier(species)==UnitTier.CALAMITY
                || !available(OrganKind.VERVA,species)) return 0;
        return GovernanceSnapshot.toFixed(DeploymentQuoter.unitPrice(tier(species),g));
    }
    @Override public int reinforce(String node, String species, int limit) {
        var sample = stack.minds.activeSample(node).orElseThrow();
        var level = level(sample.dimension()).orElse(null);
        if (level == null || !online(node) || local != null) return 0;
        int added = 0;
        for (int i = 1; i <= limit; i++) {
            // MindRuleEngine has already prepaid this leg from the local account.
            local = new SpawnParams("local" + now, i, 1, node, species, null, null, null, 1);
            try {
                var receipt = reinforceAt(level,sample,local);
                if (receipt.added() == null) {
                    review(local.orderId());
                    throw new ProtocolException(PublicError.PENDING_REVIEW);
                }
                if (receipt.added()) {
                    stack.production.deliveries().register(local.orderId(),receipt.entityRef());
                    added++;
                }
            } finally { local = null; }
        }
        return added;
    }
    @Override public boolean canRevokeOrder(String node,String ref,String rally) {
        return online(node) && connected(ref) && inRegion(node,ref) && stack.legion.rally(rally).isPresent();
    }
    @Override public boolean retreat(String node,String ref,String rally) { return retreat(node,ref,rally,true); }
    @Override public boolean retreat(String node,String ref,String rally,boolean revoke) {
        if (!canRevokeOrder(node,ref,rally) || !stack.legion.pathPermit(now)) return false;
        if (revoke) stack.legion.retireOrders(ref);
        var cmd=new LegionManager.Command(OrderType.RETREAT,null,stack.legion.rally(rally).orElseThrow(),
                null,false,false,false,"local"+now,1);
        return issue(ref,cmd,true)==LegionManager.Execution.APPLIED;
    }

    private JsonObject pulse(MindNetworkManager.Sample node, String ability, JsonObject params) {
        require(ability.equals("observe_pulse") && online(node.ref()));
        only(params, "since_tick", "limit", "observer_ref", "target_ref");
        var args = params.deepCopy();
        args.addProperty("mode", "region");
        args.addProperty("region_ref",node.region());
        return args;
    }
    @Override public ToolQuote quote(ToolContext ctx, MindNetworkManager.Sample node, String ability, JsonObject params) {
        return stack.tools.find("read_intel").orElseThrow().quote(ctx,pulse(node,ability,params));
    }
    @Override public ToolOutcome apply(ToolContext ctx, MindNetworkManager.Sample node, String ability,
                                       JsonObject params, BudgetReservation ticket) {
        return stack.tools.find("read_intel").orElseThrow().execute(ctx,pulse(node,ability,params),ticket);
    }
}
