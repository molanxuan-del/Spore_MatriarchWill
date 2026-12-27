package dev.matriarchwill.forge;

import com.google.gson.JsonObject;
import dev.matriarchwill.core.Envelope.ReignScopes;
import dev.matriarchwill.core.GriefMode;
import java.util.HexFormat;
import java.util.UUID;
import java.security.SecureRandom;
import static dev.matriarchwill.core.Protocol.*;

/** Server-thread authorization. A saved owner is dormant until its actual entity reappears. */
public final class SessionAuthManager {
    private static final SecureRandom RANDOM = new SecureRandom();
    private final String world;
    private String session = token("ep_"), queen = token("q_");
    private String dimension = "", policy = "reset";
    private UUID owner;
    private boolean setup, paused, loaded, succeeded, cues = true;
    private GriefMode mode;

    public SessionAuthManager() { this(token("w_")); }
    private SessionAuthManager(String world) { this.world = id(world); }

    private static String token(String prefix) {
        byte[] bytes = new byte[12];
        RANDOM.nextBytes(bytes);
        return prefix + HexFormat.of().formatHex(bytes);
    }

    public ReignScopes scopes() { return new ReignScopes(world, session, queen); }
    public boolean requiresSetup() { return !setup; }
    public boolean active() { return setup && !paused && loaded && owner != null; }
    public String reignMode() { return paused ? "paused" : active() ? "active" : "waiting_matriarch"; }
    public String memoryPolicy() { return policy; }
    public boolean cues() { return cues; }
    public void cues(boolean enabled) { cues = enabled; }
    public GriefMode mode() { return mode; }
    public UUID owner() { return owner; }
    public String dimension() { return dimension; }

    public void setup(GriefMode override) {
        require(!setup);
        mode = override;
        setup = true;
        paused = false;
        rotate();
    }

    public void pause() { require(setup && !paused); paused = true; rotate(); }
    public void resume() { require(setup && paused); paused = false; rotate(); }
    public void revoke() { setup = false; paused = false; mode = null; rotate(); }
    private void rotate() { session = token("ep_"); }

    /** Caller has verified a living, loaded matriarch. Never replace an unloaded owner by inference. */
    public boolean claim(UUID candidate, String level, boolean inherit) {
        require(candidate != null && level != null && !level.isBlank());
        if (!setup || (owner != null && !owner.equals(candidate))) return false;
        if (owner == null) {
            owner = candidate;
            queen = token("q_");
            policy = succeeded && inherit ? "inherit" : "reset";
            succeeded = true;
        }
        if (!loaded || !dimension.equals(level)) rotate();
        loaded = true;
        dimension = level;
        return true;
    }

    public void unload(UUID entity) {
        if (loaded && entity.equals(owner)) { loaded = false; rotate(); }
    }

    public boolean death(UUID entity) {
        if (!entity.equals(owner)) return false;
        owner = null;
        loaded = false;
        dimension = "";
        rotate();
        return true;
    }

    /** Private SavedData only. No session token or loaded flag survives a restart. */
    public JsonObject save() {
        var data = new JsonObject();
        data.addProperty("world_key", world);
        data.addProperty("queen_epoch", queen);
        data.addProperty("dimension", dimension);
        if (owner != null) data.addProperty("owner_queen_uuid", owner.toString());
        if (mode != null) data.addProperty("mode", mode.wire());
        data.addProperty("authorized", setup);
        data.addProperty("paused", paused);
        data.addProperty("ever_claimed", succeeded);
        data.addProperty("cues", cues);
        data.addProperty("memory_policy", policy);
        return data;
    }

    public static SessionAuthManager restore(JsonObject data) {
        var auth = new SessionAuthManager(id(data, "world_key"));
        auth.queen = id(data, "queen_epoch");
        auth.dimension = string(data, "dimension");
        auth.setup = flag(data, "authorized");
        auth.paused = flag(data, "paused");
        auth.succeeded = flag(data, "ever_claimed");
        auth.cues = flag(data, "cues");
        auth.policy = string(data, "memory_policy");
        require(auth.policy.equals("reset") || auth.policy.equals("inherit"));
        if (data.has("owner_queen_uuid")) auth.owner = UUID.fromString(string(data, "owner_queen_uuid"));
        if (data.has("mode")) auth.mode = GriefMode.valueOf(string(data, "mode").toUpperCase(java.util.Locale.ROOT));
        require((auth.owner == null || auth.succeeded) && (!auth.paused || auth.setup));
        return auth;
    }
}
