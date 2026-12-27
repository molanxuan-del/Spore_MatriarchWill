package dev.matriarchwill.fire.mixin;

import dev.matriarchwill.fire.FireSupport;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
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

    @Override public boolean matriarchwill$matches(FireSupport.Point value) {
        return target != null && target.x == value.x() && target.y == value.y() && target.z == value.z();
    }

    @Override public void matriarchwill$point(FireSupport.Point value) {
        target = new Vec3(value.x(), value.y(), value.z());
    }
}
