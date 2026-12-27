package dev.matriarchwill.forge;

import com.google.gson.JsonObject;
import dev.matriarchwill.core.*;
import dev.matriarchwill.core.Envelope.ToolResult;
import dev.matriarchwill.fire.QueenHeat;
import dev.matriarchwill.registry.*;
import static dev.matriarchwill.core.Protocol.*;

/** Shared heat gate. A quote reads the current body. Only a confirmed expense heats it. */
final class HeatPosting extends ToolPipeline.NativeGates {
    private final QueenAssembly stack;
    private final QueenHeat takeover = new QueenHeat();
    private String takeoverOrder;
    private long lastTakeoverTick = -1;

    HeatPosting(QueenAssembly stack) {
        super(stack.world.adapter(), () -> stack.world.entity("queen"), () -> Math.nextDown(100f), stack.vision);
        this.stack = stack;
    }

    @Override public boolean capable(ToolContext ctx) {
        return stack.active() && stack.scope.equals(ctx.scopes()) && stack.world.entity("queen").isPresent()
                && stack.world.adapter().isAvailable();
    }

    @Override public boolean canReplay(ToolContext ctx, ToolResult receipt) {
        if (!capable(ctx)) return false;
        String op = ctx.request().op();
        JsonObject data = receipt.privateResult();
        if (op.equals("balance") || op.equals("schedule_wakeup")) return true;
        if (!receipt.sessionEpoch().equals(ctx.scopes().sessionEpoch())) return false;
        return switch (op) {
            case "capture_image", "read_image" -> data.has("image_id")
                    && stack.vision.canReplay(id(data,"image_id"), ctx.nowTick(), op.equals("read_image"));
            case "list_images" -> {
                boolean allowed = data.has("images");
                if (allowed) for (var row : data.getAsJsonArray("images"))
                    if (!stack.vision.canReplay(id(row.getAsJsonObject(), "image_id"), ctx.nowTick(), false)) allowed = false;
                yield allowed;
            }
            case "get_units", "observe_unit", "read_intel", "query_units" -> stack.perception.mayReplay(ctx, data);
            case "catalog" -> stack.canReplayCatalog(receipt.publicResult());
            case "query_minds" -> {
                boolean allowed = data.has("minds");
                if (allowed) for (var raw : data.getAsJsonArray("minds")) {
                    var row = raw.getAsJsonObject();
                    if (row.has("balance_b") && !stack.minds.online(id(row, "node_ref"))) allowed = false;
                }
                yield allowed;
            }
            case "support_mind" -> stack.minds.online(id(ctx.request().args(), "node_ref"))
                    && !"observe_pulse".equals(string(ctx.request().args(),"ability"));
            default -> data.size() == 0 || stack.core.tools().spec(op).orElseThrow().mutatesState();
        };
    }

    boolean fits(float delta) {
        return stack.active() && stack.world.entity("queen").filter(q ->
                QueenHeat.canAfford(stack.world.adapter(), q, delta, Math.nextDown(100f))).isPresent();
    }

    boolean post(float delta) {
        return delta == 0 || fits(delta) && stack.world.entity("queen")
                .filter(q -> stack.world.adapter().tryAddMatriarchHeat(q, delta)).isPresent();
    }

    /** Continuous native takeover has a dedicated rate and must not incur ordinary command heat. */
    boolean takeover(long tick, String order) {
        if (order == null || !stack.active()) return false;
        if (tick == lastTakeoverTick) return order.equals(takeoverOrder);
        lastTakeoverTick = tick;
        var charge = takeover.takeover(tick, stack.active(), stack.config.current());
        if (charge.energy() > stack.ledger.availableE() || !fits(charge.heat()) || !post(charge.heat())) {
            takeoverOrder = null;
            return false;
        }
        require(stack.ledger.spend(0, charge.energy()));
        if (!order.equals(takeoverOrder) && charge.energy() > 0) {
            stack.feedback.cue(dev.matriarchwill.api.FeedbackService.Cue.TAKEOVER_STARTED, "queen", tick);
            takeoverOrder = order;
        }
        return true;
    }
}
