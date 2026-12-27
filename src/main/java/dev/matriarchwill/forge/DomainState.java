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
        if (vault==null) return null;
        var ledger=object(vault,"ledger").deepCopy();
        if (!ledger.has("cradleRemainder")) {
            // Legacy cradle tribute saved twelfths. New rates can be fractional.
            object(ledger,"sources").entrySet().forEach(e -> {
                if (!e.getKey().startsWith("CRADLE/")) return;
                var source=e.getValue().getAsJsonObject();
                int old=integer(source,"fraction");
                require(old>=0 && old<12);
                source.addProperty("fraction",old*FIXED_SCALE);
            });
        }
        return STORAGE.fromJson(ledger, QueenLedger.State.class);
    }

    void restore(QueenAssembly a) {
        if (sections.isEmpty()) return;
        var epoch = id(sections.get("vault"),"reign");
        var research=sections.get("research");
        var discovery=STORAGE.fromJson(research.get("discovery"),dev.matriarchwill.perception.PerceptionEngine.DiscoverySnapshot.class);
        if (discovery!=null) require(epoch.equals(discovery.queenEpoch()));
        a.perception.restore(discovery,"inherit".equals(a.world.auth.memoryPolicy()));
        if (!epoch.equals(a.scope.queenEpoch())) {
            // Archive unresolved liabilities without inheriting holds or purchasing power.
            a.ledger.resetForNewReign(a.config.current());
            var previous=sections.get("mind_receipts");
            var nativeState=object(previous,"native").deepCopy();
            if (previous.has("accountAudit")) nativeState.add("accountAudit",previous.get("accountAudit"));
            a.world.newReign(nativeState);
            return;
        }
        var mind = sections.get("mind_receipts").deepCopy();
        a.world.restorePrivate(object(mind,"native"));
        mind.remove("native");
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
        var queue=sections.get("hatch_queue").deepCopy();
        if (!queue.has("active") && queue.has("progress")) upgradeQueue(a,production,queue);
        production.add("queue",queue);
        a.production.restore(STORAGE.fromJson(production,ProductionManager.State.class));
        if (sections.get("vault").has("vent")) {
            var vent = STORAGE.fromJson(object(sections.get("vault"),"vent"),SporeCoolingController.Saved.class);
            a.restoreVent(vent);
        }
    }

    /** Preserve the completed fraction of the former single line. Never dispatch during conversion. */
    private static void upgradeQueue(QueenAssembly a,JsonObject production,JsonObject queue) {
        var orders=object(production,"orders");
        var settings=a.config.current();
        orders.entrySet().forEach(e -> {
            var plan=object(e.getValue().getAsJsonObject(),"plan");
            var tier=a.world.tier(string(plan,"species"));
            plan.addProperty("durationTicks",settings.hatchTicks(tier));
            if (tier==dev.matriarchwill.core.UnitTier.CALAMITY) plan.addProperty("kind","spore:reconstructor");
        });
        for (var raw : queue.getAsJsonArray("waiting")) {
            var line=raw.getAsJsonObject();
            line.add("ticks",object(object(orders,id(line,"id")),"plan").get("durationTicks"));
        }
        var slots=new JsonArray();
        long progress=queue.get("progress").getAsLong();
        if (queue.has("running") && !queue.get("running").isJsonNull()) {
            var line=object(queue,"running");
            long full=1200L*integer(line,"points");
            require(progress>=0 && progress<full);
            int ticks=integer(object(object(orders,id(line,"id")),"plan"),"durationTicks");
            line.addProperty("ticks",ticks);
            var slot=new JsonObject();
            slot.add("line",line);
            slot.addProperty("elapsed",Math.min(ticks-1,(int)((double)progress / full * ticks)));
            slots.add(slot);
        } else require(progress==0);
        queue.add("active",slots);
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
        research.add("discovery",STORAGE.toJsonTree(a.perception.snapshot()));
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
        orders.add("bombardment",a.fire.snapshot(a.world.now));
        saved.put("orders",orders);
        saved.put("templates",a.behavior.snapshot());
        saved.put("mutation_batches",a.evolution.snapshot());
        var production = STORAGE.toJsonTree(a.production.save()).getAsJsonObject();
        saved.put("hatch_queue",production.remove("queue").getAsJsonObject());
        saved.put("production",production);
        return saved;
    }
}
