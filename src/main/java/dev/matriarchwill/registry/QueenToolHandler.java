package dev.matriarchwill.registry;

import com.google.gson.JsonObject;
import dev.matriarchwill.core.Envelope.BudgetReservation;
import dev.matriarchwill.core.Envelope.ToolOutcome;
import dev.matriarchwill.core.Envelope.ToolQuote;
import dev.matriarchwill.core.ToolGroup;

/** One server-side implementation per bridge op. Registration metadata is stable for its lifetime. */
public interface QueenToolHandler {
    default String op() { return spec().op(); }
    default ToolGroup group() { return spec().group(); }
    ToolSpec spec();

    /** Pure inquiry. Never probe a native ability that changes heat or cooldown. */
    ToolQuote quote(ToolContext ctx, JsonObject args);

    /** Main thread only, after capability, price, reservation, heat and revision gates. */
    ToolOutcome execute(ToolContext ctx, JsonObject args, BudgetReservation reservation);
}
