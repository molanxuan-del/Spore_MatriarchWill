package dev.matriarchwill.natural.mixin;

import dev.matriarchwill.spore.SporeCoreAdapter;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Pseudo
@Mixin(targets = {
        "com.Harbinger.Spore.Sentities.EvolvedInfected.Knight",
        "com.Harbinger.Spore.Sentities.Fungoid.Worker$WorkerSplitGoal",
        "com.Harbinger.Spore.Sentities.Fungoid.Worker$WorkerMergeGoal",
        "net.minecraft.server.level.ServerLevel", "net.minecraft.world.entity.Entity"
}, remap = false)
abstract class EvolvingMigrationMixin {
    @Redirect(method = "HyperEvolve(Lnet/minecraft/world/entity/LivingEntity;)V",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/Level;m_7967_(Lnet/minecraft/world/entity/Entity;)Z"),
            remap = false, require = 0)
    private boolean matriarchwill$knight(Level level, Entity child) {
        boolean added = level.addFreshEntity(child);
        if (added) SporeCoreAdapter.successor(this, child);
        return added;
    }

    @Redirect(method = "spawnChild(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/phys/Vec3;"
            + "FLcom/Harbinger/Spore/Sentities/Fungoid/Worker;)Lcom/Harbinger/Spore/Sentities/Fungoid/Worker;",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/server/level/ServerLevel;m_7967_(Lnet/minecraft/world/entity/Entity;)Z"),
            remap = false, require = 0)
    private boolean matriarchwill$split(ServerLevel level, Entity child) {
        boolean added = level.addFreshEntity(child);
        if (added) SporeCoreAdapter.successor(this, child);
        return added;
    }

    @Inject(method = "performMerge()V", at = @At(value = "INVOKE",
            target = "Lcom/Harbinger/Spore/Sentities/Fungoid/Worker;m_146870_()V"), remap = false, require = 0)
    private void matriarchwill$merge(CallbackInfo ci) { SporeCoreAdapter.successor(this, null); }

    // 0.8.5 prohibits injection into the EvolvingInfected interface. Observe the two
    // consecutive calls made by Evolve only. A failed addition clears the pending pair.
    @Inject(method = {"m_7967_(Lnet/minecraft/world/entity/Entity;)Z", "addFreshEntity(Lnet/minecraft/world/entity/Entity;)Z"},
            at = @At("RETURN"), remap = false, require = 0)
    private void matriarchwill$evolveAdded(Entity child, CallbackInfoReturnable<Boolean> cir) {
        SporeCoreAdapter.evolveAdded(child, cir.getReturnValueZ());
    }

    @Inject(method = {"m_146870_()V", "discard()V"}, at = @At("HEAD"), remap = false, require = 0)
    private void matriarchwill$evolveDiscard(CallbackInfo ci) { SporeCoreAdapter.evolveDiscard(this); }
}
