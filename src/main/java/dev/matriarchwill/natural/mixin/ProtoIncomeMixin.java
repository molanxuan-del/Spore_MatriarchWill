package dev.matriarchwill.natural.mixin;

import dev.matriarchwill.natural.ProtoIncome;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Pseudo
@Mixin(targets = "com.Harbinger.Spore.Sentities.Organoids.Proto", remap = false)
abstract class ProtoIncomeMixin {
    @Inject(method = {"m_8119_()V","tick()V"}, remap = false, require = 0,
            at = @At(value = "INVOKE", remap = false,
                    target = "Lcom/Harbinger/Spore/Sentities/Organoids/Proto;addBiomass(I)V"))
    private void mw$before(CallbackInfo ci) { ProtoIncome.observe(this,false); }

    @Inject(method = {"m_8119_()V","tick()V"}, remap = false, require = 0,
            at = @At(value = "INVOKE", remap = false, shift = At.Shift.AFTER,
                    target = "Lcom/Harbinger/Spore/Sentities/Organoids/Proto;addBiomass(I)V"))
    private void mw$after(CallbackInfo ci) { ProtoIncome.observe(this,true); }
}
