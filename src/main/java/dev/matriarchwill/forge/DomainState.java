package dev.matriarchwill.forge;

import com.google.gson.*;
import dev.matriarchwill.economy.QueenLedger;
import dev.matriarchwill.hatch.ProductionManager;
import dev.matriarchwill.mind.MindNetworkManager;
import dev.matriarchwill.spore.SporeCoolingController;
import java.util.*;
import static dev.matriarchwill.core.Protocol.*;

/** The thirteen private SavedData partitions, represented without any Minecraft classes. */
final class DomainState {
    private static final Gson STORAGE = new Gson();
    private final Map<String,JsonObject> sections;

    DomainState(Map<String,JsonObject> sections) {
        this.sections = sections;
    }

    QueenLedger.State ledger() {
        var vault = sections.get("vault");
        return vault == null ? null : STORAGE.fromJson(object(vault,"ledger"), QueenLedger.State.class);
    }

    void restore(QueenAssembly a) {
        if (sections.isEmpty()) return;
        var epoch = id(sections.get("vault"),"reign");
        if (!epoch.equals(a.scope.queenEpoch())) {
            // Balances and unresolved holds are world-wide. Military authority never crosses a reign.
            require(a.world.roster(Set.of(),Set.of(),Set.of()));
            a.world.newReign(object(sections.get("mind_receipts"),"native"));
            return;
        }
        var mind = sections.get("mind_receipts").deepCopy();
        a.world.restorePrivate(object(mind,"native"));
        mind.remove("native");
        var research = sections.get("research");
        mind.add("research", research.get("node"));
        mind.add("revision", research.get("revision"));
        mind.add("rules", sections.get("local_rules"));
        a.minds.restore(epoch, STORAGE.fromJson(mind, MindNetworkManager.State.class));
        var legion = new JsonObject();
        for (var group : List.of("direct_seats","elites","formations","posts"))
            sections.get(group).entrySet().forEach(e -> legion.add(e.getKey(),e.getValue()));
        a.legion.restore(legion);
        var orders = sections.get("orders");
        a.legion.restoreReports(orders.getAsJsonArray("reports"));
        a.fire.restore(orders.getAsJsonArray("bombardment"));
        a.behavior.restore(sections.get("templates"));
        a.evolution.restore(sections.get("mutation_batches"));
        var production = sections.get("production").deepCopy();
        production.add("queue", sections.get("hatch_queue"));
        a.production.restore(STORAGE.fromJson(production,ProductionManager.State.class));
        if (sections.get("vault").has("vent")) {
            var vent = STORAGE.fromJson(object(sections.get("vault"),"vent"),SporeCoolingController.Saved.class);
            a.restoreVent(vent);
        }
    }

    private static JsonObject fields(JsonObject source, String... keys) {
        JsonObject group = new JsonObject();
        for (String key : keys) group.add(key,source.get(key));
        return group;
    }

    static Map<String,JsonObject> snapshot(QueenAssembly a) {
        var saved = new LinkedHashMap<String,JsonObject>();
        var vault = new JsonObject();
        vault.addProperty("reign", a.scope.queenEpoch());
        vault.add("ledger", STORAGE.toJsonTree(a.ledger.save()));
        vault.add("vent", STORAGE.toJsonTree(a.saveVent()));
        saved.put("vault",vault);
        var mind = STORAGE.toJsonTree(a.minds.save(a.scope.queenEpoch())).getAsJsonObject();
        mind.add("native",a.world.privateState());
        var research = new JsonObject();
        research.add("node",mind.remove("research"));
        research.add("revision",mind.remove("revision"));
        saved.put("research",research);
        saved.put("local_rules",mind.remove("rules").getAsJsonObject());
        saved.put("mind_receipts",mind);
        var legion = a.legion.snapshot();
        saved.put("direct_seats",fields(legion,"direct"));
        saved.put("elites",fields(legion,"elite"));
        saved.put("formations",fields(legion,"teams","standby","retired","ready","snapshots","successors"));
        saved.put("posts",fields(legion,"rallies"));
        var orders = new JsonObject();
        orders.add("reports",a.legion.reports());
        orders.add("bombardment",a.fire.snapshot());
        saved.put("orders",orders);
        saved.put("templates",a.behavior.snapshot());
        saved.put("mutation_batches",a.evolution.snapshot());
        var production = STORAGE.toJsonTree(a.production.save()).getAsJsonObject();
        saved.put("hatch_queue",production.remove("queue").getAsJsonObject());
        saved.put("production",production);
        return saved;
    }
}
