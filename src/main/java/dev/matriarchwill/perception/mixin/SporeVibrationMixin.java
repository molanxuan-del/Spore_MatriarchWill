package dev.matriarchwill.perception.mixin;

import dev.matriarchwill.perception.OwnDamageCapture;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.gameevent.GameEvent;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Pseudo
@Mixin(targets = "com.Harbinger.Spore.Sentities.SporeVibrationUser", remap = false)
abstract class SporeVibrationMixin {
    @Shadow(remap = false) @Final private LivingEntity charger;

    @Inject(method = {
            "m_280271_(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/gameevent/GameEvent;Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/entity/Entity;F)V",
            "onReceiveVibration(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/gameevent/GameEvent;Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/entity/Entity;F)V"},
            at = @At("HEAD"), remap = false, require = 0)
    private void mw$arrived(ServerLevel level, BlockPos pos, GameEvent event, Entity source, Entity projectile,
                            float distance, CallbackInfo ci) {
        if (charger != null && charger.level() == level) OwnDamageCapture.vibration(charger, distance);
    }
}
