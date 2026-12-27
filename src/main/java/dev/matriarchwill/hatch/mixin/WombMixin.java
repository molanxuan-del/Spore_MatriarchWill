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
    // 2.2.1b stores TERRAIN.getList() in local 3 before its empty check and random choice.
    @ModifyVariable(method = "summon(Lnet/minecraft/world/entity/Entity;Z)V", remap = false, require = 0,
            at = @At(value = "STORE", remap = false), index = 3)
    private java.util.List<String> mw$directedPool(java.util.List<String> choices) {
        return HatchHooks.wombPool(this,choices);
    }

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

    @Redirect(method = "AssimilateNearbyInfected()V", remap = false, require = 0,
            at = @At(value = "INVOKE", remap = false,
                    target = "Lcom/Harbinger/Spore/Sentities/BaseEntities/Infected;m_146870_()V"))
    private void mw$salvage(@Coerce Entity unit) {
        HatchHooks.salvage(this,unit);
    }
}
