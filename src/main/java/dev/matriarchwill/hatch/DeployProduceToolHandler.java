package dev.matriarchwill.hatch;

import com.google.gson.JsonObject;
import dev.matriarchwill.core.Envelope.*;
import dev.matriarchwill.registry.*;

public record DeployProduceToolHandler(ToolSpec spec, ProductionManager manager) implements QueenToolHandler {
    @Override public ToolQuote quote(ToolContext c, JsonObject args) { return manager.price(c,args,null); }
    @Override public ToolOutcome execute(ToolContext c, JsonObject args, BudgetReservation ticket) {
        return manager.submit(c,args,ticket,null);
    }
}
