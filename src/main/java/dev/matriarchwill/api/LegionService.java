package dev.matriarchwill.api;

import dev.matriarchwill.registry.QueenToolHandler;
import java.util.List;

/** Frozen membership and command authority. Never acquire later entrants during traversal. */
public interface LegionService {
    /** Return handler implementations for manage_direct, manage_force, order_force, order_status. */
    List<QueenToolHandler> handlers();

    boolean isDirect(String unitRef);
    boolean isElite(String unitRef);
    /** Return an immutable snapshot, including members that are temporarily unreachable. */
    List<String> frozenMembers(String orderId);
    void migrateMember(String sourceRef, String successorRef, long nowTick);
    void tickEnd(long nowTick, int maxPathOps);
}
