package dev.matriarchwill.registry;

import com.google.gson.JsonObject;
import dev.matriarchwill.core.Protocol;
import java.util.List;
import static dev.matriarchwill.core.Protocol.require;

/** Lower priorities run first. All conditions must hold. Execute actions in declared order. */
public record PriorityRule(int priority, List<Block> conditions, List<Block> actions) {
    public PriorityRule {
        require(priority >= 0 && !conditions.isEmpty() && !actions.isEmpty());
        require(conditions.size() <= 32 && actions.size() <= 32);
        conditions = List.copyOf(conditions);
        actions = List.copyOf(actions);
    }

    /** A registry id and data validated against that block's paramSchema, never a script. */
    public record Block(String id, JsonObject params) {
        public Block {
            Protocol.id(id);
            params = params.deepCopy();
        }

        @Override public JsonObject params() { return params.deepCopy(); }
    }
}
