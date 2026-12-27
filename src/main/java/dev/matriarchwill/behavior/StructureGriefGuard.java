package dev.matriarchwill.behavior;

import dev.matriarchwill.api.*;
import dev.matriarchwill.api.WorldBridgePort.BlockPos;
import dev.matriarchwill.core.GriefMode;
import dev.matriarchwill.registry.*;

/** Only inspects the supplied impact volume for vetoes. Never returns a block, coordinate or match. */
public final class StructureGriefGuard {
    public enum Evidence { NONE, OBSTRUCTION, VISIBLE, AUTHORIZED_POINT }
    public interface Surface {
        Evidence evidence(Object level, BlockPos pos, Object actor);
        boolean sensitive(Object level, BlockPos pos);
    }

    private final WorldBridgePort world;
    private final AdapterRegistry adapters;
    private final Surface surface;
    private final GovernanceProvider governance;

    public StructureGriefGuard(WorldBridgePort world, AdapterRegistry adapters, Surface surface, GovernanceProvider governance) {
        this.world = world;
        this.adapters = adapters;
        this.surface = surface;
        this.governance = governance;
    }

    public boolean permits(Object level, BlockPos pos, Object actor, float radius, boolean priority) {
        return permits(level, pos, actor, radius, priority, false, governance.current().structureGriefMode());
    }

    public boolean permits(Object level, BlockPos pos, Object actor, float radius, boolean priority,
                           boolean explicitPoint, GriefMode mode) {
        world.requireMainThread();
        if (level == null || actor == null || pos == null || mode == null || !Float.isFinite(radius)
                || radius < 0 || radius > 32) return false;
        try {
            if (!world.mobGriefing(level) || !world.isLoaded(level, pos)
                    || adapters.isProtectedBlock(level, pos, actor)) return false;
            Evidence proof = explicitPoint ? Evidence.AUTHORIZED_POINT : surface.evidence(level, pos, actor);
            if (!explicitPoint && proof != Evidence.VISIBLE && proof != Evidence.OBSTRUCTION) return false;
            if (priority && (mode != GriefMode.HARDCORE || proof != Evidence.VISIBLE)) return false;
            int r = (int)Math.ceil(radius);
            for (int x = -r; x <= r; x++) for (int y = -r; y <= r; y++) for (int z = -r; z <= r; z++) {
                BlockPos at = new BlockPos(Math.addExact(pos.x(), x), Math.addExact(pos.y(), y), Math.addExact(pos.z(), z));
                if (!at.equals(pos) && (!world.isLoaded(level, at) || adapters.isProtectedBlock(level, at, actor))) return false;
                if (mode == GriefMode.SAFE_BASE && surface.sensitive(level, at)) return false;
            }
            return true;
        } catch (RuntimeException | LinkageError unknown) { return false; }
    }
}
