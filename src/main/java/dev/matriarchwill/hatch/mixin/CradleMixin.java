package dev.matriarchwill.hatch.mixin;

import dev.matriarchwill.hatch.HatchHooks;
import dev.matriarchwill.hatch.HatchHooks.Route;
import net.minecraft.world.level.Level;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import dev.matriarchwill.natural.ProtoIncome;
import dev.matriarchwill.api.EconomyService.IncomeSource;

@Pseudo
@Mixin(targets = "com.Harbinger.Spore.Sentities.Matriarch.Others.Cradle", remap = false)
abstract class CradleMixin {

    @Redirect(method = "summonBlob()V", remap = false, require = 0,
            at = @At(value = "INVOKE", remap = false,
                    target = "Lnet/minecraft/world/level/Level;m_7967_(Lnet/minecraft/world/entity/Entity;)Z"))
    private boolean mw$blob0(Level level, Entity child) {
        return HatchHooks.nativeAdd(this,level,child,Route.BLOB);
    }

    @Redirect(method = "summonBlob()V", remap = false, require = 0,
            at = @At(value = "INVOKE", remap = false,
                    target = "Lnet/minecraft/world/level/Level;addFreshEntity(Lnet/minecraft/world/entity/Entity;)Z"))
    private boolean mw$blob1(Level level, Entity child) {
        return HatchHooks.nativeAdd(this,level,child,Route.BLOB);
    }

    // Ordinal 0 updates ARM. Only ordinal 1 is the native passive biomass increment.
    @Inject(method = {"m_8119_()V","tick()V"}, remap = false, require = 0, at = {
            @At(value = "INVOKE", ordinal = 1, remap = false, shift = At.Shift.BEFORE, target = "Lnet/minecraft/network/syncher/SynchedEntityData;m_135381_(Lnet/minecraft/network/syncher/EntityDataAccessor;Ljava/lang/Object;)V"),
            @At(value = "INVOKE", ordinal = 1, remap = false, shift = At.Shift.BEFORE, target = "Lnet/minecraft/network/syncher/SynchedEntityData;set(Lnet/minecraft/network/syncher/EntityDataAccessor;Ljava/lang/Object;)V")})
    private void mw$beforeGain(CallbackInfo ci) {
        ProtoIncome.observe(this,IncomeSource.CRADLE,false);
    }

    // Ordinal 0 updates ARM. Only ordinal 1 is the native passive biomass increment.
    @Inject(method = {"m_8119_()V","tick()V"}, remap = false, require = 0, at = {
            @At(value = "INVOKE", ordinal = 1, remap = false, shift = At.Shift.AFTER, target = "Lnet/minecraft/network/syncher/SynchedEntityData;m_135381_(Lnet/minecraft/network/syncher/EntityDataAccessor;Ljava/lang/Object;)V"),
            @At(value = "INVOKE", ordinal = 1, remap = false, shift = At.Shift.AFTER, target = "Lnet/minecraft/network/syncher/SynchedEntityData;set(Lnet/minecraft/network/syncher/EntityDataAccessor;Ljava/lang/Object;)V")})
    private void mw$afterGain(CallbackInfo ci) {
        ProtoIncome.observe(this,IncomeSource.CRADLE,true);
    }
}
