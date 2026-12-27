package dev.matriarchwill.api;

import dev.matriarchwill.registry.QueenToolHandler;
import java.util.List;
import java.util.Optional;

/** Apply the authorized weighting to an actual natural draw. Never grant native powers. */
public interface EvolutionService {
    /** Return handler implementations for tune_mutation. */
    List<QueenToolHandler> handlers();

    /** Empty preserves the unmodified draw. The result must be a member of the supplied candidates. */
    Optional<String> chooseMutation(String sourceRef, String nodeRef, List<String> candidates, long nowTick);
    /** An evolution, split or merge can have at most one verified inheritor per original. */
    void recordSuccessor(String sourceRef, String successorRef, long nowTick);
}
