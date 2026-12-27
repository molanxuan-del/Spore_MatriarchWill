package dev.matriarchwill.fire.mixin;

import dev.matriarchwill.forge.OrdnanceHooks;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Explosion;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/** Forge calls onBlockExploded after the affected-block list and before the block is actually removed. */
@Mixin(value=Explosion.class,remap=false)
abstract class ExplosionWriteMixin {
    @Redirect(method={"m_46075_(Z)V","finalizeExplosion(Z)V"},require=0,remap=false,
            at=@At(value="INVOKE",remap=false,target="Lnet/minecraft/world/level/block/state/BlockState;onBlockExploded(Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/Explosion;)V"))
    private void mw$exploded(BlockState state,Level level,BlockPos at,Explosion event) {
        OrdnanceHooks.exploded(state,level,at,event);
    }
}
