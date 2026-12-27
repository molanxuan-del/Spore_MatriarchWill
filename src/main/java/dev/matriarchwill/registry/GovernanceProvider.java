package dev.matriarchwill.registry;

import dev.matriarchwill.config.GovernanceSnapshot;

/** Read once per transaction so a reload cannot change a quote mid-commit. */
@FunctionalInterface
public interface GovernanceProvider {
    GovernanceSnapshot current();
}
