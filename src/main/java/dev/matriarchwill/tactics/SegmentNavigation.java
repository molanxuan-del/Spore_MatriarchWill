package dev.matriarchwill.tactics;

import dev.matriarchwill.tactics.FormationPlanner.Point;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.ai.control.FlyingMoveControl;
import net.minecraft.world.entity.ai.navigation.FlyingPathNavigation;
import net.minecraft.world.level.pathfinder.Path;

/** Called only after a path permit and an ownership check. One permit buys at most one native A* call. */
public final class SegmentNavigation {
    private SegmentNavigation() {}

    public static boolean flying(Mob mob) {
        return mob.getNavigation() instanceof FlyingPathNavigation || mob.isNoGravity()
                || mob.getMoveControl() instanceof FlyingMoveControl;
    }
    public static Path propose(Mob mob,Point destination) {
        return propose(mob,destination,new WaypointPlanner.FlightSteps());
    }
    public static Path propose(Mob mob,Point destination,WaypointPlanner.FlightSteps steps) {
        var nav=mob.getNavigation();
        var level=mob.level();
        var here=new Point(mob.getX(),mob.getY(),mob.getZ());
        boolean flight=flying(mob);
        double range=mob.getAttributeValue(Attributes.FOLLOW_RANGE);
        if (!flight) steps.reset();
        var step=flight ? steps.candidate(here,destination,range) : WaypointPlanner.step(here,destination,range);
        if (!WaypointPlanner.advances(here,step,destination)) return null;
        var block=BlockPos.containing(step.x(),step.y(),step.z());
        if (level.isOutsideBuildHeight(block) || !level.getWorldBorder().isWithinBounds(block)
                || !level.getChunkSource().hasChunk(block.getX()>>4,block.getZ()>>4)) return null;
        if (!flight) {
            var column=block;
            var y=WaypointPlanner.ground(block.getY(),height -> {
                var feet=new BlockPos(column.getX(),height,column.getZ());
                var floor=feet.below();
                if (level.isOutsideBuildHeight(floor) || level.isOutsideBuildHeight(feet.above())
                        || !level.getBlockState(floor).isFaceSturdy(level,floor,Direction.UP)) return false;
                var box=mob.getBoundingBox().move(feet.getX()+.5-here.x(),height-here.y(),feet.getZ()+.5-here.z());
                return level.noCollision(mob,box);
            });
            if (y.isEmpty()) return null;
            block=new BlockPos(block.getX(),y.getAsInt(),block.getZ());
        }
        var proposed=nav.createPath(block,flight ? 0 : 1);
        if (proposed==null || proposed.isDone() || proposed.getEndNode()==null) return null;
        var last=proposed.getEndNode();
        if (mob.blockPosition().equals(last.asBlockPos())) return null;
        var end=proposed.getEntityPosAtNode(mob,proposed.getNodeCount()-1);
        return WaypointPlanner.advances(here,new Point(end.x,end.y,end.z),destination) ? proposed : null;
    }
}
