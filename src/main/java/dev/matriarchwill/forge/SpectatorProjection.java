package dev.matriarchwill.forge;

import com.google.gson.*;
import dev.matriarchwill.config.GovernanceSnapshot;
import static dev.matriarchwill.core.Protocol.*;

/**
 * Local read-only spectator snapshot for the single-machine RTS Command Deck.
 * Physically separated from public redacted desk.json and replay.jsonl.
 * Never mutates gameplay state and is throttled to once every 20 ticks on the main thread.
 */
final class SpectatorProjection {
    private static final long INTERVAL_TICKS = 20L;
    private final QueenAssembly stack;
    private long lastTick = Long.MIN_VALUE;
    private String lastSession = "";

    SpectatorProjection(QueenAssembly stack) {
        this.stack = stack;
    }

    JsonObject snapshot(long tick, String session, String renderer, JsonObject brief) {
        boolean changedSession = !session.equals(lastSession);
        if (!changedSession && tick - lastTick < INTERVAL_TICKS) return null;
        lastTick = tick;
        lastSession = session;

        var auth = stack.core.auth();
        var scope = auth.scopes();
        GovernanceSnapshot g = stack.config.current();
        var out = new JsonObject();
        out.addProperty("schema", SCHEMA);
        out.addProperty("kind", "local_spectator");
        out.addProperty("world_key", scope.worldKey());
        out.addProperty("session_epoch", scope.sessionEpoch());
        out.addProperty("queen_epoch", scope.queenEpoch());
        out.addProperty("tick", encodeTick(tick));
        out.addProperty("reign_mode", auth.reignMode());
        out.addProperty("requires_setup", auth.requiresSetup());
        out.addProperty("renderer_status", renderer);
        out.addProperty("structure_grief_mode", g.structureGriefMode().wire());
        out.addProperty("blind_species_discovery", g.blindSpeciesDiscovery());
        out.addProperty("allow_armed_nuke_bombard", g.allowArmedNukeBombard());
        if (brief != null) out.add("wake", brief.deepCopy());

        if (!auth.active()) return out;

        var site = stack.world.queenSite();
        if (site != null) {
            var q = new JsonObject();
            q.addProperty("dimension", site.dimension());
            q.addProperty("x", site.center().x());
            q.addProperty("y", site.center().y());
            q.addProperty("z", site.center().z());
            out.add("queen_site", q);
        }

        out.add("balance", stack.core.balance().json());
        var vent = stack.coolingJson();
        var groups = new JsonArray();
        for (boolean ok : stack.world.tendrils()) {
            var row = new JsonObject();
            row.addProperty("alive", ok);
            groups.add(row);
        }
        vent.add("tendrils", groups);
        out.add("vent_heat", vent);

        out.add("intel", stack.perception.spectatorIntel(tick, stack.world));
        var images = new JsonArray();
        for (var frame : stack.vision.catalog(tick)) images.add(frame);
        out.add("images", images);
        out.add("minds", stack.minds.spectatorMinds(g));
        out.add("transfers", stack.minds.transfers().summary());
        out.add("cradles", stack.ledger.spectatorCradles(g));
        out.add("production", stack.production.spectatorProduction());
        out.add("forces", stack.legion.spectatorForces());
        out.add("bombards", stack.fire.spectatorBombards());
        out.add("behavior", stack.behavior.spectatorBehavior());
        out.add("mutations", stack.evolution.spectatorMutations());
        return out;
    }
}
