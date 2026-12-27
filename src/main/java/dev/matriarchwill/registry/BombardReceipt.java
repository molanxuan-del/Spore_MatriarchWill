package dev.matriarchwill.registry;

import dev.matriarchwill.core.Protocol.PublicError;
import static dev.matriarchwill.core.Protocol.*;

/** Bill at most once per order, shooter and round. A true launch does not prove a hit. */
public record BombardReceipt(String orderId, String shooterRef, int round, Boolean fired,
                             boolean armedNuke, PublicError error) {
    public BombardReceipt {
        id(orderId);
        id(shooterRef);
        require(round >= 1 && round <= 20 && (fired != null || error == PublicError.PENDING_REVIEW));
    }
}
