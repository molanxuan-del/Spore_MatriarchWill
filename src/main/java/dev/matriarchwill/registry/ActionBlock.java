package dev.matriarchwill.registry;

import com.google.gson.JsonObject;
import dev.matriarchwill.core.PricingTier;
import dev.matriarchwill.core.UnitCapability;
import java.util.Set;

/** THEN block. Compile only a bounded directive. The execution gate rechecks native capabilities. */
public interface ActionBlock {
    String id();
    JsonObject paramSchema();
    Set<UnitCapability> requiredCapabilities();
    /** Override for disjunctive gates such as native block breaking OR self-explosion. */
    default boolean supports(Set<UnitCapability> available) { return available.containsAll(requiredCapabilities()); }
    Set<String> conflictTags();
    boolean griefSensitive();
    PricingTier pricingTier();
    TacticalDirective compile(RuleEvalContext ctx, JsonObject params);
}
