package dev.matriarchwill.behavior;

import com.google.gson.*;
import dev.matriarchwill.behavior.BehaviorEngine.*;
import dev.matriarchwill.config.GovernanceSnapshot;
import dev.matriarchwill.core.*;
import dev.matriarchwill.registry.*;
import dev.matriarchwill.registry.PriorityRule.Block;
import dev.matriarchwill.tactics.MilitaryToolHandlers;
import java.util.*;
import static dev.matriarchwill.core.Protocol.*;

public final class BehaviorToolHandler extends MilitaryToolHandlers {
    private final BehaviorEngine engine;
    record Installment(String species, List<PriorityRule> rules, int base, long due) {}
    final Map<String,Installment> installments = new HashMap<>();

    public BehaviorToolHandler(ToolRegistry tools, BehaviorEngine engine) {
        super(tools,"edit_behavior");
        this.engine = engine;
    }

    public void speciesDiscovered(java.util.function.Predicate<String> predicate) {
        engine.speciesDiscovered(predicate);
    }

    private List<Block> parse(JsonObject row, String key, String species, Set<UnitCapability> caps, GriefMode mode) {
        require(row.has(key) && row.get(key).isJsonArray());
        var result = new ArrayList<Block>();
        var tags = new HashSet<String>();
        for (JsonElement item : row.getAsJsonArray(key)) {
            require(item.isJsonObject());
            var entry = item.getAsJsonObject();
            only(entry,"id","params");
            Block block = new Block(id(entry,"id"),object(entry,"params"));
            if (key.equals("conditions")) {
                block = BehaviorEngine.normalized(block);
                var test = engine.blocks.findCondition(block.id()).orElseThrow(Protocol::invalid);
                DefaultBehaviorBlocks.validate(test.paramSchema(),block.params());
                check(engine.access.channels(species).containsAll(test.requiredChannels()),PublicError.CAPABILITY_UNAVAILABLE);
                if (block.id().equals("self_state_is") && string(block.params(),"flag").equals("ability_ready"))
                    check(engine.access.abilityReadable(species),PublicError.CAPABILITY_UNAVAILABLE);
            } else {
                var action = engine.blocks.findAction(block.id()).orElseThrow(Protocol::invalid);
                if (action.griefSensitive()) DefaultBehaviorBlocks.validateTarget(block.params());
                DefaultBehaviorBlocks.validate(action.paramSchema(),block.params());
                check(action.supports(caps),PublicError.CAPABILITY_UNAVAILABLE);
                require(Collections.disjoint(tags,action.conflictTags()));
                tags.addAll(action.conflictTags());
                check(!DefaultBehaviorBlocks.priority(block.params()) || mode == GriefMode.HARDCORE,PublicError.PROTECTED_TARGET);
                if (action.id().equals("toggle_native_attack")) {
                    require(block.params().size() > 0);
                    check(!block.params().has("ranged") || caps.contains(UnitCapability.HAS_RANGED),PublicError.CAPABILITY_UNAVAILABLE);
                }
            }
            result.add(block);
        }
        return result;
    }

    private List<PriorityRule> rules(JsonObject a, String species, GriefMode mode) {
        require(a.has("rules") && a.get("rules").isJsonArray());
        var rules = new ArrayList<PriorityRule>();
        check(engine.known(species),PublicError.NOT_AVAILABLE);
        var caps = engine.access.capabilities(species);
        var tier=engine.access.tier(species);
        check(tier!=UnitTier.ORGANOID && tier!=UnitTier.UNKNOWN,PublicError.CAPABILITY_UNAVAILABLE);
        for (JsonElement item : a.getAsJsonArray("rules")) {
            require(item.isJsonObject());
            var row = item.getAsJsonObject();
            only(row,"priority","conditions","actions");
            rules.add(new PriorityRule(integer(row,"priority"),parse(row,"conditions",species,caps,mode),
                    parse(row,"actions",species,caps,mode)));
        }
        require(!rules.isEmpty() && rules.size() <= 32);
        return rules.stream().sorted(Comparator.comparingInt(PriorityRule::priority)).toList();
    }

    /** Ignore priority renumbering that preserves order and permutations of a conjunction. */
    private boolean same(List<PriorityRule> a, List<PriorityRule> b) {
        if (a.size() != b.size()) return false;
        for (int i = 0; i < a.size(); i++) {
            var left = a.get(i);
            var right = b.get(i);
            if (!left.actions().equals(right.actions())
                    || !new HashSet<>(left.conditions()).equals(new HashSet<>(right.conditions()))) return false;
        }
        return true;
    }

    private record Price(long b, long e) {}
    private static void checkHitCapacity(List<PriorityRule> rules, int limit) {
        for (var rule : rules) for (var block : rule.conditions())
            if (block.id().equals("self_hit_count_ge")) require(integer(block.params(),"count") <= limit);
    }
    private Price price(List<PriorityRule> old, List<PriorityRule> next, GovernanceSnapshot g) {
        if (same(old,next)) return new Price(0,0);
        PricingTier tier = next.size() > Math.max(old.size(),1) ? PricingTier.RULE : PricingTier.TWEAK;
        for (var rule : next) {
            if (old.contains(rule)) continue;
            for (var block : rule.actions()) {
                PricingTier level = engine.blocks.findAction(block.id()).orElseThrow().pricingTier();
                if (level.ordinal() > tier.ordinal()) tier = level;
            }
        }
        return switch (tier) {
            case TWEAK -> new Price(g.costBehaviorTweakB(),g.costBehaviorTweakE());
            case RULE -> new Price(g.costBehaviorRuleB(),g.costBehaviorRuleE());
            case ADVANCED -> new Price(g.costBehaviorAdvancedB(),g.costBehaviorAdvancedE());
        };
    }

    @Override protected Plan plan(ToolContext c, JsonObject a) {
        String action = string(a,"action");
        var g = c.governance();
        String species = a.has("species") ? string(a,"species") : null;
        int hitLimit = Math.min(128,g.mindInboxCapacity());
        if (action.equals("list_blocks")) return new Plan(0,0,t -> engine.catalog(species,g.structureGriefMode(),hitLimit));
        if (action.equals("compare")) {
            check(species==null || engine.known(species),PublicError.NOT_AVAILABLE);
            return new Plan(0,0,t -> engine.access.comparison(a.deepCopy()));
        }
        if (action.equals("unit_rule")) {
            String unit = id(a,"unit_ref");
            check(engine.mayGrant(unit),PublicError.NOT_AVAILABLE);
            String kind = engine.access.species(unit);
            check(engine.known(kind),PublicError.NOT_AVAILABLE);
            require(species == null || species.equals(kind));
            var rules = rules(a,kind,g.structureGriefMode());
            checkHitCapacity(rules,hitLimit);
            var old = engine.trials.get(unit);
            Price fee = price(old == null || !kind.equals(old.species()) ? List.of() : old.rules(),rules,g);
            return new Plan(fee.b,fee.e,t -> {
                if (old == null || !old.species().equals(kind) || !same(old.rules(),rules)) {
                    engine.trials.put(unit,new Trial(kind,rules,fee.b,fee.e));
                    engine.invalidate(unit);
                }
                engine.grant(unit);
                var out = new JsonObject();
                out.addProperty("unit_ref",unit);
                return out;
            });
        }
        boolean create = action.equals("template_create");
        String name = create && !a.has("template_id") ? c.request().requestId() : id(a,"template_id");
        int rev = engine.latest.getOrDefault(name,0);
        Version current = new Version(name,rev);
        Template old = engine.templates.get(current);
        if (action.equals("template_update") && old!=null) check(engine.known(old.species()),PublicError.NOT_AVAILABLE);
        check(create ? rev == 0 && (!a.has("expected_rev") || integer(a,"expected_rev") == 0)
                : rev > 0 && rev == integer(a,"expected_rev"),PublicError.STALE_ORDER);
        if (action.equals("template_withdraw")) {
            check(!old.withdrawn(),PublicError.STALE_ORDER);
            int stopped = Math.addExact(rev,1);
            return new Plan(0,0,t -> {
                engine.templates.replaceAll((key,value) -> key.id().equals(name)
                        ? new Template(value.species(),key.rev(),value.rules(),true) : value);
                engine.reserves.keySet().removeIf(key -> key.id().equals(name));
                engine.latest.put(name,stopped);
                engine.templates.put(new Version(name,stopped),new Template(old.species(),stopped,old.rules(),true));
                engine.bindings.forEach((unit,key) -> { if (key.id().equals(name)) engine.invalidate(unit); });
                installments.remove(name);
                return result(name,stopped,0);
            });
        }
        check(engine.access.researchOnline(),PublicError.NOT_AVAILABLE);
        if (action.equals("template_reserve")) {
            check(engine.known(old.species()) && engine.templateAvailable(name,rev),PublicError.NOT_AVAILABLE);
            require(species == null || species.equals(old.species()));
            return new Plan(0,0,t -> {
                var out = result(name,rev,0);
                out.addProperty("reserved_count",engine.reserves.merge(current,1,Math::addExact));
                return out;
            });
        }
        require(create || action.equals("template_update"));
        String kind = create ? string(a,"species") : old.species();
        if (create) check(engine.known(kind),PublicError.NOT_AVAILABLE);
        require(species == null || species.equals(kind));
        var pending = installments.get(name);
        var next = a.has("rules") ? rules(a,kind,g.structureGriefMode()) : pending != null ? pending.rules
                : old == null ? List.<PriorityRule>of() : old.rules();
        require(!next.isEmpty());
        checkHitCapacity(next,hitLimit);
        check(pending == null || pending.base == rev && pending.species.equals(kind) && same(next,pending.rules),
                PublicError.STALE_ORDER);
        var prior = old == null ? List.<PriorityRule>of() : old.rules();
        if (old != null && !old.withdrawn() && same(prior,next)) return new Plan(0,0,t -> result(name,rev,0));
        Price base = price(prior,next,g);
        var credit = engine.trials.entrySet().stream().filter(entry -> !a.has("unit_ref")
                        || id(a,"unit_ref").equals(entry.getKey()))
                .map(Map.Entry::getValue).filter(v -> kind.equals(v.species()) && same(v.rules(),next)).findFirst().orElse(null);
        long b = pending != null ? 0 : Math.max(0,base.b * g.templateFinalizeMult() - (credit == null ? 0 : credit.b()));
        long due = pending != null ? pending.due : Math.max(0,base.e * g.templateFinalizeMult() - (credit == null ? 0 : credit.e()));
        long e = a.has("installment_pay") && flag(a,"installment_pay")
                ? Math.min(due,Math.min(Math.max(1,base.e),c.request().capE() / FIXED_SCALE)) : due;
        check(due == 0 || e > 0,PublicError.BUDGET_LIMIT);
        int version = Math.addExact(rev,1);
        return new Plan(b,e,t -> {
            if (pending == null && credit != null) engine.trials.replaceAll((key,v) ->
                    v == credit ? new Trial(kind,next,0,0) : v);
            if (due > e) {
                installments.put(name,new Installment(kind,next,rev,due - e));
                return result(name,rev,due - e);
            }
            installments.remove(name);
            engine.latest.put(name,version);
            engine.templates.put(new Version(name,version),new Template(kind,version,next,false));
            return result(name,version,0);
        });
    }

    private JsonObject result(String name, int rev, long due) {
        var out = new JsonObject();
        out.addProperty("template_id",name);
        out.addProperty("rev",rev);
        out.addProperty("remaining_e",encodeFixed(GovernanceSnapshot.toFixed(due)));
        out.addProperty("available",due == 0 && engine.templateAvailable(name,rev));
        return out;
    }
}
