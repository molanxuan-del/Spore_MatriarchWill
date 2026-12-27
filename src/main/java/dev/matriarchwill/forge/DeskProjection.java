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
    private final Deque<JsonObject> timeline = new ArrayDeque<>();

    DeskProjection(QueenAssembly stack) { this.stack = stack; }

    private static void append(Deque<JsonObject> list, JsonObject row) {
        if (list.size() >= 64) list.removeFirst();
        list.addLast(row);
    }

    void record(ToolRequest request, ToolResult result, long tick) {
        String op = request.op();
        if (stack.tools.find(op).isEmpty()) return;
        var row = new JsonObject();
        row.addProperty("tick",encodeTick(result.receivedTick()==null ? tick : result.receivedTick()));
        row.addProperty("op",op);
        boolean ok=result.accepted() && result.error()==null;
        String stage=Boolean.TRUE.equals(result.observed()) ? "observed" : Boolean.TRUE.equals(result.applied())
                ? "applied" : Boolean.TRUE.equals(result.delivered()) ? "delivered" : result.accepted() ? "accepted" : "unknown";
        boolean invalidCounts=false;
        if (op.equals("transfer_biomass")) {
            var counts=result.publicResult();
            int sent=count(counts,"in_transit_count"), review=count(counts,"transfer_review_count");
            stage="unknown";
            if (sent>=0 && review>=0 && sent+review<=10) {
                row.addProperty("in_transit_count",sent);
                row.addProperty("transfer_review_count",review);
                if (review>0) stage="pending_review";
                else if (sent>0 && ok) stage="in_transit";
            } else invalidCounts=counts.has("in_transit_count") || counts.has("transfer_review_count");
            ok &= stage.equals("in_transit");
        }
        if (result.error()==PublicError.PENDING_REVIEW && !invalidCounts) stage="pending_review";
        row.addProperty("ok",ok);
        row.addProperty("stage",stage);
        append(timeline,row);
    }

    private static int count(JsonObject data,String name) {
        try {
            int n=integer(data,name);
            return n>=0 && n<=10 ? n : -1;
        } catch (IllegalArgumentException invalid) { return -1; }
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
            if ("snapshot".equals(row.has("state") ? string(row,"state") : "")) row.remove("team_ref");
            else if (row.has("team_ref")) row.addProperty("team_ref",displayId("team",id(row,"team_ref")));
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
        registry.add(registry("BehaviorBlockRegistry",!stack.blocks.listActions().isEmpty()
                && !stack.blocks.listConditions().isEmpty() && stack.blocks.listConditions().stream().allMatch(
                        b -> stack.blocks.findCondition(b.id()).orElse(null)==b)
                && stack.blocks.listActions().stream().allMatch(b -> stack.blocks.findAction(b.id()).orElse(null)==b)));
        registry.add(registry("AdapterRegistry",stack.adapters.list().stream().anyMatch(a -> a.isAvailable())));
        registry.add(registry("GovernanceRegistry",stack.config.current() != null));
        out.add("registries",registry);
        var tools = new JsonArray();
        timeline.forEach(tools::add);
        out.add("tools",tools);
        stack.minds.transfers().summary().entrySet().forEach(e -> out.add(e.getKey(),e.getValue()));
        stack.ledger.lastTribute().ifPresent(t -> out.add("last_tribute",t.json()));
        return out;
    }
}
