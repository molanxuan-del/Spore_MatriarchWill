package dev.matriarchwill.perception;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.matriarchwill.api.WorldBridgePort;
import dev.matriarchwill.registry.ModAdapter;
import dev.matriarchwill.core.Envelope.ToolRequest;
import dev.matriarchwill.registry.ToolContext;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.function.Predicate;
import java.util.function.Supplier;
import static dev.matriarchwill.core.Protocol.*;

/** Inventory is read lazily, exclusively behind both live native gates. */
public final class MentalDomainScanner {
    public record Item(String itemId, int count) {}
    public record Sample(double x, double y, double z, List<Item> inventory) {}
    @FunctionalInterface public interface Inventory { Sample read(Object player); }

    private final ModAdapter adapter;
    private final String queen;
    private final Inventory inventory;
    private Supplier<List<String>> online = List::of;
    private Predicate<Object> participant = player -> true;

    /** The source supplies only online short refs. The live predicate also guards single reads and replays. */
    public void players(Supplier<List<String>> refs, Predicate<Object> liveNonSpectator) {
        online = java.util.Objects.requireNonNull(refs);
        participant = java.util.Objects.requireNonNull(liveNonSpectator);
    }

    public List<String> targets(WorldBridgePort world) {
        world.requireMainThread();
        return online.get().stream().distinct().filter(ref -> authorizedPlayer(world,ref) != null).sorted().toList();
    }

    public MentalDomainScanner(ModAdapter adapter, String queen, Inventory inventory) {
        this.adapter = adapter;
        this.queen = id(queen);
        this.inventory = inventory;
    }

    private Object authorizedPlayer(WorldBridgePort world, String target) {
        world.requireMainThread();
        Object owner = world.entity(queen).orElse(null);
        Object player = world.entity(id(target)).orElse(null);
        try {
            if (owner == null || player == null || !participant.test(player)
                    || world.knownRef(player).filter(target::equals).isEmpty() || !adapter.isAvailable()
                    || !adapter.isInMatriarchMentalDomain(owner, player)
                    || adapter.wearsMentalProtectionHelmet(player)) return null;
            return player;
        } catch (RuntimeException | LinkageError missing) { return null; }
    }

    public boolean available(WorldBridgePort world, String target) {
        world.requireMainThread();
        return online.get().contains(target) && authorizedPlayer(world, target) != null;
    }

    // Leave space for the result envelope, page metadata and separators, including maximal ticks and IDs.
    static final int ROW_BYTES = MAX_JSON_BYTES - 1024;
    private record Target(String ref, Object player) {}
    private record Plan(List<Target> targets, int end) {}
    record Page(JsonObject data, List<String> refs) {}
    private final Map<ToolRequest,Plan> plans = new LinkedHashMap<>();
    // An empty page may only advance past a revoked identity through an opaque, session-local token.
    private final Map<String,String> emptyCursors = new LinkedHashMap<>();
    private long planTick = -1;

    void endTick() { plans.clear(); }

    /** Never retain a position or inventory across the quote/commit boundary. Short refs are encounter generations. */
    Page page(ToolContext c, JsonObject args, int max, boolean quote) {
        var world = c.world();
        world.requireMainThread();
        if (planTick != c.nowTick()) {
            plans.clear();
            planTick = c.nowTick();
        }
        require(args.equals(c.request().args()));
        int limit = args.has("limit") ? integer(args,"limit") : max;
        require(limit > 0 && limit <= 20);
        limit = Math.min(limit, max);
        boolean single = args.has("target_ref");
        String after = args.has("cursor") ? id(args,"cursor") : "";
        require(!single || after.isEmpty());
        if (after.matches("mc_[0-9a-f]{24}")) {
            after = emptyCursors.get(after);
            if (after == null) return null;
        }
        Plan plan = plans.remove(c.request());
        if (!quote && plan == null) return null;
        List<Target> candidates = new ArrayList<>();
        Set<String> live = new TreeSet<>(online.get());
        if (plan == null) {
            String only = single ? id(args,"target_ref") : null;
            for (String ref : live) {
                if (single && !ref.equals(only) || ref.compareTo(after) <= 0) continue;
                Object player = authorizedPlayer(world, ref);
                if (player != null) candidates.add(new Target(ref, player));
            }
        } else candidates.addAll(plan.targets);
        int end = plan == null ? Math.min(limit,candidates.size()) : Math.min(limit,plan.end);
        int remaining = 0, bytes = 0;
        List<Target> selected = new ArrayList<>();
        var rows = new JsonArray();
        for (int i = 0; i < candidates.size(); i++) {
            Target target = candidates.get(i);
            if (!live.contains(target.ref) || plan != null && authorizedPlayer(world,target.ref) != target.player) continue;
            // Pin the START boundary. Recheck the tail for an accurate count, never read its inventory.
            if (i >= end) { remaining++; continue; }
            if (quote) {
                selected.add(target);
                continue;
            }
            JsonObject row = sample(target.player,target.ref,c.nowTick());
            if (row == null) continue;
            int size = row.toString().getBytes(StandardCharsets.UTF_8).length + 1;
            if (size > ROW_BYTES - bytes) {
                if (rows.isEmpty()) return null; // unrepresentable even on a fresh page
                end = i;
                remaining++;
                continue;
            }
            bytes += size;
            rows.add(row);
            selected.add(target);
        }
        if (single && selected.isEmpty()) return null;
        if (quote) {
            if (plans.size() >= 128) return null;
            plans.put(c.request(), new Plan(List.copyOf(candidates),end));
        }
        JsonObject data = new JsonObject();
        if (single && !rows.isEmpty()) data = rows.get(0).getAsJsonObject();
        else data.add("targets", rows);
        if (remaining > 0) {
            data.addProperty("truncated", true);
            data.addProperty("remaining", remaining);
            if (!selected.isEmpty()) data.addProperty("next_cursor", selected.get(selected.size()-1).ref);
            else if (!quote) {
                String token = "mc_"+UUID.randomUUID().toString().replace("-","").substring(0,24);
                if (emptyCursors.size()>=128) emptyCursors.remove(emptyCursors.keySet().iterator().next());
                emptyCursors.put(token,candidates.get(end-1).ref);
                data.addProperty("next_cursor",token);
            }
        }
        return new Page(data, selected.stream().map(Target::ref).toList());
    }

    public JsonObject scan(WorldBridgePort world, String target, long tick) {
        Object player = authorizedPlayer(world, target);
        return player == null ? null : sample(player,target,tick);
    }

    private JsonObject sample(Object player, String target, long tick) {
        try {
            Sample sample = inventory.read(player);
            if (sample == null) return null;
            JsonArray items = new JsonArray();
            for (Item item : sample.inventory()) {
                if (item.count() <= 0) continue;
                JsonObject stack = new JsonObject();
                stack.addProperty("item_id", item.itemId());
                stack.addProperty("count", item.count());
                items.add(stack);
            }
            JsonObject result = new JsonObject();
            result.addProperty("target_ref", target);
            result.addProperty("seen_tick", encodeTick(tick));
            result.add("pos", PerceptionEngine.position(sample.x(), sample.y(), sample.z()));
            result.add("inventory", items);
            return result;
        } catch (RuntimeException | LinkageError missing) {
            return null;
        }
    }

    /** Local read-only spectator projection. Uses the exact same live anti-helmet gate. */
    public JsonArray spectatorExposed(WorldBridgePort world, long tick) {
        JsonArray out = new JsonArray();
        for (String target : targets(world)) {
            JsonObject row = scan(world, target, tick);
            if (row != null) out.add(row);
        }
        return out;
    }
}
