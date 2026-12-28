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
        default boolean captureAvailable(String node) { return false; }
        default boolean captureAvailable(String node,String eye) {
            return eye==null && captureAvailable(node);
        }
        boolean capture(String node, JsonObject condition, long now);
        long unitCost(String species, GovernanceSnapshot config);
        /** Return the number of confirmed additions, never more than limit. */
        int reinforce(String node, String species, int limit);
        boolean retreat(String node, String unit, String rally);
        default boolean canRevokeOrder(String node,String unit,String rally) { return false; }
        default boolean retreat(String node,String unit,String rally,boolean revokeConflictingOrder) {
            return !revokeConflictingOrder && retreat(node,unit,rally);
        }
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
                    case "local_reinforce" -> {
                        only(action,"kind","species","count","carrier_kind");
                        string(action,"species");
                        require(integer(action,"count")>=1 && integer(action,"count")<=10);
                        if (action.has("carrier_kind")) require("spore:verva".equals(string(action,"carrier_kind")));
                    }
                    case "unit_retreat" -> { only(action,"kind","unit_ref","rally_ref"); id(action,"unit_ref"); id(action,"rally_ref"); }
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
    private static final int MAX_WINDOW=1200, MAX_EVENTS=256;
    private record Evidence(String key,long tick,JsonObject facts) {}
    public record ActionReceipt(String node,String rule,String event,String action,long tick,
                                long beforeB,Long afterB,Long debitedB,int confirmed,String status) {
        JsonObject json() {
            var result=new JsonObject();
            result.addProperty("node_ref",node);
            result.addProperty("rule_id",rule);
            result.addProperty("event_key",event);
            result.addProperty("action",action);
            result.addProperty("tick",encodeTick(tick));
            result.addProperty("before_b",encodeFixed(beforeB));
            if (afterB!=null) result.addProperty("after_b",encodeFixed(afterB));
            if (debitedB!=null) result.addProperty("debited_b",encodeFixed(debitedB));
            result.addProperty("confirmed",confirmed);
            result.addProperty("status",status);
            return result;
        }
    }
    private final Deque<ActionReceipt> receipts=new ArrayDeque<>();
    public List<ActionReceipt> receipts() { return List.copyOf(receipts); }
    private final Map<String,Deque<Evidence>> evidence = new HashMap<>();
    private long generation;
    private String reign="initial";
    public void generation(String epoch,long value) {
        require(value>=0);
        reign=id(epoch);
        generation=value;
        evidence.clear();
    }
    private final Map<String,Long> alerts = new HashMap<>();
    private final Set<String> executed = new LinkedHashSet<>();
    MindRuleEngine(MindNetworkManager network, Actions actions) {
        this.network = network;
        this.actions = actions;
    }
    void sessionChanged() { generation++; evidence.clear(); }
    void offline(String ref) { evidence.remove(ref); }
    void bindReign(String epoch) {
        if ("initial".equals(reign)) reign=id(epoch);
        else require(reign.equals(epoch));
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
    public record State(List<SavedRule> rules, Set<String> executed, Map<String,Long> alerts,
                        long generation,List<ActionReceipt> receipts) {
        public State(List<SavedRule> rules,Set<String> executed,Map<String,Long> alerts) {
            this(rules,executed,alerts,0,List.of());
        }
        public State { receipts=receipts==null?List.of():List.copyOf(receipts);
            rules=List.copyOf(rules); executed=Collections.unmodifiableSet(new LinkedHashSet<>(executed)); alerts=Map.copyOf(alerts); }
    }
    State save() {
        return new State(rules.values().stream().map(r -> new SavedRule(r.node,r.ref,r.kind,r.condition,r.action,
                r.uses,r.revision,r.remaining,r.next,r.cooldown,r.expiry)).toList(),executed,alerts,generation,receipts());
    }
    void restore(State state) {
        require(rules.isEmpty());
        generation=Math.incrementExact(state.generation);
        receipts.addAll(state.receipts);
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
        long tick=facts.has("seen_tick") ? dev.matriarchwill.core.Protocol.tick(facts,"seen_tick") : network.node(node).sample.tick();
        signal(node,eventId,facts,tick);
    }
    public void signal(String node,String eventId,JsonObject facts,long seenTick) {
        if (!network.online(node) || seenTick<0) return;
        var queue=evidence.computeIfAbsent(node,k->new ArrayDeque<>());
        String key=reign+"/"+generation+"/"+id(eventId);
        if (queue.stream().anyMatch(e->e.key.equals(key))) return;
        while (queue.size()>=MAX_EVENTS) queue.removeFirst();
        queue.addLast(new Evidence(key,seenTick,facts.deepCopy()));
    }
    void validate(JsonObject a,String request,long now,GovernanceSnapshot g) {
        if (!"upsert".equals(string(a,"action"))) return;
        String node=id(a,"node_ref");
        network.active(node);
        if (actions==null) throw new ProtocolException(PublicError.CAPABILITY_UNAVAILABLE);
        require(Set.of("alert","auto_capture","low_balance_alert","local_contingency").contains(string(a,"rule_kind")));
        var rule=new Rule(node,a.has("rule_id")?id(a,"rule_id"):request,a,1);
        require(rule.expiry>now && rule.uses>0);
        var c=rule.condition;
        for (String key:c.keySet()) switch(key) {
            case "window_ticks" -> require(integer(c,key)>0 && integer(c,key)<=MAX_WINDOW);
            case "hp_ratio_lt" -> require(reading(c,key)>0 && reading(c,key)<=1);
            case "net_hp_loss_ge","net_hp_loss_ratio_ge" -> require(reading(c,key)>0 &&
                    (!key.endsWith("ratio_ge") || reading(c,key)<=1));
            case "contact_burst_ge" -> require(integer(c,key)>0 && integer(c,key)<=MAX_EVENTS);
            case "below_b" -> require(rule.kind==RuleKind.LOW_BALANCE_ALERT && amount(c,key)>0);
            case "hit" -> require(flag(c,key));
            case "unit_ref","target_ref" -> id(c,key);
            case "camera_ref" -> { require(rule.kind==RuleKind.AUTO_CAPTURE); id(c,key); }
            case "channel","kind" -> string(c,key);
            default -> throw invalid();
        }
        if (rule.kind==RuleKind.LOW_BALANCE_ALERT) {
            only(c,"below_b");
            require(c.has("below_b"));
        } else require(signalsMatch(c,rule.action!=null && "unit_retreat".equals(string(rule.action,"kind"))));
        if (rule.kind==RuleKind.AUTO_CAPTURE && (g.rendererMode()==dev.matriarchwill.core.RendererMode.DISABLED
                || !actions.captureAvailable(node,camera(c)))) throw new ProtocolException(PublicError.CAPABILITY_UNAVAILABLE);
        if (rule.kind==RuleKind.LOCAL_CONTINGENCY) {
            if ("local_reinforce".equals(string(rule.action,"kind"))) {
                String species=string(rule.action,"species");
                var type=dev.matriarchwill.spore.SporeCapabilityCatalog.classify(species);
                require(type.directEligible() && type.tier()!=dev.matriarchwill.core.UnitTier.CALAMITY
                        && actions.unitCost(species,g)>0);
            } else {
                var unit=id(rule.action,"unit_ref");
                if (c.has("unit_ref")) require(id(c,"unit_ref").equals(unit));
                if (!actions.canRevokeOrder(node,unit,id(rule.action,"rally_ref")))
                    throw new ProtocolException(PublicError.CAPABILITY_UNAVAILABLE);
            }
        } else require(rule.action==null);
    }
    private static String camera(JsonObject c) {
        return c.has("camera_ref") ? id(c,"camera_ref") : c.has("unit_ref") ? id(c,"unit_ref") : null;
    }
    // QueenAssembly.offer, behaviorAlert and the native constructor receipt.
    private static boolean signalsMatch(JsonObject c,boolean needsUnit) {
        boolean loss=c.has("net_hp_loss_ge") || c.has("net_hp_loss_ratio_ge");
        for (String channel:List.of("net_hp_loss","self_damage_event","block_contact","visible_target",
                "vibration","mind_signal","constructor_paid")) {
            String kind=switch(channel) {
                case "net_hp_loss","self_damage_event" -> "damage";
                case "visible_target" -> "enemy";
                case "mind_signal" -> "alert";
                default -> channel;
            };
            if (c.has("kind") && !kind.equals(string(c,"kind"))) continue;
            if (c.has("channel") && (!channel.equals(string(c,"channel")) || kind.equals("constructor_paid"))) continue;
            if (kind.equals("constructor_paid") && (needsUnit || c.has("unit_ref"))) continue;
            if (loss && !channel.equals("net_hp_loss")) continue;
            if ((c.has("hit") || c.has("hp_ratio_lt")) && !kind.equals("damage")) continue;
            if (c.has("target_ref") && !kind.equals("enemy")) continue;
            if (c.has("contact_burst_ge") && !kind.equals("block_contact")) continue;
            return true;
        }
        return false;
    }
    private static boolean equalsKey(JsonObject a,JsonObject b,String k) { return Objects.equals(a.get(k),b.get(k)); }
    private static boolean filter(Rule r,JsonObject f) {
        for (String key:List.of("hit","kind","unit_ref","target_ref","channel"))
            if (r.condition.has(key) && !equalsKey(r.condition,f,key)) return false;
        return r.action==null || !"unit_retreat".equals(string(r.action,"kind")) || equalsKey(r.action,f,"unit_ref");
    }
    private Evidence match(Rule r,long now,int interval) {
        var q=evidence.get(r.node);
        if (q==null) return null;
        var c=r.condition;
        int window=c.has("window_ticks")?integer(c,"window_ticks"):Math.max(1,interval);
        if (c.has("below_b") && network.active(r.node).free()>=amount(c,"below_b")) return null;
        var it=q.descendingIterator();
        while (it.hasNext()) {
            var e=it.next();
            var f=e.facts;
            if (now<e.tick || now-e.tick>=window || !filter(r,f)) continue;
            try {
                double max=f.has("hp_max")?reading(f,"hp_max"):0;
                if (c.has("hp_ratio_lt")) {
                    double hp=f.has("hp_ratio")?reading(f,"hp_ratio"):max>0?
                            Math.max(0,reading(f,"hp_at_event")-(f.has("net_hp_loss")?reading(f,"net_hp_loss"):0))/max:Double.NaN;
                    if (!(hp<reading(c,"hp_ratio_lt"))) continue;
                }
                boolean damage=c.has("net_hp_loss_ge") || c.has("net_hp_loss_ratio_ge");
                boolean contact=c.has("contact_burst_ge");
                if (damage && !f.has("net_hp_loss") || contact && !f.has("pos")) continue;
                if (damage || contact) {
                    double loss=0;
                    int hits=0;
                    for (var other:q) {
                        var item=other.facts;
                        if (other.tick>e.tick || now-other.tick>=window || !equalsKey(f,item,"unit_ref") || !filter(r,item)) continue;
                        if (damage && item.has("net_hp_loss")) loss+=reading(item,"net_hp_loss");
                        if (contact && equalsKey(f,item,"pos") && item.has("kind") && "block_contact".equals(string(item,"kind"))) hits++;
                    }
                    if (contact && hits<integer(c,"contact_burst_ge")) continue;
                    // Same ratio-or-HP convention as self_net_hp_loss_ge.
                    if (c.has("net_hp_loss_ge")) {
                        double limit=c.get("net_hp_loss_ge").getAsDouble();
                        if (limit<=1 ? max<=0 || loss<max*limit : loss<limit) continue;
                    }
                    if (c.has("net_hp_loss_ratio_ge") && !(max>0 && loss>=max*c.get("net_hp_loss_ratio_ge").getAsDouble())) continue;
                }
                return e;
            } catch (IllegalArgumentException ignored) { /* Missing or malformed evidence cannot authorize an action. */ }
        }
        return null;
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
        generation++;
        reign="initial";
        receipts.clear();
    }
    JsonObject manage(JsonObject a, String request, long now) {
        String node = id(a,"node_ref");
        network.active(node);
        String action = string(a,"action");
        if (action.equals("list")) {
            JsonObject out = new JsonObject();
            JsonArray list = new JsonArray();
            int limit=a.has("limit") ? integer(a,"limit") : 50;
            String after=a.has("cursor") ? id(a,"cursor") : "";
            require(limit>=1 && limit<=50 && (after.isEmpty() || rules.containsKey(node+"/"+after)));
            var remaining=rules.values().stream().filter(r -> r.node.equals(node) && r.ref.compareTo(after)>0)
                    .sorted(Comparator.comparing(r -> r.ref)).toList();
            remaining.stream().limit(limit).forEach(r -> list.add(r.info()));
            if (remaining.size()>limit) {
                out.addProperty("next_cursor",remaining.get(limit-1).ref);
                out.addProperty("remaining",remaining.size()-limit);
                out.addProperty("truncated",true);
            }
            out.add("rules",list);
            var history=new JsonArray();
            receipts.stream().filter(row->row.node.equals(node)).forEach(row->history.add(row.json()));
            out.add("local_receipts",history);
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
        alerts.put(key,now>Long.MAX_VALUE-1200 ? Long.MAX_VALUE : now+1200);
        actions.alert(region,kind,now);
    }
    private void record(Rule r,String event,long now,long before,int count,String status) {
        while (receipts.size()>=64) receipts.removeFirst();
        long after=network.node(r.node).balance;
        boolean unknown="pending_review".equals(status);
        receipts.addLast(new ActionReceipt(r.node,r.ref,event,string(r.action,"kind"),now,before,
                unknown?null:after,unknown?null:Math.max(0,before-after),count,status));
    }
    private int local(Rule r, String region, long now, GovernanceSnapshot g) {
        if (string(r.action,"kind").equals("unit_retreat"))
            return actions.retreat(r.node,id(r.action,"unit_ref"),id(r.action,"rally_ref"),true)?1:0;
        String species = string(r.action,"species");
        var type=dev.matriarchwill.spore.SporeCapabilityCatalog.classify(species);
        if (!type.directEligible() || type.tier()==dev.matriarchwill.core.UnitTier.CALAMITY || integer(r.action,"count")>10) return 0;
        long price = actions.unitCost(species,g);
        if (price <= 0) return 0;
        var n = network.active(r.node);
        long spendable = Math.min(r.reserved,Math.max(0,n.balance - n.sample.reserved() - (n.earmarked-r.reserved)));
        int requested = integer(r.action,"count");
        int limit = (int)Math.min(Math.min(requested,10),spendable/price);
        if (limit == 0) alert(region,"low_balance",now);
        if (limit == 0 || !network.write(Map.of(r.node,n.balance-limit*price),now)) return 0;
        int built = actions.reinforce(r.node,species,limit);
        require(built >= 0 && built <= limit);
        if (built < limit && !network.write(Map.of(r.node,n.balance+(limit-built)*price),now))
            throw new ProtocolException(PublicError.PENDING_REVIEW);
        n.earmarked -= built*price;
        r.remaining -= built*price;
        r.reserved -= built*price;
        return built;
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
            if (actions==null) continue;
            if (r.kind == RuleKind.LOW_BALANCE_ALERT) {
                if (n.free() >= amount(r.condition,"below_b")) continue;
                alert(region,"low_balance",now);
            } else {
                var event=match(r,now,g.ruleEvalIntervalTicks());
                if (event==null) continue;
                String key=region+"/"+event.key;
                if (r.kind!=RuleKind.LOCAL_CONTINGENCY) key+="/"+r.node+"/"+r.ref+"/"+r.revision;
                if (executed.contains(key)) continue;
                if (r.kind==RuleKind.LOCAL_CONTINGENCY) {
                    if (served.contains(region)) continue;
                    long before=n.balance;
                    executed.add(key);
                    try {
                        int built=local(r,region,now,g);
                        record(r,event.key,now,before,built,built>0?"applied":"not_applied");
                        if (built==0) continue;
                    } catch (RuntimeException | LinkageError uncertain) {
                        record(r,event.key,now,before,0,"pending_review");
                        disable(r);
                        alert(region,"pending_review",now);
                        continue;
                    }
                    served.add(region);
                } else if (r.kind == RuleKind.AUTO_CAPTURE) {
                    String eye=camera(r.condition);
                    var capture=r.condition.deepCopy();
                    if (eye!=null) capture.addProperty("unit_ref",eye);
                    if (g.rendererMode()==dev.matriarchwill.core.RendererMode.DISABLED
                            || !actions.captureAvailable(r.node,eye) || !actions.capture(r.node,capture,now)) continue;
                } else alert(region,"alert",now);
                executed.add(key);
            }
            r.next = now>Long.MAX_VALUE-r.cooldown ? Long.MAX_VALUE : now+r.cooldown;
            if (--r.uses == 0) disable(r);
        }
        if (evaluate) evidence.values().forEach(q->q.removeIf(e->now-e.tick>=MAX_WINDOW));
        while (executed.size()>8192) executed.remove(executed.iterator().next());
    }

    /** Local read-only spectator projection of rules attached to a Mind node. */
    public JsonArray spectatorRules(String nodeRef) {
        JsonArray out = new JsonArray();
        for (Rule r : rules.values()) {
            if (!r.node.equals(nodeRef)) continue;
            JsonObject row = r.info();
            row.addProperty("rule_kind", r.kind.name().toLowerCase(Locale.ROOT));
            if (r.condition != null) row.add("condition", r.condition.deepCopy());
            if (r.action != null) row.add("contingency_action", r.action.deepCopy());
            row.addProperty("budget_remaining_b", encodeFixed(r.remaining));
            row.addProperty("cooldown_ticks", r.cooldown);
            out.add(row);
        }
        return out;
    }
}
