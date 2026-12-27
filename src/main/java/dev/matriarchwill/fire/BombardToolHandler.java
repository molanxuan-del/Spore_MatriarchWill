package dev.matriarchwill.fire;

import com.google.gson.JsonObject;
import dev.matriarchwill.registry.*;
import dev.matriarchwill.tactics.MilitaryToolHandlers;

public final class BombardToolHandler extends MilitaryToolHandlers {
    private final BombardmentManager manager;
    public BombardToolHandler(ToolRegistry tools, BombardmentManager manager) {
        super(tools, "bombard_point");
        this.manager = manager;
    }
    @Override protected Plan plan(ToolContext c, JsonObject a) { return manager.plan(c, a); }
}
