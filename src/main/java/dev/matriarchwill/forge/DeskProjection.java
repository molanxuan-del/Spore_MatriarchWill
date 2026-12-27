package dev.matriarchwill.forge;

import com.google.gson.*;
import dev.matriarchwill.core.Envelope.*;
import dev.matriarchwill.registry.ToolSpec;
import java.util.*;
import static dev.matriarchwill.core.Protocol.*;

/** Public allowlist. Never copy arguments, private receipts, aliases of players or free text into desk.json. */
final class DeskProjection {
    private final QueenAssembly stack;
    private final Map<String,String> labels=new LinkedHashMap<>();
    private String displayId(String key, String ref) {
        return labels.computeIfAbsent(key+"/"+ref, ignored -> key + (labels.size()+1));
    }
    private final Deque<JsonObject> timeline = new ArrayDeque<>(), transfers = new ArrayDeque<>();

    DeskProjection(QueenAssembly stack) { this.stack = stack; }

    private static void append(Deque<JsonObject> list, JsonObject row) {
        if (list.size() >= 64) list.removeFirst();
        list.addLast(row);
    }

    void record(ToolRequest request, ToolResult result, long tick) {
        String op = request.op();
        if (stack.tools.find(op).isEmpty()) return;
        var row = new JsonObject();
        row.addProperty("tick",encodeTick(tick));
        row.addProperty("op",op);
        row.addProperty("ok",result.accepted());
        if (result.accepted()) row.addProperty("stage",Boolean.TRUE.equals(result.observed()) ? "observed"
                : Boolean.TRUE.equals(result.applied()) ? "applied" : Boolean.TRUE.equals(result.delivered()) ? "delivered" : "accepted");
        append(timeline,row);
        if (!op.equals("transfer_biomass") || !result.accepted()) return;
        for (var raw : result.privateResult().getAsJsonArray("results")) {
            var leg = raw.getAsJsonObject();
            if (!string(leg,"status").equals("applied")) continue;
            String from = id(leg,"from"), to = id(leg,"to");
            if (!from.equals("vault") && !to.equals("vault")) continue;
            boolean send = from.equals("vault");
            var movement = new JsonObject();
            movement.addProperty("tick",encodeTick(tick));
            movement.addProperty("node_ref",send ? to : from);
            movement.addProperty("direction",send ? "to_mind" : "to_vault");
            movement.addProperty("vault_delta_b",string(leg,"vault_delta_b"));
            movement.addProperty("mind_delta_b",string(leg,"mind_delta_b"));
            append(transfers,movement);
        }
    }

    private static JsonObject registry(String name, boolean ready) {
        var row = new JsonObject();
        row.addProperty("registry",name);
        row.addProperty("status",ready ? "ready" : "unavailable");
        return row;
    }

    JsonObject panels() {
        var out = new JsonObject();
        out.addProperty("structure_grief_mode",stack.config.current().structureGriefMode().wire());
        out.add("production",stack.ledger.productionTelemetry());
        var vent = stack.coolingJson();
        var groups = new JsonArray();
        for (boolean ok : stack.world.tendrils()) {
            var row = new JsonObject();
            row.addProperty("alive",ok);
            groups.add(row);
        }
        vent.add("tendrils",groups);
        out.add("vent_heat",vent);
        var minds = new JsonArray();
        for (var item : stack.minds.summary()) {
            var node = item.getAsJsonObject();
            var row = new JsonObject();
            for (String key : List.of("node_ref","online","is_research","dormant","balance_b","reserved_b","available_b"))
                if (node.has(key)) row.add(key,node.get(key));
            minds.add(row);
        }
        out.add("minds",minds);
        var tiers = new JsonArray();
        stack.perception.counts().forEach((tier,n) -> {
            var row = new JsonObject();
            row.addProperty("tier",tier.wire());
            row.addProperty("count",n);
            tiers.add(row);
        });
        out.add("tiers",tiers);
        var forces = stack.legion.teamPanel();
        for (var raw : forces) {
            var row = raw.getAsJsonObject();
            row.addProperty("team_ref",displayId("team",id(row,"team_ref")));
        }
        out.add("forces",forces);
        var orders = stack.legion.orderPanel();
        stack.fire.appendPanel(orders);
        for (var raw : orders) {
            var row = raw.getAsJsonObject();
            row.addProperty("order_id",displayId("order",id(row,"order_id")));
        }
        out.add("orders",orders);
        var templates = new JsonArray();
        stack.behavior.versions().forEach((id,rev) -> {
            var row = new JsonObject();
            row.addProperty("template_ref",displayId("template",id));
            row.addProperty("rev",rev);
            templates.add(row);
        });
        out.add("templates",templates);
        var blocks = new JsonArray();
        var ids = new ArrayList<String>();
        stack.blocks.listConditions().forEach(b -> ids.add(b.id()));
        stack.blocks.listActions().forEach(b -> ids.add(b.id()));
        for (String id : ids) {
            var row = new JsonObject();
            row.addProperty("block_ref",id);
            row.addProperty("version",SCHEMA);
            blocks.add(row);
        }
        out.add("blocks",blocks);
        var registry = new JsonArray();
        registry.add(registry("ToolRegistry",stack.tools.listSpecs().stream()
                .filter(t -> ToolSpec.JAVA_BRIDGE.equals(t.layer())).allMatch(t -> stack.tools.find(t.op()).isPresent())));
        registry.add(registry("BehaviorBlockRegistry",ids.size() == 28));
        registry.add(registry("AdapterRegistry",stack.adapters.list().stream().anyMatch(a -> a.isAvailable())));
        registry.add(registry("GovernanceRegistry",stack.config.current() != null));
        out.add("registries",registry);
        var tools = new JsonArray();
        timeline.forEach(tools::add);
        out.add("tools",tools);
        var entries = new JsonArray();
        transfers.forEach(entries::add);
        out.add("transfers",entries);
        return out;
    }
}
