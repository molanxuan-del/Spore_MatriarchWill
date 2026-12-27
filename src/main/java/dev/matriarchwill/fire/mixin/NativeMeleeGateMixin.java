package dev.matriarchwill.fire.mixin;

import dev.matriarchwill.behavior.MatriarchTacticalGoal;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.Entity;
import dev.matriarchwill.forge.OrdnanceHooks;
import dev.matriarchwill.fire.NativeImpact;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

// Spore 2.2.1b declarations only. Keep the native goal, cooldown and the other attack channel intact.
@Pseudo
@Mixin(targets = {
        "com.Harbinger.Spore.Sentities.BaseEntities.Calamity",
        "com.Harbinger.Spore.Sentities.BaseEntities.Infected",
        "com.Harbinger.Spore.Sentities.BaseEntities.UtilityEntity",
        "com.Harbinger.Spore.Sentities.BasicInfected.Bairn",
        "com.Harbinger.Spore.Sentities.BasicInfected.InfectedDiseasedVillager",
        "com.Harbinger.Spore.Sentities.BasicInfected.InfectedHusk",
        "com.Harbinger.Spore.Sentities.BasicInfected.InfectedPlayer",
        "com.Harbinger.Spore.Sentities.Calamities.Gazenbrecher",
        "com.Harbinger.Spore.Sentities.Calamities.Grakensenker",
        "com.Harbinger.Spore.Sentities.Calamities.Hohlfresser",
        "com.Harbinger.Spore.Sentities.Calamities.Howitzer",
        "com.Harbinger.Spore.Sentities.Calamities.Leviathan",
        "com.Harbinger.Spore.Sentities.Calamities.Sieger",
        "com.Harbinger.Spore.Sentities.Calamities.Stahlmorder",
        "com.Harbinger.Spore.Sentities.Calamities.Verfalldrachen",
        "com.Harbinger.Spore.Sentities.EvolvedInfected.Bloater",
        "com.Harbinger.Spore.Sentities.EvolvedInfected.Charger",
        "com.Harbinger.Spore.Sentities.EvolvedInfected.Chemist",
        "com.Harbinger.Spore.Sentities.EvolvedInfected.Conductor",
        "com.Harbinger.Spore.Sentities.EvolvedInfected.Gorgon",
        "com.Harbinger.Spore.Sentities.EvolvedInfected.Griefer",
        "com.Harbinger.Spore.Sentities.EvolvedInfected.Inebriator",
        "com.Harbinger.Spore.Sentities.EvolvedInfected.Jagdhund",
        "com.Harbinger.Spore.Sentities.EvolvedInfected.Mephetic",
        "com.Harbinger.Spore.Sentities.EvolvedInfected.Naiad",
        "com.Harbinger.Spore.Sentities.EvolvedInfected.Nuclealave",
        "com.Harbinger.Spore.Sentities.EvolvedInfected.Scamper",
        "com.Harbinger.Spore.Sentities.EvolvedInfected.Scavenger",
        "com.Harbinger.Spore.Sentities.EvolvedInfected.Slasher",
        "com.Harbinger.Spore.Sentities.EvolvedInfected.Thorn",
        "com.Harbinger.Spore.Sentities.EvolvedInfected.Volatile",
        "com.Harbinger.Spore.Sentities.Experiments.Lacerator",
        "com.Harbinger.Spore.Sentities.Experiments.Plagued",
        "com.Harbinger.Spore.Sentities.Fungoid.Worker",
        "com.Harbinger.Spore.Sentities.Hyper.Berserker",
        "com.Harbinger.Spore.Sentities.Hyper.Grober",
        "com.Harbinger.Spore.Sentities.Hyper.Hevoker",
        "com.Harbinger.Spore.Sentities.Hyper.Hollenhund",
        "com.Harbinger.Spore.Sentities.Hyper.Hvindicator",
        "com.Harbinger.Spore.Sentities.Hyper.Ogre",
        "com.Harbinger.Spore.Sentities.Hyper.Ptero",
        "com.Harbinger.Spore.Sentities.Hyper.Uber",
        "com.Harbinger.Spore.Sentities.Hyper.Wendigo",
        "com.Harbinger.Spore.Sentities.Utility.GastGeber",
        "com.Harbinger.Spore.Sentities.Utility.InfestedConstruct",
        "com.Harbinger.Spore.Sentities.Utility.Reaper",
        "com.Harbinger.Spore.Sentities.Utility.Specter",
        "com.Harbinger.Spore.Sentities.Utility.Vanguard"
}, remap = false)
abstract class NativeMeleeGateMixin {
    @Inject(method = "m_7327_(Lnet/minecraft/world/entity/Entity;)Z", at = @At("HEAD"), cancellable = true, remap = false, require = 0)
    private void matriarchwill$gateMelee(CallbackInfoReturnable<Boolean> ci) {
        if ((Object)this instanceof Mob actor && !actor.level().isClientSide
                && !MatriarchTacticalGoal.meleeAllowed(actor)) ci.setReturnValue(false);
    }

    @Inject(method="explodeGriefer()V",at=@At("HEAD"),remap=false,require=0,cancellable=true)
    private void mw$beforeRelease(CallbackInfo ci) {
        if (!OrdnanceHooks.beforeRelease((Entity)(Object)this)) ci.cancel();
    }

    @Inject(method="explodeGriefer()V",remap=false,require=0,cancellable=true,
            at=@At(value="INVOKE",remap=false,target="Lcom/Harbinger/Spore/ExtremelySusThings/Utilities;convertBlocks(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/entity/Entity;Lnet/minecraft/core/BlockPos;DLnet/minecraft/world/level/block/state/BlockState;)V"))
    private void mw$verifyConversion(CallbackInfo ci) {
        var source=(Entity)(Object)this;
        if (!NativeImpact.allows(source,source.getOnPos(),7) || !OrdnanceHooks.canConvert(this,7)) {
            ((Entity)(Object)this).discard();
            ci.cancel();
        }
    }
}
