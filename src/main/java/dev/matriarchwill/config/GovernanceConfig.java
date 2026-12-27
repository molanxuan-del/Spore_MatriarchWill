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
                double maximum = key.equals("cradle_recycle_refund_ratio") ? 0.60
                        : key.startsWith("cradle_tribute_tier") ? 12.0 : Double.MAX_VALUE;
                binding = builder.defineInRange(key, value.getAsDouble(), 0.0, maximum);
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
