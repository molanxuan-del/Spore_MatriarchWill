package dev.matriarchwill.spore;

import com.google.gson.JsonObject;
import dev.matriarchwill.core.Envelope.BudgetReservation;
import dev.matriarchwill.core.Envelope.ToolOutcome;
import dev.matriarchwill.core.Envelope.ToolQuote;
import dev.matriarchwill.core.ToolGroup;
import dev.matriarchwill.registry.QueenToolHandler;
import dev.matriarchwill.registry.ToolContext;
import dev.matriarchwill.registry.ToolRegistry;
import dev.matriarchwill.registry.ToolSpec;

import java.util.Locale;
import java.util.Set;
import static dev.matriarchwill.core.Protocol.*;

public final class VentHeatToolHandler implements QueenToolHandler {
    public static final String OP = "vent_heat";
    private final ToolSpec spec;
    private final SporeCoolingController controller;

    public VentHeatToolHandler(ToolRegistry registry, SporeCoolingController controller) {
        spec = registry.spec(OP).orElseThrow();
        require(spec.group() == ToolGroup.OVERVIEW && spec.requiresQueen() && spec.defaultCostB() == 0 && spec.defaultCostE() == 0);
        this.controller = controller;
    }
    @Override public ToolSpec spec() { return spec; }

    private static String action(JsonObject args) {
        only(args, "action", "reason");
        if (args.has("reason")) {
            String reason = string(args, "reason");
            require(!reason.isEmpty() && reason.codePointCount(0, reason.length()) <= 256);
        }
        String value = string(args, "action");
        require(Set.of("open", "close", "status").contains(value));
        return value;
    }

    @Override public ToolQuote quote(ToolContext ctx, JsonObject args) {
        action(args);
        return ToolQuote.free(ctx.request().expiresTick());
    }

    @Override public ToolOutcome execute(ToolContext ctx, JsonObject args, BudgetReservation reservation) {
        ctx.world().requireMainThread();
        String action = action(args);
        var result = controller.action(action, ctx.nowTick(), SporeCoolingController.Settings.from(ctx.governance())).orElse(null);
        if (result == null) return ToolOutcome.rejected(PublicError.CAPABILITY_UNAVAILABLE);
        return new ToolOutcome(true, true, action.equals("status") ? null : Boolean.TRUE, null, null,
                0, 0, 0, null, new JsonObject(), status(result));
    }

    public static JsonObject status(SporeCoolingController.Status result) {
        var out = new JsonObject();
        out.addProperty("vent_state", result.state().name().toLowerCase(Locale.ROOT));
        out.addProperty("heat", result.sample().heat());
        out.addProperty("heat_opening", result.sample().heatOpening());
        if (result.closeReadyTick() != null) out.addProperty("close_ready_tick", encodeTick(result.closeReadyTick()));
        out.addProperty("surviving_tendril_groups", result.sample().groups());
        var breakdown = new JsonObject();
        breakdown.addProperty("native_per_sec", result.cooling().nativeRate());
        breakdown.addProperty("mind_bonus_per_sec", result.cooling().minds());
        breakdown.addProperty("chest_open_bonus_per_sec", result.cooling().chest());
        breakdown.addProperty("total_per_sec", result.cooling().total());
        out.add("cooling_breakdown", breakdown);
        return out;
    }
}
