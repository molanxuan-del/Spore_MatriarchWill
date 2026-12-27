package dev.matriarchwill.vision;

import com.google.gson.JsonObject;
import dev.matriarchwill.config.GovernanceSnapshot;
import dev.matriarchwill.core.Envelope.*;
import dev.matriarchwill.registry.*;
import java.util.List;
import static dev.matriarchwill.core.Protocol.*;
import static dev.matriarchwill.core.Protocol.PublicError.*;

public record VisionToolHandlers(VisionDesk desk, ToolSpec spec) implements QueenToolHandler {
    static List<QueenToolHandler> create(VisionDesk desk, ToolRegistry registry) {
        return List.of("capture_image", "list_images", "read_image").stream()
                .<QueenToolHandler>map(op -> new VisionToolHandlers(desk, registry.spec(op).orElseThrow())).toList();
    }

    private PublicError failedRead(ToolContext ctx,String image) {
        desk.cancelRead(image,ctx.request().requestId());
        // A heartbeat can expire between the availability probe and the prepared-frame check.
        return desk.readable(image,ctx.nowTick())==null || desk.rendererAvailable(image)
                ? NOT_AVAILABLE : RENDERER_UNAVAILABLE;
    }

    @Override public ToolQuote quote(ToolContext ctx, JsonObject args) {
        ctx.world().requireMainThread();
        var gov = ctx.governance();
        long expires = ctx.request().expiresTick();
        if (!desk.scopes.equals(ctx.scopes()) || ctx.nowTick() >= expires) return ToolQuote.denied(NOT_AVAILABLE);
        if (op().equals("list_images")) return ToolQuote.free(expires);
        if (op().equals("capture_image")) {
            if (!desk.canCapture(id(args, "unit_ref"))) return ToolQuote.denied(NOT_AVAILABLE);
            return desk.available(gov) ? ToolQuote.free(expires) : ToolQuote.denied(RENDERER_UNAVAILABLE);
        }
        String image=id(args, "image_id");
        var f = desk.readable(image, ctx.nowTick());
        if (f==null || !desk.available(gov)) {
            desk.cancelRead(image,ctx.request().requestId());
            return ToolQuote.denied(f==null ? NOT_AVAILABLE : RENDERER_UNAVAILABLE);
        }
        if (!desk.ready(f, ctx.request().requestId(), ctx.nowTick())) return ToolQuote.denied(failedRead(ctx,image));
        int points = f.read ? 0 : gov.costReadImageFirstE();
        return new ToolQuote(0, GovernanceSnapshot.toFixed(points), (float) (points * gov.heatPerEnergy()),
                Math.min(f.expires, expires), null, new JsonObject());
    }

    @Override public ToolOutcome execute(ToolContext ctx, JsonObject args, BudgetReservation ticket) {
        ToolQuote q = quote(ctx, args);
        if (!q.permitted()) return ToolOutcome.rejected(q.error());
        if (!ticket.requestId().equals(ctx.request().requestId()) || ticket.expiresTick() <= ctx.nowTick()
                || ticket.reservedE() < q.costE()) return ToolOutcome.rejected(BUDGET_LIMIT);
        var gov = ctx.governance();
        boolean capture = op().equals("capture_image");
        JsonObject result = switch (op()) {
            case "list_images" -> desk.list(args, ctx.nowTick(), gov);
            case "capture_image" -> desk.request(id(args, "unit_ref"), ctx.nowTick(), gov)
                    .map(image -> desk.receipt(image, gov)).orElse(null);
            default -> {
                var f = desk.readable(id(args, "image_id"), ctx.nowTick());
                JsonObject data = f == null ? null : desk.deliver(f, ctx);
                if (data != null && !f.read) ctx.afterRead(() -> f.read = true);
                yield data;
            }
        };
        if (result == null) {
            if (op().equals("read_image")) return ToolOutcome.rejected(failedRead(ctx,id(args,"image_id")));
            if (capture && desk.canCapture(id(args,"unit_ref")) && !desk.available(gov))
                return ToolOutcome.rejected(RENDERER_UNAVAILABLE);
            return ToolOutcome.rejected(NOT_AVAILABLE);
        }
        return new ToolOutcome(true, capture ? null : Boolean.TRUE, null, capture ? null : Boolean.TRUE,
                null, 0, q.costE(), q.heatDelta(), null, new JsonObject(), result);
    }
}
