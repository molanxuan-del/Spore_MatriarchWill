package dev.matriarchwill.registry;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import static dev.matriarchwill.core.Protocol.*;

/** Thread-safe, ordered block directory. Implementations must keep their ids stable. */
public final class BehaviorBlockRegistry {
    private final Map<String, ConditionBlock> conditions = new LinkedHashMap<>();
    private final Map<String, ActionBlock> actions = new LinkedHashMap<>();

    public synchronized void register(ConditionBlock block) {
        require(conditions.putIfAbsent(id(block.id()), block) == null);
    }

    public synchronized void register(ActionBlock block) {
        require(actions.putIfAbsent(id(block.id()), block) == null);
    }

    public synchronized Optional<ConditionBlock> findCondition(String id) {
        return Optional.ofNullable(conditions.get(id));
    }

    public synchronized Optional<ActionBlock> findAction(String id) {
        return Optional.ofNullable(actions.get(id));
    }

    public synchronized List<ConditionBlock> listConditions() { return List.copyOf(conditions.values()); }
    public synchronized List<ActionBlock> listActions() { return List.copyOf(actions.values()); }
}
