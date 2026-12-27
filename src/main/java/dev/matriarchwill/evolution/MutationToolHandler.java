package dev.matriarchwill.evolution;

import com.google.gson.JsonObject;
import dev.matriarchwill.registry.*;
import dev.matriarchwill.tactics.MilitaryToolHandlers;

public final class MutationToolHandler extends MilitaryToolHandlers {
    private final EvolutionLab lab;
    public MutationToolHandler(ToolRegistry tools, EvolutionLab lab) {
        super(tools, "tune_mutation");
        this.lab = lab;
    }
    @Override protected Plan plan(ToolContext c, JsonObject a) {
        return "withdraw".equals(dev.matriarchwill.core.Protocol.string(a,"action")) ? lab.withdrawal(a) : lab.plan(c,a);
    }
}
