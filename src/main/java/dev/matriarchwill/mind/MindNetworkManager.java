package dev.matriarchwill.mind;

import com.google.gson.*;
import dev.matriarchwill.api.MindNetworkService;
import dev.matriarchwill.api.WorldBridgePort.BlockPos;
import dev.matriarchwill.core.Envelope.*;
import dev.matriarchwill.economy.QueenLedger;
import dev.matriarchwill.registry.*;
import java.util.*;
import static dev.matriarchwill.core.Protocol.*;

/** Nodes are incarnation-scoped aliases, never inferred from soldier membership. */
public final class MindNetworkManager implements MindNetworkService {
    public record Sample(String ref, String region, String dimension, BlockPos pos, boolean linked,
                         boolean dormant, long balance, long reserved, long tick) {
        public Sample {
            id(ref); id(region);
            require(!ref.equals("vault") && dimension != null && pos != null && balance >= 0
                    && reserved >= 0 && reserved <= balance && tick >= 0);
        }
    }
    /** Atomic compare-and-write for live local accounts, including fractional carry. */
    public interface Accounts {
        boolean commit(Map<String,Long> before, Map<String,Long> after);
    }
    public interface Support {
        ToolQuote quote(ToolContext c, Sample node, String ability, JsonObject params);
        ToolOutcome apply(ToolContext c, Sample node, String ability, JsonObject params, BudgetReservation t);
    }
    static final class Node {
        Sample sample;
        long balance, earmarked, changed = -1, transferred = -1;
        boolean loaded;
        boolean active() { return loaded && sample.linked && !sample.dormant; }
        long reserved() { return Math.min(balance, sample.reserved + Math.min(earmarked, balance - sample.reserved)); }
        long free() { return balance - reserved(); }
    }
    private final Map<String,Node> nodes = new TreeMap<>();
    private final GovernanceProvider config;
    private final Accounts accounts;
    private final List<QueenToolHandler> handlers;
    private String research;
    private int revision;
    private boolean linked = true;
    private java.util.function.BooleanSupplier trialFree = () -> true;
    public void trialFree(java.util.function.BooleanSupplier free) { trialFree = Objects.requireNonNull(free); }
    private final MindRuleEngine rules;
    private final BidirectionalTransferService transfers;
    private Support support;
    public void support(Support value) { support = Objects.requireNonNull(value); }

    public MindNetworkManager(ToolRegistry registry, GovernanceProvider config, QueenLedger ledger,
                              Accounts accounts, MindRuleEngine.Actions actions, Support support) {
        this.config = config;
        this.accounts = Objects.requireNonNull(accounts);
        this.support = support;
        rules = new MindRuleEngine(this, actions);
        transfers = new BidirectionalTransferService(this, ledger);
        handlers = MindToolHandlers.create(registry, this, ledger);
    }
    public record SavedNode(Sample sample, long changed, long transferred) {}
    public record State(String reign, List<SavedNode> nodes, String research, int revision, MindRuleEngine.State rules) {
        public State { id(reign); nodes=List.copyOf(nodes); }
    }
    public State save(String reign) {
        List<SavedNode> saved = new ArrayList<>();
        for (Node n : nodes.values()) {
            var s=n.sample;
            saved.add(new SavedNode(new Sample(s.ref,s.region,s.dimension,s.pos,s.linked,s.dormant,n.balance,
                    Math.min(n.balance,s.reserved),s.tick),n.changed,n.transferred));
        }
        return new State(reign,saved,research,revision,rules.save());
    }
    /** Saved balances remain stale until the same incarnation has been sampled live. */
    public void restore(String reign, State state) {
        require(nodes.isEmpty() && state.revision>=0);
        for (var n : state.nodes) {
            sample(n.sample);
            nodes.get(n.sample.ref).changed=n.changed;
            nodes.get(n.sample.ref).transferred=n.transferred;
            offline(n.sample.ref);
        }
        if (state.reign.equals(reign)) {
            research=state.research;
            revision=state.revision;
            rules.restore(state.rules);
        }
    }
    public void sample(Sample value) {
        Node node = nodes.computeIfAbsent(value.ref, k -> new Node());
        if (node.sample != null && value.tick < Math.max(node.sample.tick, node.changed)) return;
        node.sample = value;
        node.loaded = true;
        node.balance = value.balance;
    }
    public void offline(String ref) {
        var node = nodes.get(ref);
        if (node != null) node.loaded = false;
    }
    public void lost(String ref) {
        offline(ref);
        rules.remove(ref);
        if (Objects.equals(research, ref)) { research = null; revision++; }
    }
    public void connected(boolean queenActive) { linked = queenActive; }
    public void reignChanged() {
        rules.clear();
        nodes.values().forEach(node -> node.loaded=false);
        transfers.clear();
        research = null;
        revision++;
        linked = false;
    }
    public MindRuleEngine rules() { return rules; }
    public BidirectionalTransferService transfers() { return transfers; }
    Support support() {
        if (support == null) throw new ProtocolException(PublicError.CAPABILITY_UNAVAILABLE);
        return support;
    }
    Node active(String ref) {
        if (!online(ref)) throw new ProtocolException(PublicError.NOT_AVAILABLE);
        return nodes.get(ref);
    }
    Node node(String ref) { return nodes.get(ref); }
    boolean write(Map<String,Long> after, long tick) {
        Map<String,Long> before = new HashMap<>();
        for (var entry : after.entrySet()) {
            var n = active(entry.getKey());
            require(entry.getValue() >= 0);
            before.put(entry.getKey(), n.balance);
        }
        if (!after.isEmpty() && !accounts.commit(Map.copyOf(before), Map.copyOf(after))) return false;
        after.forEach((ref, b) -> {
            var n = nodes.get(ref);
            n.balance = b;
            n.changed = tick;
        });
        return true;
    }
    @Override public List<QueenToolHandler> handlers() { return handlers; }
    @Override public int onlineCount() { return linked ? (int)nodes.values().stream().filter(Node::active).count() : 0; }
    @Override public boolean online(String ref) { return linked && nodes.containsKey(ref) && nodes.get(ref).active(); }
    public static boolean inside(BlockPos a, BlockPos b, int horizontal, int vertical) {
        return Math.abs((long)a.x()-b.x()) <= horizontal && Math.abs((long)a.z()-b.z()) <= horizontal
                && Math.abs((long)a.y()-b.y()) <= vertical;
    }
    @Override public boolean covers(String dimension, BlockPos pos) {
        return linked && nodes.values().stream().anyMatch(n -> n.active() && n.sample.dimension.equals(dimension)
                && inside(n.sample.pos, pos, 128, 128));
    }
    @Override public Optional<String> researchNode() {
        return Optional.ofNullable(research).filter(this::online);
    }
    @Override public void tickEnd(long now) { rules.tick(now, config.current()); }
    JsonObject assign(JsonObject args) {
        String ref = id(args,"node_ref");
        active(ref);
        if (args.has("expected_rev") && integer(args,"expected_rev") != revision)
            throw new ProtocolException(PublicError.STALE_ORDER);
        switch (string(args,"action")) {
            case "assign" -> { require(research == null); research = ref; }
            case "transfer" -> { require(research != null && !research.equals(ref)); research = ref; }
            case "revoke" -> { require(ref.equals(research)); research = null; }
            default -> throw invalid();
        }
        JsonObject out = new JsonObject();
        out.addProperty("research_node_ref", research);
        out.addProperty("trial_slot_free", research != null && trialFree.getAsBoolean());
        out.addProperty("rev", ++revision);
        return out;
    }
    public Optional<Sample> activeSample(String node) {
        return online(node) ? Optional.of(nodes.get(node).sample) : Optional.empty();
    }
    public List<String> onlineRefs() { return nodes.keySet().stream().filter(this::online).toList(); }
    public JsonArray summary() { return query(new JsonObject()).getAsJsonArray("minds"); }
    JsonObject query(JsonObject args) {
        Set<String> filter = new HashSet<>();
        if (args.has("node_refs")) for (var v : args.getAsJsonArray("node_refs")) filter.add(id(v.getAsString()));
        long below = args.has("low_balance_below_b") ? amount(args,"low_balance_below_b") : Long.MAX_VALUE;
        long skip = args.has("cursor") ? decodeLong(string(args,"cursor")) : 0;
        JsonArray rows = new JsonArray();
        JsonObject out = new JsonObject();
        for (var n : nodes.values()) {
            var s = n.sample;
            if (!filter.isEmpty() && !filter.contains(s.ref)) continue;
            if (args.has("low_balance_below_b") && (!online(s.ref) || n.free() >= below)) continue;
            if (skip > 0) { skip--; continue; }
            if (rows.size() == 50) {
                out.addProperty("next_cursor", encodeLong(50 + (args.has("cursor") ? decodeLong(string(args,"cursor")) : 0)));
                break;
            }
            var r = new JsonObject();
            rows.add(r);
            r.addProperty("node_ref", s.ref);
            r.addProperty("online", online(s.ref));
            r.addProperty("sampled_tick", encodeTick(s.tick));
            if (!linked || !n.loaded || !s.linked) continue;
            r.addProperty("dormant", s.dormant);
            r.addProperty("region_ref", s.region);
            r.addProperty("coverage_radius", 128);
            r.addProperty("is_research", s.ref.equals(research));
            r.addProperty("balance_b", encodeFixed(n.balance));
            r.addProperty("reserved_b", encodeFixed(n.reserved()));
            r.addProperty("available_b", encodeFixed(n.free()));
            if (n.transferred >= 0) r.addProperty("last_transfer_tick", encodeTick(n.transferred));
            r.addProperty("active_rules_count", rules.count(s.ref));
        }
        out.add("minds", rows);
        return out;
    }
}
