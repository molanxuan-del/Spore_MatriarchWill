package dev.matriarchwill.fire.mixin;

import dev.matriarchwill.forge.OrdnanceHooks;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleOptions;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/** The damage predicate carries the exact FleshBomb, even for nested explosions by the same shooter. */
@Pseudo
@Mixin(targets="com.Harbinger.Spore.ExtremelySusThings.Utilities",remap=false)
abstract class CircleWriteMixin {
    @Redirect(method="explodeCircle(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/entity/Entity;Lnet/minecraft/core/BlockPos;DFLnet/minecraft/core/particles/ParticleOptions;ZDLjava/util/function/Predicate;)V",
            at=@At(value="INVOKE",remap=false,target="Lnet/minecraft/server/level/ServerLevel;m_7471_(Lnet/minecraft/core/BlockPos;Z)Z"),
            require=0,remap=false)
    private static boolean mw$destroy(ServerLevel level,BlockPos pos,boolean drops,ServerLevel origin,Entity actor,
                                      BlockPos center,double radius,float damage,ParticleOptions particles,
                                      boolean dropBlocks,double strength,Predicate<Entity> filter) {
        return OrdnanceHooks.destroy(level,pos,drops,filter);
    }
}
