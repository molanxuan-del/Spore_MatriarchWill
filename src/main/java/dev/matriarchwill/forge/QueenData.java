package dev.matriarchwill.forge;

import com.google.gson.*;
import dev.matriarchwill.config.GovernanceSnapshot;
import dev.matriarchwill.core.*;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.saveddata.SavedData;
import java.nio.charset.StandardCharsets;
import java.util.*;
import static dev.matriarchwill.core.Protocol.*;

/** Overworld-private data. Independent of Spore's own storage and the echo ledger. */
public final class QueenData extends SavedData {
    public static final String KEY = "matriarchwill";
    public static final int SCHEMA_VERSION = 2;
    public enum Section {
        VAULT, MIND_RECEIPTS, DIRECT_SEATS, ELITES, FORMATIONS, POSTS, ORDERS, RESEARCH,
        TEMPLATES, MUTATION_BATCHES, PRODUCTION, HATCH_QUEUE, LOCAL_RULES;
        String key() { return name().toLowerCase(Locale.ROOT); }
    }

    /** Restore only data. Never issue a spawn, refund or shot from a load callback. */
    public interface Storage {
        JsonObject snapshot();
        void restore(JsonObject saved);
    }

    private SessionAuthManager auth = new SessionAuthManager();
    private IdempotencyLedger ledger = new IdempotencyLedger();
    private GovernanceSnapshot setup = GovernanceSnapshot.defaults();
    private final EnumMap<Section, JsonObject> sections = new EnumMap<>(Section.class);
    private final EnumMap<Section, Storage> bindings = new EnumMap<>(Section.class);
    private final Map<String, Map<String, String>> reconciliation = new LinkedHashMap<>();
    private JsonObject plan = new JsonObject();
    private String planReign;
    private OverviewToolHandlers overview;
    private CompoundTag damaged;
    private final Map<String,JsonObject> domain = new LinkedHashMap<>();
    private QueenAssembly live;
    private CompoundTag source;

    /** Restore all sections before constructing services, then checkpoint once per save. */
    Map<String,JsonObject> bindDomains() {
        for (Section section : Section.values()) bind(section,new Storage() {
            @Override public JsonObject snapshot() { return domain.get(section.key()); }
            @Override public void restore(JsonObject saved) { domain.put(section.key(),saved); }
        });
        return Map.copyOf(domain);
    }
    void active(QueenAssembly assembly) {
        require(auth == assembly.core.auth() && ledger == assembly.core.ledger());
        if (overview == null) attach(assembly.core);
        else overview = assembly.core.overview();
        live = assembly;
        source = null;
    }
    void checkpoint() {
        if (live == null) return;
        domain.putAll(DomainState.snapshot(live));
        require(domain.size() == Section.values().length);
    }
    void detach() { checkpoint(); live = null; setDirty(); }
    boolean quarantine() {
        if (source == null) return false;
        damaged = source;
        return true;
    }

    public static QueenData get(MinecraftServer server) {
        return server.overworld().getDataStorage().computeIfAbsent(QueenData::load, QueenData::new, KEY);
    }
    public SessionAuthManager auth() { return auth; }
    public IdempotencyLedger ledger() { return ledger; }
    public GovernanceSnapshot setupSnapshot() { return setup; }
    public void setupSnapshot(GovernanceSnapshot snapshot) { setup = snapshot; setDirty(); }
    public boolean quarantined() { return damaged != null; }

    public void bind(Section section, Storage storage) {
        require(!quarantined() && !bindings.containsKey(section));
        if (sections.containsKey(section)) storage.restore(sections.get(section).deepCopy());
        bindings.put(section, storage);
    }

    public void attach(QueenCore core) {
        require(core.auth() == auth && core.ledger() == ledger && !quarantined());
        overview = core.overview();
        if (Objects.equals(planReign,auth.scopes().queenEpoch())) overview.restorePlan(plan);
        setDirty();
    }

    /** Persist native attempts before dispatch. Missing evidence on restart blocks the order. */
    public void pending(String orderId) {
        require(!currentAttempts().containsKey(id(orderId)) && !ledger.needsReview(auth.scopes(), orderId));
        currentAttempts().put(orderId, "awaiting_entity");
        ledger.awaitingEntity(auth.scopes(), orderId);
        setDirty();
    }

    public void reconcile(String orderId, boolean verified) {
        require("awaiting_entity".equals(currentAttempts().get(id(orderId))));
        ledger.verified(auth.scopes(), orderId);
        if (verified) currentAttempts().remove(orderId);
        else {
            currentAttempts().put(orderId, "needs_review");
            ledger.freeze(auth.scopes(), orderId);
        }
        setDirty();
    }

    private Map<String, String> currentAttempts() {
        return reconciliation.computeIfAbsent(auth.scopes().queenEpoch(), ignored -> new LinkedHashMap<>());
    }

    public Map<String, String> pendingOrders() { return Map.copyOf(currentAttempts()); }

    private static void put(CompoundTag tag, String key, JsonObject tree) {
        // Byte arrays avoid the NBT modified-UTF string limit for large ledgers.
        tag.putByteArray(key, tree.toString().getBytes(StandardCharsets.UTF_8));
    }

    private static JsonObject read(CompoundTag tag, String key) {
        return JsonParser.parseString(new String(tag.getByteArray(key), StandardCharsets.UTF_8)).getAsJsonObject();
    }

    @Override public CompoundTag save(CompoundTag tag) {
        if (quarantined()) return damaged.copy();
        checkpoint();
        tag.putInt("schema_version", SCHEMA_VERSION);
        var privateState = auth.save();
        put(tag, "authorization", privateState);
        tag.putString("world_key", auth.scopes().worldKey());
        tag.putString("queen_epoch", auth.scopes().queenEpoch());
        tag.putString("dimension", auth.dimension());
        if (auth.owner() != null) tag.putUUID("owner_queen_uuid", auth.owner());
        put(tag, "setup_config_snapshot", setup.toJson());
        put(tag, "idempotency", ledger.save());
        put(tag, "wake_plan", overview == null ? plan : overview.savePlan());
        var attempts = new JsonObject();
        reconciliation.forEach((epoch, records) -> {
            var group = new JsonObject();
            records.forEach(group::addProperty);
            attempts.add(epoch, group);
        });
        put(tag, "reconciliation", attempts);
        for (var section : Section.values()) {
            var binding = bindings.get(section);
            var value = binding == null ? sections.get(section) : binding.snapshot();
            if (value != null) put(tag, section.key(), value);
        }
        return tag;
    }

    public static QueenData load(CompoundTag tag) {
        var data = new QueenData();
        try {
            require(tag.getInt("schema_version") == SCHEMA_VERSION);
            data.auth = SessionAuthManager.restore(read(tag, "authorization"));
            require(data.auth.scopes().worldKey().equals(tag.getString("world_key"))
                    && data.auth.scopes().queenEpoch().equals(tag.getString("queen_epoch"))
                    && data.auth.dimension().equals(tag.getString("dimension"))
                    && Objects.equals(data.auth.owner(), tag.hasUUID("owner_queen_uuid") ? tag.getUUID("owner_queen_uuid") : null));
            var config = read(tag, "setup_config_snapshot");
            // Only stored v2 authorization snapshots may omit the later settings.
            var defaults = GovernanceSnapshot.defaults().toJson();
            if (config.has("hatch_base_rate")) {
                var replaced = List.of("cradle_tribute_b_per_min","hatch_base_rate","hatch_per_cradle","hatch_max_cradles",
                        "hatch_normal","hatch_evolved","hatch_hyper","hatch_calamity");
                require(config.size()==109 || config.size()==112);
                for (String key : replaced) require(integer(config,key)>=0);
                replaced.forEach(config::remove);
                defaults.entrySet().forEach(e -> {
                    String k=e.getKey();
                    if (k.startsWith("hatch_") || k.startsWith("cradle_") || k.equals("cost_organ_cradle_e")) {
                        require(!config.has(k));
                        config.add(k,e.getValue());
                    }
                });
                var cooling=List.of("mind_cooling_per_sec","chest_open_bonus_cooling_per_sec","chest_close_delay_ticks");
                if (cooling.stream().noneMatch(config::has)) cooling.forEach(key -> config.add(key, defaults.get(key)));
            }
            if (config.size()==119) {
                for (String key : List.of("supply_free_radius_blocks","supply_loss_step_blocks","supply_loss_per_step",
                        "supply_loss_max","relay_hop_loss","relay_loss_max","transfer_speed_blocks_per_sec",
                        "relay_speed_blocks_per_sec","transfer_min_delay_ticks","transfer_abort_loss_ratio")) {
                    require(!config.has(key));
                    config.add(key,defaults.get(key));
                }
            }
            data.setup = GovernanceSnapshot.fromJson(config);
            data.ledger = IdempotencyLedger.restore(read(tag, "idempotency"));
            data.plan = read(tag, "wake_plan");
            data.planReign = data.auth.scopes().queenEpoch();
            read(tag, "reconciliation").entrySet().forEach(group -> {
                var scope = new Envelope.ReignScopes(data.auth.scopes().worldKey(), data.auth.scopes().sessionEpoch(), id(group.getKey()));
                var records = new LinkedHashMap<String, String>();
                group.getValue().getAsJsonObject().entrySet().forEach(entry -> {
                    String state = entry.getValue().getAsString();
                    require(Set.of("awaiting_entity", "needs_review").contains(state));
                    records.put(id(entry.getKey()), state);
                    if (state.equals("needs_review")) data.ledger.freeze(scope, entry.getKey());
                    else data.ledger.awaitingEntity(scope, entry.getKey());
                });
                data.reconciliation.put(scope.queenEpoch(), records);
            });
            for (var section : Section.values()) if (tag.contains(section.key()))
                data.sections.put(section, read(tag, section.key()));
            data.source = tag.copy();
            return data;
        } catch (RuntimeException corrupt) {
            var blocked = new QueenData();
            blocked.damaged = tag.copy();
            return blocked;
        }
    }
}
