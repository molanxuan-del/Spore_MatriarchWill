package dev.matriarchwill.registry;

import dev.matriarchwill.config.GovernanceSnapshot;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;

/** Fourth registry. The binding layer atomically publishes a fully validated revision. */
public final class GovernanceRegistry implements GovernanceProvider {
    private final AtomicReference<GovernanceSnapshot> snapshot =
            new AtomicReference<>(GovernanceSnapshot.defaults());

    public void register(GovernanceSnapshot revision) {
        snapshot.set(Objects.requireNonNull(revision));
    }

    @Override public GovernanceSnapshot current() { return snapshot.get(); }
}
