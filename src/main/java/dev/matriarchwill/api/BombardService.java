package dev.matriarchwill.api;

import dev.matriarchwill.registry.BombardReceipt;
import dev.matriarchwill.registry.QueenToolHandler;
import java.util.List;

/** Order cancellation stops future attempts, never a launch that has already happened. */
public interface BombardService {
    /** Return handler implementations for bombard_point. */
    List<QueenToolHandler> handlers();

    void recordShot(BombardReceipt receipt, long nowTick);
    void cancel(String orderId, long nowTick);
    /** Only confirmed releases count. Unknown launches remain under review. */
    int roundsFired(String orderId);
}
