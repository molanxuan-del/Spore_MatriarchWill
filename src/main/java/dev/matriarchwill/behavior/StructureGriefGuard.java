package dev.matriarchwill.behavior;

import com.google.gson.JsonObject;
import java.util.Set;
import java.util.function.Predicate;
import dev.matriarchwill.api.*;
import dev.matriarchwill.api.WorldBridgePort.BlockPos;
import dev.matriarchwill.core.GriefMode;
import dev.matriarchwill.registry.*;

/** Only inspects the supplied impact volume for vetoes. Never returns a block, coordinate or match. */
public final class StructureGriefGuard {
    public enum Evidence { NONE, OBSTRUCTION, VISIBLE, VISIBLE_OBSTRUCTION, AUTHORIZED_POINT }
    private static final Set<String> IMMUTABLE=Set.of("minecraft:bedrock","minecraft:barrier",
            "minecraft:command_block","minecraft:chain_command_block","minecraft:repeating_command_block",
            "minecraft:end_portal_frame");

    /** Read only after the eye ray proved this exact first surface. Tags use the current server registry. */
    public record ObservedBlock(String id,float destroySpeed,Predicate<String> tagged) {
        public boolean matches(JsonObject params) {
            if (id==null || !Float.isFinite(destroySpeed) || destroySpeed<0 || IMMUTABLE.contains(id)
                    || !DefaultBehaviorBlocks.specific(params)) return false;
            DefaultBehaviorBlocks.validateTarget(params);
            for (var entry:params.getAsJsonArray("target_blocks")) {
                String selector=entry.getAsString();
                if (selector.startsWith("#") ? tagged.test(selector.substring(1)) : selector.equals(id)) return true;
            }
            return false;
        }
    }
    public static double sightRange(boolean artillery,double followRange) {
        return !Double.isFinite(followRange) || followRange<=0 ? 0 : Math.min(artillery ? 24 : 12,followRange);
    }
    /** Hit identity comes from the first eye-ray intersection, never from a block search. */
    public static boolean exposed(BlockPos requested,BlockPos first,double distance,double reach,double facing) {
        return requested!=null && requested.equals(first) && distance>0 && distance<=reach
                && Double.isFinite(reach) && facing>=.5 && facing<=1.000001;
    }
    public interface Surface {
        Evidence evidence(Object level, BlockPos pos, Object actor);
        boolean sensitive(Object level, BlockPos pos);
        default ObservedBlock observedBlock(Object level,BlockPos pos) { return null; }
        default boolean isSafeBaseProtected(Object level,BlockPos pos) { return sensitive(level,pos); }
        default boolean isPriorityContainerOrBed(Object level,BlockPos pos) { return false; }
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
        return permits(level,pos,actor,radius,priority,explicitPoint,mode,null);
    }
    public boolean permitsAction(Object level,BlockPos pos,Object actor,float radius,JsonObject params,GriefMode mode) {
        return permits(level,pos,actor,radius,DefaultBehaviorBlocks.priority(params),false,mode,
                DefaultBehaviorBlocks.specific(params) ? params : null);
    }
    private boolean permits(Object level,BlockPos pos,Object actor,float radius,boolean priority,
                            boolean explicitPoint,GriefMode mode,JsonObject specific) {
        world.requireMainThread();
        if (level == null || actor == null || pos == null || mode == null || !Float.isFinite(radius)
                || radius < 0 || radius > 32) return false;
        try {
            if (!world.mobGriefing(level) || !world.isLoaded(level,pos)) return false;
            Evidence proof=explicitPoint ? Evidence.AUTHORIZED_POINT : surface.evidence(level,pos,actor);
            boolean visible=proof==Evidence.VISIBLE || proof==Evidence.VISIBLE_OBSTRUCTION;
            if (!explicitPoint && !visible && proof!=Evidence.OBSTRUCTION) return false;
            if (specific!=null) {
                if (!visible) return false;
                var block=surface.observedBlock(level,pos);
                if (block==null || !block.matches(specific)) return false;
                if (mode==GriefMode.STANDARD && proof!=Evidence.VISIBLE_OBSTRUCTION
                        && surface.isSafeBaseProtected(level,pos)) return false;
            }
            if (adapters.isProtectedBlock(level,pos,actor)) return false;
            if (priority && (mode!=GriefMode.HARDCORE || !visible || !surface.isPriorityContainerOrBed(level,pos)))
                return false;
            int r = (int)Math.ceil(radius);
            for (int x = -r; x <= r; x++) for (int y = -r; y <= r; y++) for (int z = -r; z <= r; z++) {
                BlockPos at = new BlockPos(Math.addExact(pos.x(), x), Math.addExact(pos.y(), y), Math.addExact(pos.z(), z));
                if (!at.equals(pos) && (!world.isLoaded(level, at) || adapters.isProtectedBlock(level, at, actor))) return false;
                if (mode == GriefMode.SAFE_BASE && surface.isSafeBaseProtected(level, at)) return false;
            }
            return true;
        } catch (RuntimeException | LinkageError unknown) { return false; }
    }
}
