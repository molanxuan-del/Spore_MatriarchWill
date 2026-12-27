package dev.matriarchwill.hatch.mixin;

import dev.matriarchwill.hatch.HatchHooks;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Coerce;
import org.spongepowered.asm.mixin.injection.Redirect;

@Pseudo
@Mixin(targets = "com.Harbinger.Spore.Sentities.Matriarch.CradleGrabTentacle", remap = false)
abstract class CradleTentacleMixin {
    // Spore 2.2.1b credits Cradle.addBiomass at 101 before this discard at 105.
    @Redirect(method = "moveTowardsLocation()Lnet/minecraft/world/phys/Vec3;", remap = false, require = 0,
            at = @At(value = "INVOKE", remap = false,
                    target = "Lcom/Harbinger/Spore/Sentities/BaseEntities/Infected;m_146870_()V"))
    private void mw$salvage(@Coerce Entity unit) {
        HatchHooks.salvage(unit);
    }
}
