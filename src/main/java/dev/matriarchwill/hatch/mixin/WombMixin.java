package dev.matriarchwill.hatch.mixin;

import dev.matriarchwill.hatch.HatchHooks;
import dev.matriarchwill.hatch.HatchHooks.Route;
import net.minecraft.world.level.Level;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;

@Pseudo
@Mixin(targets = "com.Harbinger.Spore.Sentities.Organoids.Womb", remap = false)
abstract class WombMixin {

    @Redirect(method = "summon(Lnet/minecraft/world/entity/Entity;Z)V", remap = false, require = 0,
            at = @At(value = "INVOKE", remap = false,
                    target = "Lnet/minecraft/world/level/Level;m_7967_(Lnet/minecraft/world/entity/Entity;)Z"))
    private boolean mw$product0(Level level, Entity child) {
        return HatchHooks.product(this,level,child);
    }

    @Redirect(method = "summon(Lnet/minecraft/world/entity/Entity;Z)V", remap = false, require = 0,
            at = @At(value = "INVOKE", remap = false,
                    target = "Lnet/minecraft/world/level/Level;addFreshEntity(Lnet/minecraft/world/entity/Entity;)Z"))
    private boolean mw$product1(Level level, Entity child) {
        return HatchHooks.product(this,level,child);
    }
}
