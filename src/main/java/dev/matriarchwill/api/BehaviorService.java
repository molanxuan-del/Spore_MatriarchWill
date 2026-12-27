package dev.matriarchwill.api;

import dev.matriarchwill.api.WorldBridgePort.BlockPos;
import dev.matriarchwill.registry.BehaviorBlockRegistry;
import dev.matriarchwill.registry.PriorityRule;
import dev.matriarchwill.registry.QueenToolHandler;
import dev.matriarchwill.registry.RuleEvalContext;
import dev.matriarchwill.registry.TacticalDirective;
import java.util.List;

/** Server-side rule evaluation. No scripts or per-entity access to unobserved state. */
public interface BehaviorService {
    /** Return handler implementations for edit_behavior. */
    List<QueenToolHandler> handlers();

    void registerBlocks(BehaviorBlockRegistry blocks);
    List<TacticalDirective> evaluate(RuleEvalContext ctx, List<PriorityRule> rules);
    boolean templateAvailable(String templateId, int version);
    /** Validate gamerule, claim, evidence and configured protection before actual impact. */
    boolean permitsGrief(Object level, BlockPos pos, Object actor, float radius, boolean prioritizeContainers);
}
