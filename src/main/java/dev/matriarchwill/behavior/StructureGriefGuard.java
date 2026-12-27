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
    public enum ObstructionSource { PATH_SEGMENT, MOVEMENT_CONTACT, AUTHORIZED_TARGET_RAY }
    public record Obstruction(ObstructionSource source,BlockPos at) {
        public Evidence evidence(BlockPos requested,boolean visible) {
            if (source==null || at==null || !at.equals(requested)) return visible ? Evidence.VISIBLE : Evidence.NONE;
            return visible ? Evidence.VISIBLE_OBSTRUCTION : Evidence.OBSTRUCTION;
        }
    }
    public enum ActionOrigin { ORDINARY, SPECIFIC_BLOCKS }
    /** Carry the original target through offsets, terrain conversion and final affected-block filtering. */
    public record Impact(ActionOrigin origin,BlockPos target,boolean obstructing) {
        public static final Impact ORDINARY=new Impact(ActionOrigin.ORDINARY,null,false);
        public Impact {
            if (origin==null || origin==ActionOrigin.SPECIFIC_BLOCKS && target==null) throw new IllegalArgumentException();
        }
        public static Impact specific(BlockPos target,boolean obstructing) {
            return new Impact(ActionOrigin.SPECIFIC_BLOCKS,target,obstructing);
        }
    }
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
            boolean blocked=proof==Evidence.OBSTRUCTION || proof==Evidence.VISIBLE_OBSTRUCTION;
            if (!explicitPoint && specific==null && !priority && !blocked) return false;
            if (specific!=null) {
                if (!visible) return false;
                var block=surface.observedBlock(level,pos);
                if (block==null || !block.matches(specific)) return false;
            }
            if (priority && (mode!=GriefMode.HARDCORE || !visible || !surface.isPriorityContainerOrBed(level,pos)))
                return false;
            return permitsImpact(level,pos,actor,radius,mode,
                    specific==null ? Impact.ORDINARY : Impact.specific(pos,blocked));
        } catch (RuntimeException | LinkageError unknown) { return false; }
    }

    /** Called only after the launch/charge identity and authority have been verified. */
    public boolean permitsImpact(Object level,BlockPos center,Object actor,float radius,GriefMode mode,Impact impact) {
        return volume(level,center,actor,radius,mode,impact,false);
    }
    public boolean permitsMineSite(Object level,BlockPos site,Object actor,int radius,GriefMode mode) {
        return volume(level,site,actor,radius,mode,Impact.ORDINARY,true);
    }
    private boolean volume(Object level,BlockPos center,Object actor,float radius,GriefMode mode,Impact impact,
                           boolean includeSupport) {
        world.requireMainThread();
        if (level==null || actor==null || center==null || mode==null || impact==null
                || !Float.isFinite(radius) || radius<0 || radius>32) return false;
        try {
            if (!world.mobGriefing(level)) return false;
            int r=(int)Math.ceil(radius);
            // A shifted blast must not bypass a policy change at the original selected target.
            if (impact.origin==ActionOrigin.SPECIFIC_BLOCKS && !impact.target.equals(center)
                    && !permitsCell(level,impact.target,actor,mode,impact)) return false;
            // Union of the feet and support cubes. No duplicate claim queries at their overlap.
            int bottom=includeSupport ? -r-1 : -r;
            for (int x=-r;x<=r;x++) for (int y=bottom;y<=r;y++) for (int z=-r;z<=r;z++) {
                var at=new BlockPos(Math.addExact(center.x(),x),Math.addExact(center.y(),y),Math.addExact(center.z(),z));
                if (!permitsCell(level,at,actor,mode,impact)) return false;
            }
            return true;
        } catch (RuntimeException | LinkageError unknown) { return false; }
    }
    private boolean permitsCell(Object level,BlockPos at,Object actor,GriefMode mode,Impact impact) {
        if (!world.isLoaded(level,at) || adapters.isProtectedBlock(level,at,actor)) return false;
        if (mode==GriefMode.HARDCORE || mode==GriefMode.STANDARD && impact.origin==ActionOrigin.ORDINARY) return true;
        if (!surface.isSafeBaseProtected(level,at)) return true;
        return mode==GriefMode.STANDARD && impact.obstructing && at.equals(impact.target)
                && surface.evidence(level,at,actor)==Evidence.VISIBLE_OBSTRUCTION;
    }
}
