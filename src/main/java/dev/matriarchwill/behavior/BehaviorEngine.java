package dev.matriarchwill.behavior;

import com.google.gson.*;
import dev.matriarchwill.api.*;
import dev.matriarchwill.api.WorldBridgePort.BlockPos;
import dev.matriarchwill.core.*;
import dev.matriarchwill.registry.*;
import dev.matriarchwill.tactics.LegionManager;
import java.util.*;
import java.util.function.Consumer;
import java.util.function.Predicate;
import static dev.matriarchwill.behavior.DefaultBehaviorBlocks.*;
import static dev.matriarchwill.core.Protocol.*;
import static dev.matriarchwill.tactics.MilitaryToolHandlers.*;

public final class BehaviorEngine implements BehaviorService {
    public interface Access {
        boolean researchOnline();
        boolean directOrTrial(String ref);
        /** Reign, research node and assignment revision. Null outside that node's live region. */
        default String trialSeat(String ref) { return null; }
        boolean connected(String ref);
        String species(String ref);
        UnitTier tier(String species);
        Set<UnitCapability> capabilities(String species);
        default Set<SensoryChannel> channels(String species) {
            var caps = capabilities(species);
            var result = EnumSet.of(SensoryChannel.SELF_POS, SensoryChannel.SELF_HP, SensoryChannel.VISIBLE_TARGET,
                    SensoryChannel.RULE_STATE, SensoryChannel.SQUAD_LEDGER, SensoryChannel.MIND_SIGNAL);
            if (caps.contains(UnitCapability.HAS_UPLINK)) result.addAll(EnumSet.of(SensoryChannel.SELF_STATE,
                    SensoryChannel.NET_HP_LOSS, SensoryChannel.SELF_DAMAGE_EVENT));
            if (!Collections.disjoint(caps, EnumSet.of(UnitCapability.CAN_BREAK_BLOCK, UnitCapability.CAN_EXPLODE,
                    UnitCapability.HAS_RANGED, UnitCapability.HAS_EXPLOSIVE_RANGED))) result.add(SensoryChannel.BLOCK_CONTACT);
            return result;
        }
        default boolean abilityReadable(String species) {
            return "spore:howitzer".equals(species) || "spore:hindenburg".equals(species);
        }
        /** Only authorized, delivered sample and control records. */
        JsonObject comparison(JsonObject filter);
        boolean eligibleNewborn(String unit, String species);
    }
    record Template(String species, int version, List<PriorityRule> rules, boolean withdrawn) {}
    record Trial(String species, List<PriorityRule> rules, long b, long e) {}
    record Version(String id, int rev) {}
    final Map<String, Trial> trials = new LinkedHashMap<>();
    private final Map<String,String> activeTrialOwner=new HashMap<>();
    private final Set<String> directTrials=new HashSet<>();
    private LegionManager legion;
    public void bindLegion(LegionManager manager) {
        legion=Objects.requireNonNull(manager);
        legion.bindTrials(this::trialOnly,this::invalidate);
    }

    boolean mayGrant(String ref) {
        return legion!=null && access.connected(ref) && access.directOrTrial(ref)
                && (legion.isDirect(ref) || access.trialSeat(ref)!=null);
    }
    void grant(String ref) {
        if (legion.isDirect(ref)) {
            activeTrialOwner.values().removeIf(ref::equals);
            directTrials.add(ref);
            return;
        }
        String seat=Objects.requireNonNull(access.trialSeat(ref));
        directTrials.remove(ref);
        activeTrialOwner.entrySet().removeIf(e -> e.getValue().equals(ref) && !e.getKey().equals(seat));
        String prior=activeTrialOwner.put(seat,ref);
        if (prior!=null && !prior.equals(ref)) invalidate(prior);
        legion.restrictTrial(ref);
    }
    public boolean trialOnly(String ref) {
        return activeTrialOwner.containsValue(ref) && legion!=null && !legion.isDirect(ref);
    }
    private boolean authorizedTrial(String unit) {
        if (legion==null || !access.connected(unit)) return false;
        boolean owner=legion.isDirect(unit) ? directTrials.contains(unit)
                : unit.equals(activeTrialOwner.get(access.trialSeat(unit)));
        return owner && access.directOrTrial(unit);
    }
    final Map<Version, Template> templates = new HashMap<>();
    final Map<String, Integer> latest = new HashMap<>();
    final Map<Version, Integer> reserves = new HashMap<>();
    final Map<String, Version> bindings = new HashMap<>();
    private record ProductionLock(Version key, int count, int left) {}
    private final Map<String,ProductionLock> production = new HashMap<>();
    private final Map<String,String> productionOwners = new HashMap<>();
    private Predicate<String> speciesDiscovered = species -> true;
    boolean known(String species) { return speciesDiscovered.test(species); }
    public void speciesDiscovered(Predicate<String> predicate) { speciesDiscovered = Objects.requireNonNull(predicate); }

    final Access access;
    private final StructureGriefGuard guard;
    private final PerceptionService perception;
    private final BehaviorToolHandler handler;
    private final Map<String,List<TacticalDirective>> slots = new HashMap<>();
    private final Map<String,Long> nextEval = new HashMap<>();
    private long seq;
    BehaviorBlockRegistry blocks;

    public BehaviorEngine(ToolRegistry tools, BehaviorBlockRegistry blocks, Access access,
                          StructureGriefGuard guard, PerceptionService perception) {
        this.access = access;
        this.guard = guard;
        this.perception = perception;
        registerBlocks(blocks);
        handler = new BehaviorToolHandler(tools,this);
    }
    @Override public List<QueenToolHandler> handlers() { return List.of(handler); }
    @Override public void registerBlocks(BehaviorBlockRegistry registry) {
        if (registry == blocks) return;
        DefaultBehaviorBlocks.register(registry);
        blocks = registry;
    }

    static PriorityRule.Block normalized(PriorityRule.Block b) {
        if (canonical(b.id()).equals(b.id())) return b;
        var p = b.params();
        p.addProperty("ratio", true);
        return new PriorityRule.Block(canonical(b.id()), p);
    }

    // One active version per unit. Replacing a trial/binding or revoking authority drops its whole history.
    private static final class History {
        final List<PriorityRule> version;
        final long since;
        final Map<String,Long> lastSeenTick = new HashMap<>();
        final Map<PriorityRule,Map<String,Long>> lastFiredTick = new IdentityHashMap<>();
        String targetKey() { return target == null ? "" : target; }
        final Map<PriorityRule,Map<String,Long>> nextAction = new IdentityHashMap<>();
        String target;
        Set<SensoryChannel> channels = Set.of();
        boolean visible;
        PriorityRule selected;
        long actionVersion;
        History(List<PriorityRule> version, long since) { this.version = version; this.since = since; }
    }
    private long versionSequence;
    private final Map<String,History> histories = new HashMap<>();

    private RuleEvalContext observe(RuleEvalContext c, History h) {
        var e = c.evidence();
        e.remove("unseen_ticks");
        h.channels = c.channels();
        h.visible = false;
        if (c.channels().contains(SensoryChannel.VISIBLE_TARGET)) {
            if (e.has("target_ref")) h.target = string(e,"target_ref");
            boolean visible = e.has("visible") && flag(e,"visible");
            h.visible = visible;
            if (visible && !e.has("target_ref")) h.target = "";
            if (visible) h.lastSeenTick.put(h.target,c.nowTick());
            Long seen = h.lastSeenTick.get(h.target);
            e.addProperty("ever_seen",seen != null);
            if (seen != null && !visible) e.addProperty("unseen_ticks",c.nowTick()-seen);
        } else {
            h.lastSeenTick.clear();
            h.target = null;
        }
        return new RuleEvalContext(c.unitRef(),c.nowTick(),c.channels(),c.capabilities(),c.governance(),e);
    }

    @Override public List<TacticalDirective> evaluate(RuleEvalContext c, List<PriorityRule> rules) {
        return evaluate(c,rules,null);
    }
    private List<TacticalDirective> evaluate(RuleEvalContext c, List<PriorityRule> rules, History h) {
        if (h != null) h.selected = null;
        for (var rule : rules.stream().sorted(Comparator.comparingInt(PriorityRule::priority)).toList()) {
            try {
                RuleEvalContext ctx = c;
                if (h != null) {
                    var facts = c.evidence();
                    facts.addProperty("elapsed_ticks",c.nowTick()-h.lastFiredTick.getOrDefault(rule,Map.of()).getOrDefault(h.targetKey(),h.since));
                    ctx = new RuleEvalContext(c.unitRef(),c.nowTick(),c.channels(),c.capabilities(),c.governance(),facts);
                }
                boolean ok = true;
                for (var raw : rule.conditions()) {
                    var b = normalized(raw);
                    var cond = blocks.findCondition(b.id()).orElseThrow(Protocol::invalid);
                    if (!c.channels().containsAll(cond.requiredChannels()) || !cond.evaluate(ctx, b.params())) {
                        ok = false;
                        break;
                    }
                }
                if (!ok) continue;
                var compiled = new ArrayList<TacticalDirective>();
                var tags = new HashSet<String>();
                for (var b : rule.actions()) {
                    ActionBlock action = blocks.findAction(b.id()).orElseThrow(Protocol::invalid);
                    require(action.supports(c.capabilities()) && Collections.disjoint(tags, action.conflictTags()));
                    tags.addAll(action.conflictTags());
                    compiled.add(action.compile(c, b.params()));
                }
                if (h != null) h.selected = rule;
                return List.copyOf(compiled);
            } catch (IllegalArgumentException | IllegalStateException invalid) { return List.of(); }
        }
        return List.of();
    }

    private List<PriorityRule> rules(String unit) {
        if (!access.connected(unit)) { invalidate(unit); return List.of(); }
        Trial t = trials.get(unit);
        if (t!=null && (directTrials.contains(unit) || activeTrialOwner.containsValue(unit))) {
            if (authorizedTrial(unit) && t.species.equals(access.species(unit))) return t.rules;
            invalidate(unit);
        }
        Template bound = templates.get(bindings.get(unit));
        return bound == null || bound.withdrawn || !bound.species.equals(access.species(unit)) ? List.of() : bound.rules;
    }
    public void invalidate(String unit) {
        activeTrialOwner.values().removeIf(unit::equals);
        directTrials.remove(unit);
        resetHistory(unit);
    }
    private void resetHistory(String unit) {
        histories.remove(unit);
        attempts.keySet().removeIf(key -> key.ref.equals(unit));
        slots.remove(unit);
        nextEval.remove(unit);
    }
    public List<TacticalDirective> update(RuleEvalContext c, boolean urgent) {
        String unit = c.unitRef();
        List<PriorityRule> active = rules(unit);
        if (active.isEmpty()) { invalidate(unit); return List.of(); }
        History h = histories.get(unit);
        if (h == null || h.version != active) {
            resetHistory(unit);
            histories.put(unit,h = new History(active,c.nowTick()));
        }
        String previous = h.target;
        boolean wasVisible = h.visible;
        if (!h.channels.equals(c.channels())) urgent = true;
        c = observe(c,h);
        if (urgent || wasVisible != h.visible || !Objects.equals(previous,h.target) || c.nowTick() >= nextEval.getOrDefault(unit,0L)) {
            PriorityRule prior = h.selected;
            slots.put(unit,evaluate(c,active,h));
            if (h.selected!=prior) h.actionVersion=++versionSequence;
            if (prior != null && h.selected != prior) attempts.keySet().removeIf(k ->
                    k.ref.equals(unit) && k.task.isEmpty() && k.rule==prior);
            nextEval.put(unit,c.nowTick() + c.governance().ruleEvalIntervalTicks());
        }
        var current = slots.getOrDefault(unit,List.of());
        for (var d : current) {
            if (c.nowTick() >= d.expiresTick() || !blocks.findAction(d.actionId()).orElseThrow().supports(c.capabilities())
                    || priority(d.params()) && c.governance().structureGriefMode() != GriefMode.HARDCORE) {
                slots.remove(unit);
                nextEval.remove(unit);
                return List.of();
            }
        }
        return current;
    }
    /** Stable across evaluation refreshes of the same rule, invalidated by every rule switch. */
    public long actionVersion(TacticalDirective d,long now) {
        var h=histories.get(d.unitRef());
        return h!=null && h.selected!=null && h.version==rules(d.unitRef()) && now<d.expiresTick()
                && slots.getOrDefault(d.unitRef(),List.of()).stream().anyMatch(slot -> slot==d) ? h.actionVersion : 0;
    }
    public boolean ready(TacticalDirective d,long now) {
        History h = histories.get(d.unitRef());
        return h != null && h.version == rules(d.unitRef()) && h.selected != null && now < d.expiresTick()
                && slots.getOrDefault(d.unitRef(),List.of()).stream().anyMatch(slot -> slot == d)
                && now >= h.nextAction.getOrDefault(h.selected,Map.of()).getOrDefault(d.actionId(),0L);
    }
    /** Execution acknowledgement, never called by a quote, mere match or denied path. */
    public boolean executed(TacticalDirective d,long now) {
        if (!ready(d,now)) return false;
        History h = histories.get(d.unitRef());
        h.lastFiredTick.computeIfAbsent(h.selected,key -> new HashMap<>()).put(h.targetKey(),now);
        if (d.params().has("cooldown_ticks")) h.nextAction.computeIfAbsent(h.selected,k -> new HashMap<>())
                .put(d.actionId(),now + integer(d.params(),"cooldown_ticks"));
        if (h.selected.conditions().stream().anyMatch(b -> b.id().equals("cooldown_elapsed"))) nextEval.put(d.unitRef(),now+1);
        return true;
    }

    @FunctionalInterface public interface AlertSink {
        boolean deliver(String node,String unit,String tag,long tick);
    }
    public boolean emitAlert(TacticalDirective d,String owningNode,long tick,AlertSink sink) {
        if (!"emit_alert".equals(d.actionId()) || !ready(d,tick) || owningNode==null
                || !perception.authorized(d.unitRef(),SensoryChannel.MIND_SIGNAL)) return false;
        if (!sink.deliver(owningNode,d.unitRef(),DefaultBehaviorBlocks.alertTag(d),tick)) return false;
        return executed(d,tick);
    }

    @Override public boolean templateAvailable(String id, int rev) {
        var template = templates.get(new Version(id,rev));
        return template != null && !template.withdrawn;
    }

    private record Saved(Map<String,Trial> trials, Map<Version,Template> templates, Map<String,Integer> latest,
                         Map<Version,Integer> reserves, Map<String,Version> bindings,
                         Map<String,BehaviorToolHandler.Installment> installments, Map<String,ProductionLock> production,
                         Map<String,String> activeTrialOwner,Set<String> directTrials,Map<String,String> productionOwners) {}
    private static final Gson STORAGE = new GsonBuilder().enableComplexMapKeySerialization().create();

    public JsonObject snapshot() {
        return STORAGE.toJsonTree(new Saved(trials, templates, latest, reserves, bindings, handler.installments, production,
                activeTrialOwner,directTrials,productionOwners)).getAsJsonObject();
    }
    public void restore(JsonObject tree) {
        require(trials.isEmpty() && templates.isEmpty());
        var saved = STORAGE.fromJson(tree, Saved.class);
        saved.latest.forEach((id, rev) -> require(saved.templates.containsKey(new Version(id(id), rev))));
        saved.reserves.forEach((v, count) -> require(count >= 0 && saved.templates.containsKey(v)));
        require(saved.templates.keySet().containsAll(saved.bindings.values()));
        trials.putAll(saved.trials);
        // Legacy saves contain drafts only. Never infer authority from their keys.
        if (saved.activeTrialOwner!=null) {
            require(trials.keySet().containsAll(saved.activeTrialOwner.values())
                    && new HashSet<>(saved.activeTrialOwner.values()).size()==saved.activeTrialOwner.size());
            activeTrialOwner.putAll(saved.activeTrialOwner);
        }
        if (saved.directTrials!=null) {
            require(trials.keySet().containsAll(saved.directTrials)
                    && Collections.disjoint(saved.directTrials,activeTrialOwner.values()));
            directTrials.addAll(saved.directTrials);
        }
        templates.putAll(saved.templates);
        latest.putAll(saved.latest);
        reserves.putAll(saved.reserves);
        bindings.putAll(saved.bindings);
        handler.installments.putAll(saved.installments);
        if (saved.production != null) saved.production.forEach((order,lock) -> {
            require(templates.containsKey(lock.key) && lock.left >= 0 && lock.left <= lock.count);
            production.put(id(order),lock);
        });
        if (saved.productionOwners!=null) saved.productionOwners.forEach((unit,order) -> {
            var lock=production.get(id(order));
            require(lock!=null && lock.left<lock.count && lock.key.equals(bindings.get(id(unit))));
            productionOwners.put(unit,order);
        });
    }
    public Set<String> managed() {
        var refs = new LinkedHashSet<>(trialUnits());
        refs.addAll(bindings.keySet());
        return refs;
    }
    public Set<String> trialUnits() {
        var result=new LinkedHashSet<>(activeTrialOwner.values());
        result.addAll(directTrials);
        for (var ref:List.copyOf(result)) {
            // Avoid directOrTrial here: the host uses trialUnits itself when checking the free seat.
            if (legion!=null && access.connected(ref) && (legion.isDirect(ref) ? directTrials.contains(ref)
                    : ref.equals(activeTrialOwner.get(access.trialSeat(ref))))) continue;
            invalidate(ref);
            result.remove(ref);
        }
        return Set.copyOf(result);
    }
    public Map<String,Integer> versions() { return Map.copyOf(latest); }
    public boolean finalized(String species, String id, int rev) {
        Template t = templates.get(new Version(id,rev));
        return t != null && !t.withdrawn && t.species.equals(species);
    }
    public boolean inherit(String unit, String id) {
        return inherit(unit,id,latest.getOrDefault(id,0));
    }
    public boolean inherit(String unit,String id,int rev) {
        String species = access.species(unit);
        if (!finalized(species,id,rev) || !access.eligibleNewborn(unit,species) || bindings.containsKey(unit)) return false;
        bindings.put(unit, new Version(id,rev));
        invalidate(unit);
        return true;
    }

    public int reservedCount(String templateId,int rev) {
        return reserves.getOrDefault(new Version(templateId,rev),0);
    }
    public boolean lockForProduction(String orderId,String templateId,int version,int count) {
        var key = new Version(id(templateId),version);
        var prior = production.get(id(orderId));
        if (prior != null) return prior.key.equals(key) && prior.count == count && prior.left > 0
                && templateAvailable(templateId,version);
        int available = reserves.getOrDefault(key,0);
        if (count <= 0 || available < count || !templateAvailable(templateId,version)
                || latest.getOrDefault(templateId,0) != version) return false;
        reserves.put(key,available-count);
        production.put(orderId,new ProductionLock(key,count,count));
        return true;
    }
    public boolean releaseProductionLock(String orderId) {
        var lock = production.get(orderId);
        return lock != null && releaseProductionLock(orderId,lock.left);
    }
    public boolean releaseProductionLock(String orderId,int failedLines) {
        var lock = production.get(orderId);
        if (lock == null || failedLines<=0 || failedLines>lock.left) return false;
        if (templateAvailable(lock.key.id,lock.key.rev)) reserves.merge(lock.key,failedLines,Math::addExact);
        production.put(orderId,new ProductionLock(lock.key,lock.count,lock.left-failedLines));
        return true;
    }
    public boolean lockedFor(String order,String species,String template,int version) {
        var lock=production.get(order);
        return lock!=null && lock.left>0 && lock.key.equals(new Version(template,version))
                && finalized(species,template,version);
    }
    public boolean consumeProductionLock(String orderId,String unitRef,String species) {
        var lock = production.get(orderId);
        if (lock == null || lock.left <= 0 || !finalized(species,lock.key.id,lock.key.rev)
                || !species.equals(access.species(unitRef)) || !inherit(unitRef,lock.key.id,lock.key.rev)) return false;
        production.put(orderId,new ProductionLock(lock.key,lock.count,lock.left-1));
        productionOwners.put(unitRef,orderId);
        return true;
    }
    /** A matching template alone cannot prove which order consumed the lock. */
    public Boolean bindingApplied(String order,String unit,String template,int version) {
        var lock=production.get(order);
        if (lock==null || !lock.key.equals(new Version(template,version))) return null;
        if (bindings.containsKey(unit)) return order.equals(productionOwners.get(unit))
                && lock.key.equals(bindings.get(unit)) && lock.left<lock.count ? Boolean.TRUE : null;
        return lock.left>0 && templateAvailable(template,version) ? Boolean.FALSE : null;
    }

    public boolean bindReserved(String id, int rev, String unit) {
        Version key = new Version(id,rev);
        Template t = templates.get(key);
        int count = reserves.getOrDefault(key,0);
        if (count <= 0 || t == null || t.withdrawn || bindings.containsKey(unit)
                || !t.species.equals(access.species(unit)) || !access.eligibleNewborn(unit,t.species)) return false;
        bindings.put(unit,key);
        reserves.put(key,count - 1);
        invalidate(unit);
        return true;
    }

    @Override public boolean permitsGrief(Object level, BlockPos pos, Object actor, float radius, boolean priority) {
        return guard.permits(level,pos,actor,radius,priority);
    }

    public record Contact(Object level, Object actor, BlockPos pos, String face, float radius, String method,
                          String projectile, HardnessTier hardness, String node, boolean betterLiveTarget) {}
    public record Result(ContactOutcome outcome, long tick) {}
    @FunctionalInterface public interface ContactReporter {
        void record(String unit, Contact contact, Result result);
    }
    private ContactReporter reporter;
    public void contactReporter(ContactReporter value) { reporter = Objects.requireNonNull(value); }
    @FunctionalInterface public interface NativeAttempt { void perform(Consumer<Result> onContact); }
    private record AttemptKey(String ref, String task, PriorityRule rule, String action, BlockPos pos) {}
    private final Map<AttemptKey, Integer> attempts = new HashMap<>();

    /** Native retreat before release is not a physical attempt and produces no contact report. */
    public void withdrawCharge(SwellIntent intent) {
        var history=histories.get(intent.unitRef());
        if (history==null || history.actionVersion!=intent.actionVersion()) return;
        String task=intent.orderId()==null ? "" : intent.orderId()+"/"+intent.orderVersion();
        var key=new AttemptKey(intent.unitRef(),task,history.selected,"breach_path",intent.targetPos());
        attempts.computeIfPresent(key,(ignored,count) -> count<=1 ? null : count-1);
    }

    @FunctionalInterface public interface ConfirmedAttempt { boolean perform(Consumer<Result> onContact); }

    /** Called only for a physical surface. An in-flight launch alone does not count as contact. */
    public boolean attempt(TacticalDirective d, RuleEvalContext c, Contact surface, NativeAttempt nativeAction) {
        return attemptConfirmed(d,c,"",surface,report -> {
            boolean[] touched = {false};
            nativeAction.perform(result -> { touched[0] = result != null; report.accept(result); });
            return touched[0];
        });
    }
    public boolean attemptConfirmed(TacticalDirective d, RuleEvalContext c, String task, Contact surface, ConfirmedAttempt nativeAction) {
        String unit = d.unitRef();
        task = task == null ? "" : task;
        boolean wall = d.actionId().equals("bombard_wall");
        if (!unit.equals(c.unitRef()) || !update(c,false).contains(d) || c.nowTick() >= d.expiresTick()
                || !wall && !d.actionId().equals("breach_path") || !c.channels().contains(SensoryChannel.BLOCK_CONTACT)
                || wall && surface.betterLiveTarget) return false;
        var caps = c.capabilities();
        boolean method = wall ? "projectile".equals(surface.method) && surface.projectile != null
                : "break".equals(surface.method) && caps.contains(UnitCapability.CAN_BREAK_BLOCK)
                || "explosion".equals(surface.method) && caps.contains(UnitCapability.CAN_EXPLODE);
        if (!method) return false;
        if (!ready(d,c.nowTick())) return false;
        var key = new AttemptKey(unit,task,histories.get(unit).selected,d.actionId(),surface.pos);
        String field = wall ? "max_salvos" : "max_attempts";
        int limit = d.params().has(field) ? integer(d.params(),field) : 1;
        if (attempts.getOrDefault(key,0) >= limit) return false;
        if (!guard.permitsAction(surface.level,surface.pos,surface.actor,surface.radius,d.params(),
                c.governance().structureGriefMode())) return false;
        var history = histories.get(unit);
        var done = new boolean[1];
        attempts.merge(key,1,Integer::sum);
        boolean launched = nativeAction.perform(result -> {
            if (done[0] || result == null || result.outcome == null || result.tick < c.nowTick()) return;
            done[0] = true;
            if (result.outcome == ContactOutcome.BROKEN && histories.get(unit)==history) attempts.remove(key);
            feedback(unit,surface,result);
        });
        if (!launched && !done[0]) {
            done[0] = true;
            attempts.computeIfPresent(key,(k,n) -> n <= 1 ? null : n-1);
            return false;
        }
        executed(d,c.nowTick());
        return true;
    }

    private void feedback(String unit, Contact contact, Result result) {
        if (!perception.authorized(unit,SensoryChannel.BLOCK_CONTACT)) return;
        if (reporter != null) {
            // The projectile observer is the authoritative physical contact. Do not publish it a second time.
            if (!contact.method.equals("projectile")) reporter.record(unit,contact,result);
            return;
        }
        var data = new JsonObject();
        var pos = new JsonObject();
        pos.addProperty("x",contact.pos.x());
        pos.addProperty("y",contact.pos.y());
        pos.addProperty("z",contact.pos.z());
        data.add("pos",pos);
        data.addProperty("face",contact.face);
        data.addProperty("action_method",contact.method);
        data.addProperty("outcome",result.outcome.wire());
        data.addProperty("coarse_hardness",contact.hardness.wire());
        if (contact.projectile != null) data.addProperty("projectile_type",contact.projectile);
        perception.stage(new EventBusSink.Event("contact" + ++seq,"block_contact",unit,contact.node,result.tick,data));
    }

    JsonObject catalog(String species, GriefMode mode, int hitLimit) {
        var out = new JsonObject();
        var conditions = new JsonArray();
        var actions = new JsonArray();
        for (var c : blocks.listConditions()) {
            var entry = new JsonObject();
            entry.addProperty("id",c.id());
            if (c.id().equals("self_hp_lt")) entry.addProperty("ratio_alias","self_hp_ratio_lt");
            var schema = c.paramSchema().deepCopy();
            if (c.id().equals("self_hit_count_ge"))
                schema.getAsJsonObject("properties").getAsJsonObject("count").addProperty("maximum",hitLimit);
            entry.add("params",schema);
            entry.add("channels",strings(c.requiredChannels().stream().map(SensoryChannel::wire).sorted().toList()));
            conditions.add(entry);
        }
        boolean hidden = species != null && !speciesDiscovered.test(species);
        for (var a : blocks.listActions()) {
            if (hidden && !Set.of(UnitCapability.CAN_MOVE,UnitCapability.CAN_ATTACK,UnitCapability.CAN_TARGET)
                    .containsAll(a.requiredCapabilities())) continue;
            var entry = new JsonObject();
            entry.addProperty("id",a.id());
            entry.add("params",a.paramSchema());
            entry.addProperty("tier",a.pricingTier().wire());
            entry.add("conflicts",strings(a.conflictTags()));
            entry.add(a.id().equals("breach_path") ? "any_of" : "all_of",
                    strings(a.requiredCapabilities().stream().map(UnitCapability::wire).sorted().toList()));
            if (species != null && !hidden) entry.addProperty("supported",a.supports(access.capabilities(species)));
            if (a.griefSensitive()) entry.addProperty("allow_visible_priority", mode == GriefMode.HARDCORE);
            actions.add(entry);
        }
        out.add("if",conditions);
        out.add("then",actions);
        out.addProperty("structure_grief_mode",mode.wire());
        return out;
    }

    private static JsonArray serializeRules(List<PriorityRule> rules) {
        JsonArray arr = new JsonArray();
        for (PriorityRule r : rules) {
            JsonObject row = new JsonObject();
            row.addProperty("priority", r.priority());
            JsonArray conds = new JsonArray();
            for (PriorityRule.Block c : r.conditions()) {
                JsonObject b = new JsonObject();
                b.addProperty("id", c.id());
                b.add("params", c.params());
                conds.add(b);
            }
            row.add("conditions", conds);
            JsonArray acts = new JsonArray();
            for (PriorityRule.Block a : r.actions()) {
                JsonObject b = new JsonObject();
                b.addProperty("id", a.id());
                b.add("params", a.params());
                acts.add(b);
            }
            row.add("actions", acts);
            arr.add(row);
        }
        return arr;
    }

    /** Local read-only spectator projection of finalized templates, single-unit trials and bindings. */
    public JsonObject spectatorBehavior() {
        JsonObject out = new JsonObject();
        JsonArray tplRows = new JsonArray();
        latest.forEach((id, rev) -> {
            Version key = new Version(id, rev);
            Template t = templates.get(key);
            if (t == null) return;
            JsonObject row = new JsonObject();
            row.addProperty("template_id", id);
            row.addProperty("version", t.version());
            row.addProperty("species", t.species());
            row.addProperty("withdrawn", t.withdrawn());
            row.addProperty("reserved_slots", reserves.getOrDefault(key, 0));
            row.add("rules", serializeRules(t.rules()));
            tplRows.add(row);
        });
        out.add("templates", tplRows);

        JsonArray trialRows = new JsonArray();
        trials.forEach((unitRef, tr) -> {
            JsonObject row = new JsonObject();
            row.addProperty("unit_ref", unitRef);
            row.addProperty("species", tr.species());
            row.addProperty("trial_only", trialOnly(unitRef));
            row.add("rules", serializeRules(tr.rules()));
            trialRows.add(row);
        });
        out.add("trials", trialRows);

        JsonObject bindMap = new JsonObject();
        bindings.forEach((unitRef, ver) -> {
            JsonObject b = new JsonObject();
            b.addProperty("template_id", ver.id());
            b.addProperty("version", ver.rev());
            bindMap.add(unitRef, b);
        });
        out.add("bindings", bindMap);
        return out;
    }
}
