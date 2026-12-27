package dev.matriarchwill.core;

import com.google.gson.*;
import dev.matriarchwill.config.GovernanceSnapshot;
import dev.matriarchwill.core.Envelope.*;
import dev.matriarchwill.registry.*;
import java.util.*;
import static dev.matriarchwill.core.Protocol.*;
import static dev.matriarchwill.config.GovernanceSnapshot.toFixed;

/** One per reign. Only delivered metadata enters this index, never a payload or an image. */
public final class OverviewToolHandlers {
    public record Entry(String ref, String kind, String sourceRef, long seenTick, long receivedTick,
                        long expiresTick, long priceE, boolean read) {
        public Entry {
            id(ref);
            id(sourceRef);
            require(Set.of("event", "image", "alert", "order").contains(kind));
            require(seenTick >= 0 && receivedTick >= seenTick && expiresTick > receivedTick && priceE >= 0);
        }
        JsonObject json() {
            var row = new JsonObject();
            row.addProperty("ref", ref);
            row.addProperty("kind", kind);
            row.addProperty("source_ref", sourceRef);
            row.addProperty("seen_tick", encodeTick(seenTick));
            row.addProperty("received_tick", encodeTick(receivedTick));
            row.addProperty("expires_tick", encodeTick(expiresTick));
            row.addProperty("price_e", encodeFixed(priceE));
            row.addProperty("read", read);
            return row;
        }
    }

    /** Authoritative fixed-unit totals from the ledger and actual native heat/slot readings. */
    public record Totals(long vaultB, long reservedB, long capB, long passiveB, long upkeepB,
                         long energy, long reservedE, long capE, long regenE, float heat, boolean opening,
                         int directUsed, int directCap, int minds, int cradles, int maxHatchSlots, int queue,
                         JsonObject cooling) {
        public Totals(long vaultB, long reservedB, long capB, long passiveB, long upkeepB,
                      long energy, long reservedE, long capE, long regenE, float heat, boolean opening,
                      int directUsed, int directCap, int minds, int cradles, int maxHatchSlots, int queue) {
            this(vaultB, reservedB, capB, passiveB, upkeepB, energy, reservedE, capE, regenE, heat, opening,
                    directUsed, directCap, minds, cradles, maxHatchSlots, queue, new JsonObject());
        }
        @Override public JsonObject cooling() { return cooling.deepCopy(); }
        public Totals {
            cooling = cooling.deepCopy();
            require(Float.isFinite(heat) && heat >= 0 && directUsed >= 0 && directCap >= 0
                    && minds >= 0 && cradles >= 0 && maxHatchSlots >= 0 && queue >= 0);
        }
        JsonObject summary() {
            var out = new JsonObject();
            out.addProperty("vault_b", encodeFixed(vaultB));
            out.addProperty("vault_reserved_b", encodeFixed(reservedB));
            out.addProperty("vault_cap_b", encodeFixed(capB));
            out.addProperty("passive_b_per_min", encodeFixed(passiveB));
            out.addProperty("upkeep_b_per_min", encodeFixed(upkeepB));
            out.addProperty("energy", encodeFixed(energy));
            out.addProperty("energy_reserved", encodeFixed(reservedE));
            out.addProperty("energy_cap", encodeFixed(capE));
            out.addProperty("energy_regen_per_sec", encodeFixed(regenE));
            out.addProperty("heat", heat);
            out.addProperty("heat_opening", opening);
            out.addProperty("direct_used", directUsed);
            out.addProperty("direct_cap", directCap);
            out.addProperty("direct_free", Math.max(0, directCap - directUsed));
            out.addProperty("online_minds", minds);
            out.addProperty("active_cradles", cradles);
            out.addProperty("max_hatch_slots", maxHatchSlots);
            out.addProperty("hatch_queue_len", queue);
            if (cooling.has("transfers") && cooling.get("transfers").isJsonArray())
                out.addProperty("transfer_count", cooling.getAsJsonArray("transfers").size());
            if (cooling.has("heat_readable") && !flag(cooling, "heat_readable")) {
                out.add("heat", JsonNull.INSTANCE);
                out.add("heat_opening", JsonNull.INSTANCE);
            }
            return out;
        }
        public JsonObject json() {
            var out = summary();
            cooling().entrySet().forEach(e -> out.add(e.getKey(), e.getValue()));
            return out;
        }
        public static Totals initial(GovernanceSnapshot g) {
            return new Totals(toFixed(g.vaultInitialB()), 0, toFixed(g.vaultBaseCapB()),
                    toFixed(g.queenPassiveBPerMin()), 0, toFixed(g.energyInitial()), 0, toFixed(g.energyBaseCap()),
                    toFixed(g.energyBaseRegenPerSec()), 0, false, 0, g.directBaseSlots(), 0, 0, g.hatchSlots(0,0), 0);
        }
    }

    @FunctionalInterface public interface BalanceSource { Totals read(GovernanceSnapshot governance); }
    private final ToolRegistry registry;
    private final Map<String, Entry> index = new LinkedHashMap<>();
    private final Set<String> fresh = new LinkedHashSet<>();
    private boolean gap;
    private JsonObject plan = new JsonObject();
    private long revision;
    private String epoch;

    public OverviewToolHandlers(ToolRegistry registry) {
        this.registry = registry;
    }

    public void reign(String queen) {
        if (id(queen).equals(epoch)) return;
        epoch = queen;
        index.clear();
        fresh.clear();
        gap = false;
        plan = new JsonObject();
        revision = 0;
    }

    public void deliver(Entry entry, int capacity) {
        require(capacity > 0);
        if (entry.equals(index.get(entry.ref()))) return;
        if (!index.containsKey(entry.ref())) fresh.add(entry.ref());
        index.put(entry.ref(), entry);
        while (index.size() > capacity) {
            revoke(index.keySet().iterator().next());
            gap = true;
        }
        revision++;
    }

    public boolean unread(String ref) {
        var entry = index.get(ref);
        return entry != null && !entry.read();
    }
    public boolean current(JsonObject page) {
        if (!page.has("entries")) return false;
        for (var item : page.getAsJsonArray("entries")) {
            var old = item.getAsJsonObject();
            var entry = index.get(id(old,"ref"));
            if (entry == null || !entry.json().equals(old)) return false;
        }
        return true;
    }

    public void revoke(String ref) {
        if (index.remove(ref) != null) revision++;
        fresh.remove(ref);
    }

    public void markGap() { if (!gap) { gap = true; revision++; } }

    public void expire(long tick) {
        if (index.values().removeIf(entry -> entry.expiresTick() <= tick)) {
            fresh.retainAll(index.keySet());
            revision++;
        }
    }

    public List<QueenToolHandler> handlers() {
        return List.of(handler("catalog"), handler("schedule_wakeup"));
    }

    private QueenToolHandler handler(String name) {
        var spec = registry.spec(name).orElseThrow();
        return new QueenToolHandler() {
            public ToolSpec spec() { return spec; }
            public ToolQuote quote(ToolContext ctx, JsonObject args) {
                if (name.equals("schedule_wakeup")) {
                    if (!string(args, "action").equals("set")) only(args, "action");
                    if (args.has("wake_tick")) require(tick(args, "wake_tick") > ctx.nowTick());
                    require(args.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8).length <= MAX_JSON_BYTES - 1024);
                }
                if (name.equals("catalog") && args.has("cursor")) offset(args);
                return ToolQuote.free(ctx.request().expiresTick());
            }
            public ToolOutcome execute(ToolContext ctx, JsonObject args, BudgetReservation reservation) {
                var pub = new JsonObject();
                var priv = new JsonObject();
                switch (name) {
                    case "catalog" -> pub = catalog(args, ctx.nowTick());
                    case "schedule_wakeup" -> {
                        var before = plan;
                        switch (string(args, "action")) {
                            case "set" -> {
                                plan = plan.deepCopy();
                                if (args.has("wake_tick") && !args.has("reason")) plan.remove("reason");
                                for (String key : List.of("wake_tick", "reason", "hypotheses"))
                                    if (args.has(key)) plan.add(key, args.get(key).deepCopy());
                            }
                            case "cancel" -> plan = new JsonObject();
                            case "read" -> only(args,"action");
                            default -> throw invalid();
                        }
                        pub.add("next_wake_tick", plan.has("wake_tick") ? plan.get("wake_tick") : JsonNull.INSTANCE);
                        pub.addProperty("coalesced", before.equals(plan));
                        priv.add("hypotheses", plan.has("hypotheses") ? plan.get("hypotheses") : new JsonArray());
                        if (plan.has("reason")) priv.add("reason", plan.get("reason"));
                    }
                    default -> throw invalid();
                }
                return new ToolOutcome(true, true, true, true, null, 0, 0, 0, null, pub, priv);
            }
        };
    }

    private int offset(JsonObject args) {
        if (!args.has("cursor")) return 0;
        String cursor = string(args, "cursor");
        require(cursor.startsWith("c" + revision + "_"));
        long n = decodeLong(cursor.substring(cursor.indexOf('_') + 1));
        require(n <= index.size());
        return (int) n;
    }

    private JsonObject catalog(JsonObject args, long now) {
        int start = offset(args), limit = args.has("limit") ? integer(args, "limit") : 20;
        var kinds = args.getAsJsonArray("kinds");
        var entries = new JsonArray();
        int total = 0;
        for (var entry : index.values()) {
            if (now >= entry.expiresTick() || kinds != null && !kinds.contains(new JsonPrimitive(entry.kind()))) continue;
            if (total++ >= start && entries.size() < limit) entries.add(entry.json());
        }
        var out = new JsonObject();
        out.add("entries", entries);
        int end = start + entries.size();
        out.add("next_cursor", end < total ? new JsonPrimitive("c" + revision + "_" + end) : JsonNull.INSTANCE);
        out.addProperty("gap", gap);
        out.addProperty("total", total);
        return out;
    }

    public JsonObject savePlan() { return plan.deepCopy(); }
    public void restorePlan(JsonObject saved) { plan = saved.deepCopy(); }

    boolean due(long tick) { return plan.has("wake_tick") && tick >= tick(plan, "wake_tick"); }
    void fired() { plan.remove("wake_tick"); }
    boolean gap() { return gap; }
    int total() { return index.size(); }
    int newCount() { return fresh.size(); }
    JsonArray takeNew() {
        var out = new JsonArray();
        for (String ref : fresh) {
            if (out.size() == WakeBriefComposer.MAX_ENTRIES) break;
            var entry = index.get(ref);
            var row = new JsonObject();
            row.addProperty("ref", ref);
            row.addProperty("kind", entry.kind());
            row.addProperty("price_e", encodeFixed(entry.priceE()));
            out.add(row);
        }
        fresh.clear();
        return out;
    }
}
