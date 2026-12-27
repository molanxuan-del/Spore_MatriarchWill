package dev.matriarchwill.registry;

import dev.matriarchwill.api.WorldBridgePort.BlockPos;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import static dev.matriarchwill.core.Protocol.*;

/** A stable registration snapshot. Never run optional mod code while holding the registry lock. */
public final class AdapterRegistry {
    private final Map<String, ModAdapter> adapters = new LinkedHashMap<>();

    public void register(ModAdapter adapter) {
        String key = id(adapter.adapterId());
        synchronized (this) {
            require(adapters.putIfAbsent(key, adapter) == null);
        }
    }

    public synchronized Optional<ModAdapter> find(String adapterId) {
        return Optional.ofNullable(adapters.get(adapterId));
    }

    public synchronized List<ModAdapter> list() { return List.copyOf(adapters.values()); }

    /** Ordered, explicit ownership. Unknown subjects never cause a second adapter to fire or spawn. */
    public Optional<ModAdapter> owner(String species) {
        return list().stream().filter(adapter -> adapter.describe(species).isPresent()).findFirst();
    }
    public SpeciesClassification describe(String species) {
        return owner(species).flatMap(adapter -> adapter.describe(species)).orElseGet(() ->
                new SpeciesClassification("unknown",dev.matriarchwill.core.UnitTier.UNKNOWN,
                        java.util.Set.of(),false,false,false,false));
    }
    public SpeciesClassification classify(Object actor) {
        for (var adapter : list()) if (adapter.isAvailable()) {
            var match=adapter.classify(actor);
            if (match!=null && (match.tier()!=dev.matriarchwill.core.UnitTier.UNKNOWN
                    || match.multipart() || match.projectile() || adapter.describe(match.species()).isPresent())) return match;
        }
        return describe("unknown");
    }

    /** Veto on any protection, missing active adapters or inability to establish permission. */
    public boolean isProtectedBlock(Object level, BlockPos pos, Object actor) {
        boolean checked = false;
        for (ModAdapter adapter : list()) {
            try {
                if (!adapter.isAvailable()) continue;
                if (adapter.isProtectedBlock(level, pos, actor)) return true;
                checked = true;
            } catch (RuntimeException | LinkageError unavailable) {
                return true;
            }
        }
        return !checked;
    }
}
