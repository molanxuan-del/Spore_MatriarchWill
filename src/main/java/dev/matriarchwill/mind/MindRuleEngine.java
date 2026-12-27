package dev.matriarchwill.mind;

import com.google.gson.*;
import dev.matriarchwill.config.GovernanceSnapshot;
import dev.matriarchwill.core.RuleKind;
import java.util.*;
import static dev.matriarchwill.core.Protocol.*;

/** END consumes authorized evidence. Local execution has no model or treasury port. */
public final class MindRuleEngine {
    public interface Actions {
        void alert(String region, String kind, long now);
        boolean capture(String node, JsonObject condition, long now);
        long unitCost(String species, GovernanceSnapshot config);
        /** Return the number of confirmed additions, never more than limit. */
        int reinforce(String node, String species, int limit);
        boolean retreat(String node, String unit, String rally);
    }
    private static final class Rule {
        final String node, ref;
        final RuleKind kind;
        final JsonObject condition, action;
        final long expiry, cooldown;
        int uses, revision;
        long remaining, reserved, next;
        Rule(SavedRule s) {
            node=id(s.node); ref=id(s.ref); revision=s.revision; kind=s.kind;
            condition=s.condition(); action=s.action(); uses=s.uses;
            expiry=s.expiry; cooldown=s.cooldown; remaining=s.remaining; next=s.next;
            require(uses>=0 && remaining>=0 && expiry>=0 && cooldown>=0 && revision>=0);
        }
        Rule(String node, String ref, JsonObject a, int revision) {
            this.node = node;
            this.ref = ref;
            this.revision = revision;
            kind = RuleKind.valueOf(string(a,"rule_kind").toUpperCase(Locale.ROOT));
            condition = a.has("condition") ? object(a,"condition").deepCopy() : new JsonObject();
            action = a.has("contingency_action") ? object(a,"contingency_action").deepCopy() : null;
            uses = a.has("max_uses") ? integer(a,"max_uses") : Integer.MAX_VALUE;
            expiry = a.has("expires_tick") ? dev.matriarchwill.core.Protocol.tick(a,"expires_tick") : Long.MAX_VALUE;
            cooldown = a.has("cooldown_ticks") ? integer(a,"cooldown_ticks") : 0;
            remaining = a.has("budget_cap_b") ? amount(a,"budget_cap_b") : 0;
            if (kind == RuleKind.LOCAL_CONTINGENCY) {
                require(action != null && uses > 0 && a.has("max_uses") && a.has("budget_cap_b")
                        && a.has("expires_tick") && a.has("cooldown_ticks"));
                switch (string(action,"kind")) {
                    case "local_reinforce" -> { string(action,"species"); require(integer(action,"count") > 0); }
                    case "unit_retreat" -> { id(action,"unit_ref"); id(action,"rally_ref"); }
                    default -> throw invalid();
                }
            }
            if (kind == RuleKind.LOW_BALANCE_ALERT) amount(condition,"below_b");
        }
        JsonObject info() {
            JsonObject o = new JsonObject();
            o.addProperty("rule_id",ref);
            o.addProperty("rev",revision);
            o.addProperty("status",uses == 0 ? "disabled" : "active");
            o.addProperty("uses_left",uses);
            o.addProperty("local_reserved_b",encodeFixed(reserved));
            return o;
        }
    }
    private final MindNetworkManager network;
    private final Actions actions;
    private final Map<String,Rule> rules = new LinkedHashMap<>();
    private final Map<String,JsonObject> evidence = new HashMap<>();
    private final Map<String,Long> alerts = new HashMap<>();
    private final Set<String> executed = new HashSet<>();
    MindRuleEngine(MindNetworkManager network, Actions actions) {
        this.network = network;
        this.actions = actions;
    }
    public record SavedRule(String node, String ref, RuleKind kind, JsonObject condition, JsonObject action,
                            int uses, int revision, long remaining, long next, long cooldown, long expiry) {
        public SavedRule {
            condition=condition.deepCopy();
            action=action==null ? null : action.deepCopy();
        }
        @Override public JsonObject condition() { return condition.deepCopy(); }
        @Override public JsonObject action() { return action==null ? null : action.deepCopy(); }
    }
    public record State(List<SavedRule> rules, Set<String> executed, Map<String,Long> alerts) {
        public State { rules=List.copyOf(rules); executed=Set.copyOf(executed); alerts=Map.copyOf(alerts); }
    }
    State save() {
        return new State(rules.values().stream().map(r -> new SavedRule(r.node,r.ref,r.kind,r.condition,r.action,
                r.uses,r.revision,r.remaining,r.next,r.cooldown,r.expiry)).toList(),executed,alerts);
    }
    void restore(State state) {
        require(rules.isEmpty());
        alerts.putAll(state.alerts);
        executed.addAll(state.executed);
        for (var s : state.rules) {
            var r = new Rule(s);
            require(network.node(r.node)!=null && rules.putIfAbsent(r.node+"/"+r.ref,r)==null);
            if (r.uses>0) reserve(r);
        }
    }
    public void signal(String node, String eventId, JsonObject facts) {
        if (!network.online(node)) return;
        JsonObject copy = facts.deepCopy();
        copy.addProperty("event_id",id(eventId));
        evidence.put(node,copy);
    }
    int count(String node) { return (int)rules.values().stream().filter(r -> r.node.equals(node) && r.uses > 0).count(); }
    private void reserve(Rule r) {
        if (r.kind != RuleKind.LOCAL_CONTINGENCY) return;
        var n = network.node(r.node);
        long add = Math.min(n.free(),r.remaining-r.reserved);
        n.earmarked += add;
        r.reserved += add;
    }
    private void disable(Rule r) {
        network.node(r.node).earmarked -= r.reserved;
        r.reserved = 0;
        r.uses = 0;
        r.revision++;
    }
    void remove(String node) {
        rules.values().removeIf(r -> {
            if (!r.node.equals(node)) return false;
            disable(r);
            return true;
        });
        evidence.remove(node);
    }
    void clear() {
        rules.values().forEach(this::disable);
        rules.clear();
        alerts.clear();
        evidence.clear();
        executed.clear();
    }
    JsonObject manage(JsonObject a, String request, long now) {
        String node = id(a,"node_ref");
        network.active(node);
        String action = string(a,"action");
        if (action.equals("list")) {
            JsonObject out = new JsonObject();
            JsonArray list = new JsonArray();
            rules.values().stream().filter(r -> r.node.equals(node)).forEach(r -> list.add(r.info()));
            out.add("rules",list);
            return out;
        }
        if (actions == null) throw new ProtocolException(PublicError.CAPABILITY_UNAVAILABLE);
        String ref = a.has("rule_id") ? id(a,"rule_id") : request;
        String key = node + "/" + ref;
        Rule old = rules.get(key);
        int rev = old == null ? 0 : old.revision;
        if (a.has("expected_rev") && integer(a,"expected_rev") != rev) throw new ProtocolException(PublicError.STALE_ORDER);
        if (action.equals("disable")) {
            require(old != null);
            disable(old);
            return old.info();
        }
        require(action.equals("upsert"));
        Rule r = new Rule(node, ref, a, rev+1);
        require(r.expiry > now);
        if (old != null) disable(old);
        reserve(r);
        rules.put(key,r);
        return r.info();
    }
    private void alert(String region, String kind, long now) {
        String key = region + "/" + kind;
        if (now < alerts.getOrDefault(key,0L)) return;
        alerts.put(key,now+1200);
        actions.alert(region,kind,now);
    }
    private boolean local(Rule r, String region, long now, GovernanceSnapshot g) {
        if (string(r.action,"kind").equals("unit_retreat"))
            return actions.retreat(r.node,id(r.action,"unit_ref"),id(r.action,"rally_ref"));
        String species = string(r.action,"species");
        long price = actions.unitCost(species,g);
        if (price <= 0) return false;
        var n = network.active(r.node);
        long spendable = Math.min(r.reserved,Math.max(0,n.balance - n.sample.reserved() - (n.earmarked-r.reserved)));
        int requested = integer(r.action,"count");
        int limit = (int)Math.min(Math.min(requested,10),spendable/price);
        if (limit < requested) alert(region,"low_balance",now);
        if (limit == 0 || !network.write(Map.of(r.node,n.balance-limit*price),now)) return false;
        int built = actions.reinforce(r.node,species,limit);
        require(built >= 0 && built <= limit);
        if (built < limit && !network.write(Map.of(r.node,n.balance+(limit-built)*price),now))
            throw new ProtocolException(PublicError.PENDING_REVIEW);
        n.earmarked -= built*price;
        r.remaining -= built*price;
        r.reserved -= built*price;
        return built > 0;
    }
    void tick(long now, GovernanceSnapshot g) {
        boolean evaluate = now % g.ruleEvalIntervalTicks() == 0;
        Set<String> served = new HashSet<>();
        for (Rule r : rules.values()) {
            if (r.uses == 0) continue;
            if (now >= r.expiry) { disable(r); continue; }
            if (!evaluate || now < r.next || !network.online(r.node)) continue;
            var n = network.active(r.node);
            reserve(r);
            String region = n.sample.region();
            JsonObject facts = evidence.get(r.node);
            if (r.kind == RuleKind.LOW_BALANCE_ALERT) {
                if (n.free() >= amount(r.condition,"below_b")) continue;
                alert(region,"low_balance",now);
            } else {
                if (facts == null || !facts.entrySet().containsAll(r.condition.entrySet())) continue;
                if (r.kind == RuleKind.LOCAL_CONTINGENCY) {
                    String key = region + "/" + id(facts,"event_id");
                    if (!executed.add(key)) continue;
                    if (served.contains(region)) continue;
                    try {
                        if (!local(r,region,now,g)) { executed.remove(key); continue; }
                    } catch (ProtocolException uncertain) {
                        if (uncertain.error()!=PublicError.PENDING_REVIEW) throw uncertain;
                        disable(r);
                        alert(region,"pending_review",now);
                        continue;
                    }
                    served.add(region);
                } else if (r.kind == RuleKind.AUTO_CAPTURE) {
                    if (!actions.capture(r.node,r.condition.deepCopy(),now)) continue;
                } else alert(region,"alert",now);
            }
            r.next = now + r.cooldown;
            if (--r.uses == 0) disable(r);
        }
        if (evaluate) evidence.clear();
    }
}
