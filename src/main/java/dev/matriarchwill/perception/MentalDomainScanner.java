package dev.matriarchwill.perception;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.matriarchwill.api.WorldBridgePort;
import dev.matriarchwill.registry.ModAdapter;
import java.util.List;
import static dev.matriarchwill.core.Protocol.*;

/** Inventory is read lazily, exclusively behind both live native gates. */
public final class MentalDomainScanner {
    public record Item(String itemId, int count) {}
    public record Sample(double x, double y, double z, List<Item> inventory) {}
    @FunctionalInterface public interface Inventory { Sample read(Object player); }

    private final ModAdapter adapter;
    private final String queen;
    private final Inventory inventory;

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
            if (owner == null || player == null || !adapter.isAvailable()
                    || !adapter.isInMatriarchMentalDomain(owner, player)
                    || adapter.wearsMentalProtectionHelmet(player)) return null;
            return player;
        } catch (RuntimeException | LinkageError missing) { return null; }
    }

    public boolean available(WorldBridgePort world, String target) {
        return authorizedPlayer(world, target) != null;
    }

    public JsonObject scan(WorldBridgePort world, String target, long tick) {
        Object player = authorizedPlayer(world, target);
        if (player == null) return null;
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
}
