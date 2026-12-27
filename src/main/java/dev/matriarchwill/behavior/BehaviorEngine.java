package dev.matriarchwill.behavior;

import com.google.gson.*;
import dev.matriarchwill.api.*;
import dev.matriarchwill.api.WorldBridgePort.BlockPos;
import dev.matriarchwill.core.*;
import dev.matriarchwill.registry.*;
import java.util.*;
import java.util.function.Consumer;
import static dev.matriarchwill.behavior.DefaultBehaviorBlocks.*;
import static dev.matriarchwill.core.Protocol.*;
import static dev.matriarchwill.tactics.MilitaryToolHandlers.*;

public final class BehaviorEngine implements BehaviorService {
    public interface Access {
        boolean researchOnline();
        boolean directOrTrial(String ref);
        boolean connected(String ref);
        String species(String ref);
        Set<UnitCapability> capabilities(String species);
        /** Only authorized, delivered sample and control records. */
        JsonObject comparison(JsonObject filter);
        boolean eligibleNewborn(String unit, String species);
    }
    record Template(String species, int version, List<PriorityRule> rules, boolean withdrawn) {}
    record Trial(String species, List<PriorityRule> rules, long b, long e) {}
    record Version(String id, int rev) {}
    final Map<String, Trial> trials = new LinkedHashMap<>();
    final Map<Version, Template> templates = new HashMap<>();
    final Map<String, Integer> latest = new HashMap<>();
    final Map<Version, Integer> reserves = new HashMap<>();
    final Map<String, Version> bindings = new HashMap<>();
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

    @Override public List<TacticalDirective> evaluate(RuleEvalContext c, List<PriorityRule> rules) {
        for (var rule : rules.stream().sorted(Comparator.comparingInt(PriorityRule::priority)).toList()) {
            try {
                boolean ok = true;
                for (var raw : rule.conditions()) {
                    var b = normalized(raw);
                    var cond = blocks.findCondition(b.id()).orElseThrow(Protocol::invalid);
                    if (!c.channels().containsAll(cond.requiredChannels()) || !cond.evaluate(c, b.params())) {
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
                return List.copyOf(compiled);
            } catch (IllegalArgumentException | IllegalStateException invalid) { return List.of(); }
        }
        return List.of();
    }

    private List<PriorityRule> rules(String unit) {
        if (!access.connected(unit)) return List.of();
        Trial t = trials.get(unit);
        if (t != null && access.directOrTrial(unit) && t.species.equals(access.species(unit))) return t.rules;
        Template bound = templates.get(bindings.get(unit));
        return bound == null || bound.withdrawn || !bound.species.equals(access.species(unit)) ? List.of() : bound.rules;
    }
    void invalidate(String unit) {
        slots.remove(unit);
        nextEval.remove(unit);
    }
    public List<TacticalDirective> update(RuleEvalContext c, boolean urgent) {
        String unit = c.unitRef();
        List<PriorityRule> active = rules(unit);
        if (active.isEmpty()) { invalidate(unit); return List.of(); }
        if (urgent || c.nowTick() >= nextEval.getOrDefault(unit,0L)) {
            slots.put(unit,evaluate(c,active));
            nextEval.put(unit,c.nowTick() + c.governance().ruleEvalIntervalTicks());
        }
        var current = slots.getOrDefault(unit,List.of());
        for (var d : current) {
            if (c.nowTick() >= d.expiresTick() || !blocks.findAction(d.actionId()).orElseThrow().supports(c.capabilities())
                    || priority(d.params()) && c.governance().structureGriefMode() != GriefMode.HARDCORE) {
                invalidate(unit);
                return List.of();
            }
        }
        return current;
    }
    @Override public boolean templateAvailable(String id, int rev) {
        var template = templates.get(new Version(id,rev));
        return template != null && !template.withdrawn;
    }

    private record Saved(Map<String,Trial> trials, Map<Version,Template> templates, Map<String,Integer> latest,
                         Map<Version,Integer> reserves, Map<String,Version> bindings,
                         Map<String,BehaviorToolHandler.Installment> installments) {}
    private static final Gson STORAGE = new GsonBuilder().enableComplexMapKeySerialization().create();

    public JsonObject snapshot() {
        return STORAGE.toJsonTree(new Saved(trials, templates, latest, reserves, bindings, handler.installments)).getAsJsonObject();
    }
    public void restore(JsonObject tree) {
        require(trials.isEmpty() && templates.isEmpty());
        var saved = STORAGE.fromJson(tree, Saved.class);
        saved.latest.forEach((id, rev) -> require(saved.templates.containsKey(new Version(id(id), rev))));
        saved.reserves.forEach((v, count) -> require(count >= 0 && saved.templates.containsKey(v)));
        require(saved.templates.keySet().containsAll(saved.bindings.values()));
        trials.putAll(saved.trials);
        templates.putAll(saved.templates);
        latest.putAll(saved.latest);
        reserves.putAll(saved.reserves);
        bindings.putAll(saved.bindings);
        handler.installments.putAll(saved.installments);
    }
    public Set<String> managed() {
        var refs = new LinkedHashSet<>(trials.keySet());
        refs.addAll(bindings.keySet());
        return refs;
    }
    public Set<String> trialUnits() { return Set.copyOf(trials.keySet()); }
    public Map<String,Integer> versions() { return Map.copyOf(latest); }
    public boolean finalized(String species, String id, int rev) {
        Template t = templates.get(new Version(id,rev));
        return t != null && !t.withdrawn && t.species.equals(species);
    }
    public boolean inherit(String unit, String id) {
        int rev = latest.getOrDefault(id,0);
        String species = access.species(unit);
        if (!finalized(species,id,rev) || !access.eligibleNewborn(unit,species) || bindings.containsKey(unit)) return false;
        bindings.put(unit, new Version(id,rev));
        invalidate(unit);
        return true;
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
    private record AttemptKey(String ref, String action, BlockPos pos) {}
    private final Map<AttemptKey, Integer> attempts = new HashMap<>();

    /** Called only for a physical surface. An in-flight launch alone does not count as contact. */
    public boolean attempt(TacticalDirective d, RuleEvalContext c, Contact surface, NativeAttempt nativeAction) {
        String unit = d.unitRef();
        boolean wall = d.actionId().equals("bombard_wall");
        if (!unit.equals(c.unitRef()) || !update(c,false).contains(d) || c.nowTick() >= d.expiresTick()
                || !wall && !d.actionId().equals("breach_path") || !c.channels().contains(SensoryChannel.BLOCK_CONTACT)
                || wall && surface.betterLiveTarget) return false;
        var caps = c.capabilities();
        boolean method = wall ? "projectile".equals(surface.method) && surface.projectile != null
                : "break".equals(surface.method) && caps.contains(UnitCapability.CAN_BREAK_BLOCK)
                || "explosion".equals(surface.method) && caps.contains(UnitCapability.CAN_EXPLODE);
        if (!method) return false;
        var key = new AttemptKey(unit,d.actionId(),surface.pos);
        String field = wall ? "max_salvos" : "max_attempts";
        int limit = d.params().has(field) ? integer(d.params(),field) : 1;
        if (attempts.getOrDefault(key,0) >= limit) return false;
        attempts.merge(key,1,Integer::sum);
        if (!guard.permits(surface.level, surface.pos, surface.actor, surface.radius, priority(d.params()),
                false, c.governance().structureGriefMode())) {
            feedback(unit, surface, new Result(ContactOutcome.PROTECTED,c.nowTick()));
            return false;
        }
        var done = new boolean[1];
        nativeAction.perform(result -> {
            if (done[0] || result == null || result.tick < c.nowTick()) return;
            done[0] = true;
            if (result.outcome == ContactOutcome.BROKEN) attempts.remove(key);
            feedback(unit,surface,result);
        });
        return true;
    }

    private void feedback(String unit, Contact contact, Result result) {
        if (!perception.authorized(unit,SensoryChannel.BLOCK_CONTACT)) return;
        if (reporter != null && !contact.method.equals("projectile")) {
            reporter.record(unit,contact,result);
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

    JsonObject catalog(String species, GriefMode mode) {
        var out = new JsonObject();
        var conditions = new JsonArray();
        var actions = new JsonArray();
        for (var c : blocks.listConditions()) {
            var entry = new JsonObject();
            entry.addProperty("id",c.id());
            if (c.id().equals("self_hp_lt")) entry.addProperty("ratio_alias","self_hp_ratio_lt");
            entry.add("params",c.paramSchema());
            entry.add("channels",strings(c.requiredChannels().stream().map(SensoryChannel::wire).sorted().toList()));
            conditions.add(entry);
        }
        for (var a : blocks.listActions()) {
            var entry = new JsonObject();
            entry.addProperty("id",a.id());
            entry.add("params",a.paramSchema());
            entry.addProperty("tier",a.pricingTier().wire());
            entry.add("conflicts",strings(a.conflictTags()));
            entry.add(a.id().equals("breach_path") ? "any_of" : "all_of",
                    strings(a.requiredCapabilities().stream().map(UnitCapability::wire).sorted().toList()));
            if (species != null) entry.addProperty("supported",a.supports(access.capabilities(species)));
            if (a.griefSensitive()) entry.addProperty("allow_visible_priority", mode == GriefMode.HARDCORE);
            actions.add(entry);
        }
        out.add("if",conditions);
        out.add("then",actions);
        out.addProperty("structure_grief_mode",mode.wire());
        return out;
    }
}
