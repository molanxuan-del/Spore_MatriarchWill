package dev.matriarchwill.fire.mixin;

import dev.matriarchwill.fire.FireSupport;
import dev.matriarchwill.fire.NativeImpact;
import dev.matriarchwill.forge.OrdnanceHooks;
import java.util.function.Predicate;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import net.minecraft.world.entity.Entity;

/** No flight loop. Replace only the position already stored by this bomb's native setTarget. */
@Pseudo
@Mixin(targets = "com.Harbinger.Spore.Sentities.Projectile.FleshBomb", remap = false)
abstract class FleshBombMixin implements FireSupport.Guidance {
    @Shadow(remap = false) private Vec3 target;

    @Inject(method = "setTarget(Lnet/minecraft/world/entity/Entity;)V", at = @At("HEAD"),
            cancellable = true, remap = false, require = 0)
    private void matriarchwill$emptyTarget(Entity entity, CallbackInfo ci) {
        if (entity == null && FireSupport.currentPoint() != null) {
            matriarchwill$point(FireSupport.currentPoint());
            ci.cancel();
        }
    }

    // The victim can move during explodeCircle. Check again at each subsequent terrain write.
    @Inject(method="m_5790_(Lnet/minecraft/world/phys/EntityHitResult;)V",remap=false,cancellable=true,require=0,
            at={@At("HEAD"), @At(value="INVOKE",remap=false,target="Lcom/Harbinger/Spore/ExtremelySusThings/Utilities;convertBlocks(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/entity/Entity;Lnet/minecraft/core/BlockPos;DLnet/minecraft/world/level/block/state/BlockState;)V")})
    private void mw$hitEntity(EntityHitResult hit,CallbackInfo ci) {
        var bomb=(Entity)(Object)this;
        if (!NativeImpact.allows(bomb,hit.getEntity().getOnPos(),5)) {
            bomb.discard();
            ci.cancel();
        }
    }
    @Inject(method="m_8060_(Lnet/minecraft/world/phys/BlockHitResult;)V",remap=false,cancellable=true,require=0,
            at={@At("HEAD"), @At(value="INVOKE",remap=false,target="Lcom/Harbinger/Spore/ExtremelySusThings/Utilities;convertBlocks(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/entity/Entity;Lnet/minecraft/core/BlockPos;DLnet/minecraft/world/level/block/state/BlockState;)V")})
    private void mw$hitBlock(BlockHitResult hit,CallbackInfo ci) {
        var bomb=(Entity)(Object)this;
        if (!NativeImpact.allows(bomb,hit.getBlockPos(),5)) {
            bomb.discard();
            ci.cancel();
        }
    }

    @ModifyArg(method={"m_8060_(Lnet/minecraft/world/phys/BlockHitResult;)V",
            "m_5790_(Lnet/minecraft/world/phys/EntityHitResult;)V"},index=6,remap=false,require=0,
            at=@At(value="INVOKE",remap=false,target="Lcom/Harbinger/Spore/ExtremelySusThings/Utilities;explodeCircle(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/entity/Entity;Lnet/minecraft/core/BlockPos;DFDLjava/util/function/Predicate;)V"))
    private Predicate<Entity> mw$track(Predicate<Entity> filter) {
        return OrdnanceHooks.track((Entity)(Object)this,filter);
    }

    @Override public boolean matriarchwill$matches(FireSupport.Point value) {
        return target != null && target.x == value.x() && target.y == value.y() && target.z == value.z();
    }

    @Override public void matriarchwill$point(FireSupport.Point value) {
        target = new Vec3(value.x(), value.y(), value.z());
    }
}
