package dev.matriarchwill.hatch.mixin;

import dev.matriarchwill.hatch.HatchHooks;
import dev.matriarchwill.hatch.HatchHooks.Route;
import net.minecraft.world.level.Level;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;

@Pseudo
@Mixin(targets = "com.Harbinger.Spore.Sentities.Organoids.Proto", remap = false)
abstract class ProtoMixin {

    @Redirect(method = "SummonHelpers()V", remap = false, require = 0,
            at = @At(value = "INVOKE", remap = false,
                    target = "Lnet/minecraft/world/level/Level;m_7967_(Lnet/minecraft/world/entity/Entity;)Z"))
    private boolean mw$helpers0(Level level, Entity child) {
        return HatchHooks.nativeAdd(this,level,child,Route.HELPERS);
    }

    @Redirect(method = "SummonHelpers()V", remap = false, require = 0,
            at = @At(value = "INVOKE", remap = false,
                    target = "Lnet/minecraft/world/level/Level;addFreshEntity(Lnet/minecraft/world/entity/Entity;)Z"))
    private boolean mw$helpers1(Level level, Entity child) {
        return HatchHooks.nativeAdd(this,level,child,Route.HELPERS);
    }

    @Redirect(method = "SummonConstructor(Lnet/minecraft/world/level/Level;Lnet/minecraft/world/entity/Entity;Lnet/minecraft/core/BlockPos;)V", remap = false, require = 0,
            at = @At(value = "INVOKE", remap = false,
                    target = "Lnet/minecraft/world/level/Level;m_7967_(Lnet/minecraft/world/entity/Entity;)Z"))
    private boolean mw$constructor0(Level level, Entity child) {
        return HatchHooks.nativeAdd(this,level,child,Route.CONSTRUCTOR);
    }

    @Redirect(method = "SummonConstructor(Lnet/minecraft/world/level/Level;Lnet/minecraft/world/entity/Entity;Lnet/minecraft/core/BlockPos;)V", remap = false, require = 0,
            at = @At(value = "INVOKE", remap = false,
                    target = "Lnet/minecraft/world/level/Level;addFreshEntity(Lnet/minecraft/world/entity/Entity;)Z"))
    private boolean mw$constructor1(Level level, Entity child) {
        return HatchHooks.nativeAdd(this,level,child,Route.CONSTRUCTOR);
    }

    @Redirect(method = "createMatriarch(Lnet/minecraft/core/BlockPos;)V", remap = false, require = 0,
            at = @At(value = "INVOKE", remap = false,
                    target = "Lnet/minecraft/world/level/Level;m_7967_(Lnet/minecraft/world/entity/Entity;)Z"))
    private boolean mw$queen0(Level level, Entity child) {
        return HatchHooks.nativeAdd(this,level,child,Route.QUEEN);
    }

    @Redirect(method = "createMatriarch(Lnet/minecraft/core/BlockPos;)V", remap = false, require = 0,
            at = @At(value = "INVOKE", remap = false,
                    target = "Lnet/minecraft/world/level/Level;addFreshEntity(Lnet/minecraft/world/entity/Entity;)Z"))
    private boolean mw$queen1(Level level, Entity child) {
        return HatchHooks.nativeAdd(this,level,child,Route.QUEEN);
    }

    @Redirect(method = "harvestBiomassByDespawning(Lcom/Harbinger/Spore/Sentities/BaseEntities/Infected;)Z", remap = false, require = 0,
            at = @At(value = "INVOKE", remap = false,
                    target = "Lcom/Harbinger/Spore/Sentities/BaseEntities/Infected;m_146870_()V"))
    private void mw$salvage(@Coerce Entity unit) {
        HatchHooks.salvage(this,unit);
    }
}
