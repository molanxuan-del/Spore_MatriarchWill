package dev.matriarchwill.registry;

import com.google.gson.JsonObject;
import dev.matriarchwill.core.SensoryChannel;
import java.util.Set;

/** IF block. Supply a fresh parameter schema and immutable requirements. Evaluation is pure. */
public interface ConditionBlock {
    String id();
    JsonObject paramSchema();
    Set<SensoryChannel> requiredChannels();
    boolean evaluate(RuleEvalContext ctx, JsonObject params);
}
