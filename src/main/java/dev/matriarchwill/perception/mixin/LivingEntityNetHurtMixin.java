package dev.matriarchwill.perception.mixin;

import dev.matriarchwill.perception.OwnDamageCapture;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(value = LivingEntity.class, remap = false)
abstract class LivingEntityNetHurtMixin {
    @Inject(method = {"m_6469_(Lnet/minecraft/world/damagesource/DamageSource;F)Z",
            "hurt(Lnet/minecraft/world/damagesource/DamageSource;F)Z"},
            at = @At("HEAD"), remap = false, require = 0)
    private void mw$outerStart(DamageSource source, float amount, CallbackInfoReturnable<Boolean> ci) {
        if (OwnDamageCapture.active()) OwnDamageCapture.HURTS.beginOuter(this, source);
    }

    @Inject(method = {"m_6469_(Lnet/minecraft/world/damagesource/DamageSource;F)Z",
            "hurt(Lnet/minecraft/world/damagesource/DamageSource;F)Z"},
            at = @At("RETURN"), remap = false, require = 0)
    private void mw$outerEnd(DamageSource source, float amount, CallbackInfoReturnable<Boolean> ci) {
        if (OwnDamageCapture.HURTS.active())
            OwnDamageCapture.HURTS.endOuter(this, source, ((LivingEntity) (Object) this).getHealth());
    }

    @Inject(method = {"m_6475_(Lnet/minecraft/world/damagesource/DamageSource;F)V",
            "actuallyHurt(Lnet/minecraft/world/damagesource/DamageSource;F)V"},
            at = @At("HEAD"), remap = false, require = 0)
    private void mw$hurtStart(DamageSource source, float amount, CallbackInfo ci) {
        if (OwnDamageCapture.active()) OwnDamageCapture.HURTS.begin(this, source);
    }

    @Inject(method = {"m_6475_(Lnet/minecraft/world/damagesource/DamageSource;F)V",
            "actuallyHurt(Lnet/minecraft/world/damagesource/DamageSource;F)V"},
            at = @At("RETURN"), remap = false, require = 0)
    private void mw$hurtEnd(DamageSource source, float amount, CallbackInfo ci) {
        OwnDamageCapture.HURTS.end(this, source);
    }

    @Inject(method = {"m_21153_(F)V", "setHealth(F)V"}, at = @At("HEAD"), remap = false, require = 0)
    private void mw$writeStart(float amount, CallbackInfo ci) {
        if (!OwnDamageCapture.HURTS.active()) return;
        LivingEntity entity = (LivingEntity) (Object) this;
        OwnDamageCapture.HURTS.beforeWrite(this, entity.getHealth(), entity.getMaxHealth());
    }

    @Inject(method = {"m_21153_(F)V", "setHealth(F)V"}, at = @At("RETURN"), remap = false, require = 0)
    private void mw$writeEnd(float amount, CallbackInfo ci) {
        if (OwnDamageCapture.HURTS.active()) {
            OwnDamageCapture.HURTS.afterWrite(this, ((LivingEntity) (Object) this).getHealth());
        }
    }
}
