package dev.matriarchwill.perception;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.matriarchwill.api.WorldBridgePort;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import static dev.matriarchwill.core.Protocol.*;

/** No inventory method on this port. Each observation needs consecutive sightings and live LOS. */
public final class SeeThroughEvaluator {
    public record Gear(String itemId, boolean enchanted) {
        JsonObject json() {
            JsonObject item = new JsonObject();
            item.addProperty("item_id", itemId);
            item.addProperty("enchanted", enchanted);
            return item;
        }
    }
    public record Visible(String playerName, float hp, float max, List<String> buffs,
                          Gear main, Gear off, List<Gear> armor) {}
    public interface Sight {
        boolean visible(Object observer, Object player);
        Visible equipment(Object player);
    }
    private record Pair(String observer, String target) {}
    private record Streak(long first, long last) {}
    private final Map<Pair, Streak> sightings = new HashMap<>();
    private final Sight sight;

    public SeeThroughEvaluator(Sight sight) { this.sight = sight; }

    public void sample(String observer, String target, long tick, boolean visible) {
        Pair key = new Pair(id(observer), id(target));
        if (!visible) {
            sightings.remove(key);
            return;
        }
        Streak previous = sightings.get(key);
        long start = previous != null && previous.last >= tick - 1 && previous.last <= tick ? previous.first : tick;
        sightings.put(key, new Streak(start, tick));
    }

    public void interrupt(String observer) {
        sightings.keySet().removeIf(key -> key.observer.equals(observer) || key.target.equals(observer));
    }

    public void expire(long now) { sightings.values().removeIf(s -> s.last < now - 1); }

    private Object authorizedPlayer(WorldBridgePort world, String observer, String target, long now) {
        world.requireMainThread();
        Pair key = new Pair(observer, target);
        Streak streak = sightings.get(key);
        if (streak == null || streak.first >= now || streak.last < now - 1 || streak.last > now) return null;
        Object eye = world.entity(observer).orElse(null);
        Object player = world.entity(target).orElse(null);
        if (eye == null || player == null || !sight.visible(eye, player)) return null;
        return player;
    }

    public boolean available(WorldBridgePort world, String observer, String target, long now) {
        return authorizedPlayer(world, observer, target, now) != null;
    }

    public JsonObject inspect(WorldBridgePort world, String observer, String target, long now) {
        Object player = authorizedPlayer(world, observer, target, now);
        if (player == null) return null;
        Visible view = sight.equipment(player);
        if (view == null || view.armor.size() != 4) return null;
        JsonObject out = new JsonObject();
        out.addProperty("player_name", view.playerName);
        out.addProperty("hp", view.hp);
        out.addProperty("hp_max", view.max);
        JsonArray buffs = new JsonArray();
        view.buffs.forEach(buffs::add);
        out.add("buffs", buffs);
        out.add("main_hand", view.main.json());
        out.add("off_hand", view.off.json());
        JsonArray armor = new JsonArray();
        view.armor.forEach(item -> armor.add(item.json()));
        out.add("armor", armor);
        out.addProperty("seen_tick", encodeTick(now));
        return out;
    }
}
