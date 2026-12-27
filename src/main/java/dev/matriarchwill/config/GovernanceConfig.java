package dev.matriarchwill.config;

import com.google.gson.JsonObject;
import dev.matriarchwill.registry.GovernanceProvider;
import dev.matriarchwill.registry.GovernanceRegistry;
import net.minecraftforge.common.ForgeConfigSpec;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.fml.ModLoadingContext;
import net.minecraftforge.fml.config.ModConfig;
import net.minecraftforge.fml.event.config.ModConfigEvent;
import java.util.*;
import static dev.matriarchwill.core.Protocol.*;

/** The frozen snapshot itself supplies every TOML key, scalar type and default. */
public final class GovernanceConfig implements GovernanceProvider {
    public static final String FILE = "matriarchwill-common.toml";
    private final Map<String, ForgeConfigSpec.ConfigValue<?>> values = new LinkedHashMap<>();
    private final ForgeConfigSpec spec;
    private final GovernanceRegistry live = new GovernanceRegistry();
    private volatile boolean rejected;

    public GovernanceConfig() {
        var builder = new ForgeConfigSpec.Builder();
        GovernanceSnapshot.defaults().toJson().entrySet().forEach(entry -> {
            String key = entry.getKey();
            var value = entry.getValue().getAsJsonPrimitive();
            ForgeConfigSpec.ConfigValue<?> binding;
            if (value.isBoolean()) binding = builder.define(key, value.getAsBoolean());
            else if (value.isString()) {
                var allowed = switch (key) {
                    case "structure_grief_mode" -> List.of("standard", "hardcore", "safe_base");
                    case "renderer_mode" -> List.of("auto", "local_client", "external", "disabled");
                    case "mycelial_echo_mode" -> List.of("item", "record_only");
                    default -> throw invalid();
                };
                binding = builder.defineInList(key, value.getAsString(), allowed);
            } else if (value.getAsNumber() instanceof Double) {
                double maximum = switch (key) {
                    case "supply_loss_per_step","supply_loss_max","relay_hop_loss","relay_loss_max",
                            "transfer_abort_loss_ratio" -> 1.0;
                    case "energy_per_mind_regen_per_sec" -> GovernanceSnapshot.MAX_PER_SOURCE;
                    case "energy_base_regen_per_sec" -> Integer.MAX_VALUE;
                    case "cradle_recycle_refund_ratio" -> 0.60;
                    default -> key.startsWith("cradle_tribute_tier") ? 12.0 : Double.MAX_VALUE;
                };
                double minimum=key.endsWith("_speed_blocks_per_sec") ? Double.MIN_VALUE : 0.0;
                binding = builder.defineInRange(key, value.getAsDouble(), minimum, maximum);
            } else if (key.equals("supply_free_radius_blocks") || key.equals("supply_loss_step_blocks")
                    || key.equals("transfer_min_delay_ticks")) {
                binding = builder.defineInRange(key, value.getAsInt(), 1, Integer.MAX_VALUE);
            } else if (Set.of("direct_per_mind_slots","direct_per_tower_slots","vault_per_mind_cap_b",
                    "energy_per_mind_cap","hatch_slots_per_mind","hatch_slots_per_cradle").contains(key)) {
                binding = builder.defineInRange(key, value.getAsInt(), 0, GovernanceSnapshot.MAX_PER_SOURCE);
            } else if (key.startsWith("hatch_time_")) {
                binding = builder.defineInRange(key, value.getAsInt(), 1, Integer.MAX_VALUE / 20);
            } else binding = builder.defineInRange(key, value.getAsInt(), 0, Integer.MAX_VALUE);
            values.put(key, binding);
        });
        spec = builder.build();
    }

    public ForgeConfigSpec spec() { return spec; }
    @Override public GovernanceSnapshot current() { return live.current(); }
    public boolean rejectedReload() { return rejected; }

    public void register(IEventBus modBus, ModLoadingContext context) {
        modBus.addListener(this::loading);
        modBus.addListener(this::reloading);
        context.registerConfig(ModConfig.Type.COMMON, spec, FILE);
    }
    private void loading(ModConfigEvent.Loading event) { if (event.getConfig().getSpec() == spec) reload(); }
    private void reloading(ModConfigEvent.Reloading event) { if (event.getConfig().getSpec() == spec) reload(); }

    /** Cross-key invariants are checked before publishing, retaining the last good revision on failure. */
    public boolean reload() {
        var tree = new JsonObject();
        try {
            values.forEach((key, binding) -> {
                Object value = binding.get();
                if (value instanceof Number n) tree.addProperty(key, n);
                else if (value instanceof Boolean b) tree.addProperty(key, b);
                else tree.addProperty(key, (String) value);
            });
            live.register(GovernanceSnapshot.fromJson(tree));
            rejected = false;
            return true;
        } catch (IllegalArgumentException invalid) {
            rejected = true;
            return false;
        }
    }
}
