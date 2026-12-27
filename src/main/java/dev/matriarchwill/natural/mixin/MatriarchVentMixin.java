package dev.matriarchwill.natural.mixin;

import dev.matriarchwill.spore.SporeCoolingController;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Pseudo
@Mixin(targets = "com.Harbinger.Spore.Sentities.Matriarch.Matriarch", remap = false)
abstract class MatriarchVentMixin implements SporeCoolingController.Vent {
    @Unique private boolean matriarchwill$forced;

    @Override public void matriarchwill$forceOpening(boolean force) { matriarchwill$forced = force; }

    @Inject(method = "getHeatOpening()Z", at = @At("HEAD"), cancellable = true, remap = false, require = 0)
    private void matriarchwill$opening(CallbackInfoReturnable<Boolean> cir) {
        if (matriarchwill$forced) cir.setReturnValue(true);
    }
}
