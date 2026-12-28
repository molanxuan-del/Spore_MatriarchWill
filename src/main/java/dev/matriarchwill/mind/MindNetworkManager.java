package dev.matriarchwill.mind;

import com.google.gson.*;
import dev.matriarchwill.api.MindNetworkService;
import dev.matriarchwill.config.GovernanceSnapshot;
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
        default JsonObject auditState() { return new JsonObject(); }
        default void restoreAudit(JsonObject state) {}
        default boolean frozen(String ref) { return false; }
    }
    public interface Support {
        ToolQuote quote(ToolContext c, Sample node, String ability, JsonObject params);
        ToolOutcome apply(ToolContext c, Sample node, String ability, JsonObject params, BudgetReservation t);
    }
    static final class Node {
        Sample sample;
        long balance, earmarked, changed = -1, transferred = -1;
        boolean loaded, lost;
        boolean active() { return loaded && !lost && sample.linked && !sample.dormant; }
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
    private String dimension;
    private BlockPos vault;
    public void queen(String dimension, BlockPos origin) {
        this.dimension=Objects.requireNonNull(dimension);
        vault=Objects.requireNonNull(origin);
    }
    public BlockPos queenPos(String dim) {
        if (!linked || vault==null || !dimension.equals(dim)) throw new ProtocolException(PublicError.NOT_AVAILABLE);
        return vault;
    }
    BlockPos position(String ref) {
        if ("vault".equals(ref)) return queenPos(dimension);
        var sample=active(ref).sample;
        queenPos(sample.dimension);
        return sample.pos;
    }
    public SupplyNetwork.Route route(BlockPos from, BlockPos to, GovernanceSnapshot g) {
        if (from==null || to==null || !linked) throw new ProtocolException(PublicError.NOT_AVAILABLE);
        Map<String,BlockPos> online=new TreeMap<>();
        for(var node:nodes.values()) if (node.active() && node.sample.dimension.equals(dimension))
            online.put(node.sample.ref,node.sample.pos);
        return SupplyNetwork.resolveRoute(from,to,online,g);
    }
    public SupplyNetwork.Route toVault(BlockPos source,GovernanceSnapshot g) {
        return route(source,queenPos(dimension),g);
    }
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
        ledger.logistics(transfers::inboundVault,transfers::summary);
        handlers = MindToolHandlers.create(registry, this, ledger);
    }
    public record SavedNode(Sample sample, long changed, long transferred,boolean lost) {}
    public record State(String reign, List<SavedNode> nodes, String research, int revision, MindRuleEngine.State rules,
                        BidirectionalTransferService.State shipments, JsonObject accountAudit) {
        public State(String reign,List<SavedNode> nodes,String research,int revision,MindRuleEngine.State rules,
                     BidirectionalTransferService.State shipments) {
            this(reign,nodes,research,revision,rules,shipments,null);
        }
        public State { id(reign); nodes=List.copyOf(nodes); }
    }
    public State save(String reign) {
        List<SavedNode> saved = new ArrayList<>();
        for (Node n : nodes.values()) {
            var s=n.sample;
            saved.add(new SavedNode(new Sample(s.ref,s.region,s.dimension,s.pos,s.linked,s.dormant,n.balance,
                    Math.min(n.balance,s.reserved),s.tick),n.changed,n.transferred,n.lost));
        }
        return new State(reign,saved,research,revision,rules.save(),transfers.save(),accounts.auditState());
    }
    /** Saved balances remain stale until the same incarnation has been sampled live. */
    public void restore(String reign, State state) {
        require(nodes.isEmpty() && state.revision>=0);
        for (var n : state.nodes) {
            require(!nodes.containsKey(n.sample.ref));
            sample(n.sample);
            nodes.get(n.sample.ref).lost=n.lost;
            require(!n.lost || n.sample.balance==0 && n.sample.reserved==0);
            nodes.get(n.sample.ref).changed=n.changed;
            nodes.get(n.sample.ref).transferred=n.transferred;
            offline(n.sample.ref);
        }
        if (state.reign.equals(reign)) {
            if (state.accountAudit!=null) accounts.restoreAudit(state.accountAudit.deepCopy());
            research=state.research;
            revision=state.revision;
            rules.generation(reign,0);
            rules.restore(state.rules);
            if (state.shipments!=null) transfers.restore(state.shipments);
        }
    }
    public void sample(Sample value) {
        Node node = nodes.computeIfAbsent(value.ref, k -> new Node());
        if (node.lost || node.sample != null && value.tick < Math.max(node.sample.tick, node.changed)) return;
        node.sample = value;
        node.loaded = true;
        node.balance = value.balance;
    }
    public boolean hasNode(String ref) { return nodes.containsKey(ref); }
    public void offline(String ref) {
        var node = nodes.get(ref);
        if (node != null) node.loaded = false;
        latestAlert.remove(ref);
        rules.offline(ref);
    }
    public void lost(String ref) {
        Node n=nodes.get(ref);
        if (n==null || n.lost) return;
        latestAlert.remove(ref);
        rules.remove(ref);
        n.loaded=false;
        n.lost=true;
        n.balance=n.earmarked=0;
        var s=n.sample;
        n.sample=new Sample(s.ref,s.region,s.dimension,s.pos,false,true,0,0,s.tick);
        if (Objects.equals(research, ref)) { research = null; revision++; }
    }
    boolean destroyed(String ref) {
        Node n=nodes.get(ref);
        return n!=null && n.lost;
    }
    public void connected(boolean queenActive) {
        if (queenActive && !linked) rules.sessionChanged();
        linked = queenActive;
    }
    public void reignChanged() {
        latestAlert.clear();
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
    boolean frozen(String ref) { return accounts.frozen(ref); }
    Node node(String ref) { return nodes.get(ref); }
    boolean write(Map<String,Long> after, long tick) {
        Map<String,Long> before = new HashMap<>();
        for (var entry : after.entrySet()) {
            if (accounts.frozen(entry.getKey())) throw new ProtocolException(PublicError.PENDING_REVIEW);
            var n = active(entry.getKey());
            require(entry.getValue() >= 0);
            before.put(entry.getKey(), n.balance);
        }
        if (!after.isEmpty() && !accounts.commit(Map.copyOf(before), Map.copyOf(after))) return false;
        after.forEach((ref, b) -> {
            var n = nodes.get(ref);
            n.balance = b;
            n.changed = tick;
            var s=n.sample;
            n.sample=new Sample(s.ref,s.region,s.dimension,s.pos,s.linked,s.dormant,b,Math.min(b,s.reserved),tick);
        });
        return true;
    }
    @Override public List<QueenToolHandler> handlers() { return handlers; }
    private boolean currentDimension(Node n) { return dimension==null || dimension.equals(n.sample.dimension); }
    @Override public int onlineCount() { return linked ? (int)nodes.values().stream().filter(Node::active).filter(this::currentDimension).count() : 0; }
    @Override public boolean online(String ref) { return linked && nodes.containsKey(ref) && nodes.get(ref).active() && currentDimension(nodes.get(ref)); }
    public static boolean inside(BlockPos a, BlockPos b, int horizontal, int vertical) {
        return Math.abs((long)a.x()-b.x()) <= horizontal && Math.abs((long)a.z()-b.z()) <= horizontal
                && Math.abs((long)a.y()-b.y()) <= vertical;
    }
    @Override public boolean covers(String dimension, BlockPos pos) {
        return linked && nodes.values().stream().anyMatch(n -> n.active() && currentDimension(n) && n.sample.dimension.equals(dimension)
                && inside(n.sample.pos, pos, 128, 128));
    }
    @Override public Optional<String> researchNode() {
        return Optional.ofNullable(research).filter(this::online);
    }
    public int researchRevision() { return revision; }
    @Override public void tickStart(long now) {
        if (linked) transfers.advance(now);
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
        out.addProperty("rev", ++revision);
        out.addProperty("trial_slot_free", research != null && trialFree.getAsBoolean());
        return out;
    }
    public Optional<Sample> activeSample(String node) {
        return online(node) ? Optional.of(nodes.get(node).sample) : Optional.empty();
    }
    public List<String> onlineRefs() { return nodes.keySet().stream().filter(this::online).toList(); }
    private final Map<String,JsonObject> latestAlert=new HashMap<>();
    public void behaviorAlert(String ref,JsonObject signal,long now) {
        if (!online(ref)) return;
        var detail=signal.deepCopy();
        detail.addProperty("seen_tick",encodeTick(now));
        latestAlert.put(ref,detail);
    }
    public JsonArray summary() { return rows(new JsonObject()).getAsJsonArray("minds"); }
    JsonObject query(JsonObject args) {
        var out=rows(args);
        transfers.summary().entrySet().forEach(e -> out.add(e.getKey(),e.getValue()));
        return out;
    }
    private JsonObject rows(JsonObject args) {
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
            if (!linked || !n.loaded || !s.linked || !currentDimension(n)) continue;
            r.addProperty("dormant", s.dormant);
            r.addProperty("region_ref", s.region);
            r.addProperty("coverage_radius", 128);
            r.addProperty("is_research", s.ref.equals(research));
            r.addProperty("frozen",accounts.frozen(s.ref));
            r.addProperty("balance_b", encodeFixed(n.balance));
            r.addProperty("reserved_b", encodeFixed(n.reserved()));
            r.addProperty("available_b",encodeFixed(accounts.frozen(s.ref)?0:n.free()));
            if (n.transferred >= 0) r.addProperty("last_transfer_tick", encodeTick(n.transferred));
            r.addProperty("active_rules_count", rules.count(s.ref));
            var alert=latestAlert.get(s.ref);
            if (alert!=null && online(s.ref) && s.tick-tick(alert,"seen_tick")<1200)
                r.add("latest_alert",alert.deepCopy());
        }
        out.add("minds", rows);
        return out;
    }

    /** Local read-only spectator projection with live coordinates, route tier and attached rules. */
    public JsonArray spectatorMinds(GovernanceSnapshot g) {
        JsonArray out = new JsonArray();
        for (Node n : nodes.values()) {
            Sample s = n.sample;
            JsonObject row = new JsonObject();
            row.addProperty("node_ref", s.ref);
            row.addProperty("region_ref", s.region);
            row.addProperty("dimension", s.dimension);
            JsonObject pos = new JsonObject();
            pos.addProperty("x", s.pos.x());
            pos.addProperty("y", s.pos.y());
            pos.addProperty("z", s.pos.z());
            row.add("pos", pos);
            boolean activeNode = n.active();
            row.addProperty("online", activeNode);
            row.addProperty("loaded", n.loaded);
            row.addProperty("lost", n.lost);
            row.addProperty("dormant", s.dormant);
            row.addProperty("is_research", s.ref.equals(research));
            row.addProperty("balance_b", encodeFixed(n.balance));
            row.addProperty("reserved_b", encodeFixed(n.reserved()));
            row.addProperty("available_b", encodeFixed(accounts.frozen(s.ref) ? 0 : n.free()));
            row.addProperty("sampled_tick", encodeTick(s.tick));
            row.addProperty("cooling_bonus_per_sec", activeNode ? g.mindCoolingPerSec() : 0.0);
            row.addProperty("hatch_slots_bonus", activeNode ? g.hatchSlotsPerMind() : 0);
            if (linked && vault != null && s.dimension.equals(dimension)) {
                double dist = SupplyNetwork.distance(vault, s.pos);
                boolean core = dist <= g.supplyFreeRadiusBlocks() && Math.abs((long) vault.y() - s.pos.y()) <= 64;
                row.addProperty("distance_blocks", dist);
                row.addProperty("zone_tier", core ? "queen_core" : "mind_zone");
                try {
                    SupplyNetwork.Route r = route(vault, s.pos, g);
                    row.addProperty("route_mode", r.mode());
                    row.addProperty("relay_hops", r.relayNodeRefs().size());
                    row.addProperty("loss_ratio", r.lossRatio());
                    JsonArray hops = new JsonArray();
                    r.relayNodeRefs().forEach(hops::add);
                    row.add("relay_node_refs", hops);
                } catch (RuntimeException ignored) {
                    row.addProperty("route_mode", "direct");
                    row.addProperty("relay_hops", 0);
                }
            }
            row.add("rules", rules.spectatorRules(s.ref));
            out.add(row);
        }
        return out;
    }
}
