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
    private final java.util.Set<String> started = new java.util.HashSet<>();
    private final java.util.Set<String> activeOrders=new java.util.HashSet<>();
    private long lastTakeoverTick = -1;

    HeatPosting(QueenAssembly stack) {
        super(stack.world.primary(), () -> stack.world.entity("queen"), () -> Math.nextDown(100f), stack.vision);
        this.stack = stack;
    }

    @Override public boolean capable(ToolContext ctx) {
        return stack.active() && stack.scope.equals(ctx.scopes()) && stack.world.entity("queen").isPresent()
                && stack.world.primary().isAvailable();
    }
    @Override public boolean undoImageCharge(ToolContext ctx,long energy,float heat) {
        if (!ctx.request().op().equals("read_image") || !ctx.scopes().equals(stack.scope) || stack.world.stack!=stack)
            return false;
        boolean restored=energy==0 || stack.ledger.refundEnergy(energy);
        return (heat==0 || stack.world.undoReadHeat(heat)) && restored;
    }

    @Override public boolean canReplay(ToolContext ctx, ToolResult receipt) {
        if (!capable(ctx)) return false;
        String op = ctx.request().op();
        JsonObject data = receipt.privateResult();
        if (op.equals("balance") || op.equals("schedule_wakeup")) return true;
        if (!receipt.sessionEpoch().equals(ctx.scopes().sessionEpoch())) return false;
        if (!stack.perception.permitsSpeciesReplay(receipt.publicResult())
                || !stack.perception.permitsSpeciesReplay(data)) return false;
        return switch (op) {
            case "capture_image", "read_image" -> {
                if (!data.has("image_id")) yield false;
                String image = id(data,"image_id");
                boolean read = op.equals("read_image");
                if (!stack.vision.replayAuthorized(image, ctx.nowTick(), read)) yield false;
                boolean replay=stack.vision.canReplay(image,ctx.nowTick(),read,ctx.request().requestId());
                if (!replay && stack.vision.replayAuthorized(image,ctx.nowTick(),read) && !stack.vision.rendererAvailable(image))
                    throw new ProtocolException(PublicError.RENDERER_UNAVAILABLE);
                yield replay;
            }
            case "list_images" -> {
                boolean allowed = data.has("images");
                if (allowed) for (var row : data.getAsJsonArray("images"))
                    if (!stack.vision.canReplay(id(row.getAsJsonObject(), "image_id"), ctx.nowTick(), false)) allowed = false;
                yield allowed;
            }
            case "get_units", "observe_unit", "read_intel", "query_units", "tune_mutation" -> stack.perception.mayReplay(ctx, data);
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
                    && (!"observe_pulse".equals(string(ctx.request().args(),"ability")) || stack.perception.mayReplay(ctx,data));
            default -> data.size() == 0 || stack.core.tools().spec(op).orElseThrow().mutatesState();
        };
    }

    boolean fits(float delta) {
        return stack.active() && stack.world.entity("queen").filter(q ->
                QueenHeat.canAfford(stack.world.primary(), q, delta, Math.nextDown(100f))).isPresent();
    }

    boolean post(float delta) {
        return delta == 0 || fits(delta) && stack.world.entity("queen")
                .filter(q -> stack.world.primary().tryAddMatriarchHeat(q, delta)).isPresent();
    }

    /** Continuous native takeover has a dedicated rate and must not incur ordinary command heat. */
    boolean takeoverFits(String order,long tick,QueenHeat.Charge cost) {
        return order!=null && stack.active() && (tick>lastTakeoverTick || tick==lastTakeoverTick && !activeOrders.contains(order)) && cost.energy()<=stack.ledger.availableE()
                && fits(cost.heat());
    }
    boolean takeover(String order,long tick,QueenHeat.Charge cost) {
        if (!takeoverFits(order,tick,cost) || !post(cost.heat())) return false;
        require(stack.ledger.spend(0,cost.energy()));
        if (tick!=lastTakeoverTick) activeOrders.clear();
        lastTakeoverTick=tick;
        activeOrders.add(order);
        if (cost.energy()>0 && started.add(order))
            stack.feedback.cue(dev.matriarchwill.api.FeedbackService.Cue.TAKEOVER_STARTED,"queen",tick);
        return true;
    }
}
