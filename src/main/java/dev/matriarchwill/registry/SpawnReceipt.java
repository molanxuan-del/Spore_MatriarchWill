package dev.matriarchwill.registry;

import dev.matriarchwill.core.Protocol;
import dev.matriarchwill.core.Protocol.PublicError;
import java.util.List;
import static dev.matriarchwill.core.Protocol.*;

/**
 * Actual native addition result for this attempt. Unknown requires reconciliation. A carrier
 * success is not final delivery. Only verified reconstructor additions belong in wombRefs.
 */
public record SpawnReceipt(String orderId, int line, int attempt, Boolean added, String entityRef,
                           boolean builtShell, List<String> wombRefs, PublicError error) {
    public SpawnReceipt {
        id(orderId);
        require(line >= 0 && attempt >= 0 && (added != null || error == PublicError.PENDING_REVIEW));
        if (entityRef != null) id(entityRef);
        wombRefs = List.copyOf(wombRefs);
        wombRefs.forEach(Protocol::id);
        require(wombRefs.stream().distinct().count() == wombRefs.size());
        require(builtShell || wombRefs.isEmpty());
    }
}
