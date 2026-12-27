package dev.matriarchwill.fire.mixin;

import dev.matriarchwill.behavior.MatriarchTacticalGoal;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.Explosion;
import org.spongepowered.asm.mixin.injection.Redirect;
import dev.matriarchwill.forge.OrdnanceHooks;
import dev.matriarchwill.fire.NativeImpact;
import dev.matriarchwill.hatch.HatchHooks;
import dev.matriarchwill.spore.SporeCoreAdapter;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// Spore 2.2.1b declarations only. Keep the native goal, cooldown and the other attack channel intact.
@Pseudo
@Mixin(targets = {
        "com.Harbinger.Spore.Sentities.BasicInfected.InfectedPillager",
        "com.Harbinger.Spore.Sentities.BasicInfected.InfectedPlayer",
        "com.Harbinger.Spore.Sentities.BasicInfected.InfectedWitch",
        "com.Harbinger.Spore.Sentities.Calamities.Gazenbrecher",
        "com.Harbinger.Spore.Sentities.Calamities.Grakensenker",
        "com.Harbinger.Spore.Sentities.Calamities.Hinderburg",
        "com.Harbinger.Spore.Sentities.Calamities.Hohlfresser",
        "com.Harbinger.Spore.Sentities.Calamities.Howitzer",
        "com.Harbinger.Spore.Sentities.Calamities.Leviathan",
        "com.Harbinger.Spore.Sentities.Calamities.Sieger",
        "com.Harbinger.Spore.Sentities.Calamities.Verfalldrachen",
        "com.Harbinger.Spore.Sentities.EvolvedInfected.Brute",
        "com.Harbinger.Spore.Sentities.EvolvedInfected.Busser",
        "com.Harbinger.Spore.Sentities.EvolvedInfected.Mephetic",
        "com.Harbinger.Spore.Sentities.EvolvedInfected.Nuclealave",
        "com.Harbinger.Spore.Sentities.EvolvedInfected.Protector",
        "com.Harbinger.Spore.Sentities.EvolvedInfected.Spitter",
        "com.Harbinger.Spore.Sentities.Experiments.Biobloob",
        "com.Harbinger.Spore.Sentities.Fungoid.Worker",
        "com.Harbinger.Spore.Sentities.Hyper.Hollenhund",
        "com.Harbinger.Spore.Sentities.Hyper.Hvindicator",
        "com.Harbinger.Spore.Sentities.Hyper.Ogre",
        "com.Harbinger.Spore.Sentities.Hyper.Ptero",
        "com.Harbinger.Spore.Sentities.Utility.InfestedConstruct",
        "com.Harbinger.Spore.Sentities.Utility.Reaper",
        "com.Harbinger.Spore.Sentities.Utility.Vanguard",
        "com.Harbinger.Spore.Sentities.Utility.TumoroidNuke",
        "com.Harbinger.Spore.Sentities.Matriarch.Others.Sinker"
}, remap = false)
abstract class NativeRangedGateMixin {
    @Inject(method = "m_6504_(Lnet/minecraft/world/entity/LivingEntity;F)V", at = @At("HEAD"), cancellable = true, remap = false, require = 0)
    private void matriarchwill$gateRanged(CallbackInfo ci) {
        if ((Object)this instanceof Mob actor && !actor.level().isClientSide
                && !MatriarchTacticalGoal.rangedAllowed(actor)) ci.cancel();
    }

    // TumoroidNuke supplies the airship to Level.explode. Retain this exact projectile for the synchronous event pair.
    @Redirect(method="explodeNuke(Lnet/minecraft/core/BlockPos;ZI)V",remap=false,require=0,
            at=@At(value="INVOKE",remap=false,target="Lnet/minecraft/world/level/Level;m_254849_(Lnet/minecraft/world/entity/Entity;DDDFLnet/minecraft/world/level/Level$ExplosionInteraction;)Lnet/minecraft/world/level/Explosion;"))
    private Explosion mw$explosion(Level level,Entity source,double x,double y,double z,float radius,
                                  Level.ExplosionInteraction mode) {
        return OrdnanceHooks.explode(this,level,source,x,y,z,radius,mode);
    }

    // Sinker uses explodeCircle + convertBlocks directly, bypassing Forge's ExplosionEvent.
    @Inject(method="blowUp(Lnet/minecraft/server/level/ServerLevel;)V",remap=false,require=0,cancellable=true,
            at=@At(value="HEAD",remap=false))
    private void mw$checkMine(CallbackInfo ci) {
        if (!SporeCoreAdapter.mineReady((Entity)(Object)this) || !HatchHooks.mayDetonate(this)) ci.cancel();
    }
    @Inject(method="blowUp(Lnet/minecraft/server/level/ServerLevel;)V",remap=false,require=0,cancellable=true,
            at=@At(value="INVOKE",remap=false,target="Lcom/Harbinger/Spore/ExtremelySusThings/Utilities;convertBlocks(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/entity/Entity;Lnet/minecraft/core/BlockPos;DLnet/minecraft/world/level/block/state/BlockState;)V"))
    private void mw$checkConversion(CallbackInfo ci) {
        if (!SporeCoreAdapter.mineReady((Entity)(Object)this) || !HatchHooks.mayDetonate(this)) {
            ((Entity)(Object)this).discard();
            ci.cancel();
        }
    }

    @Inject(method="explodeNuke(Lnet/minecraft/core/BlockPos;ZI)V",remap=false,require=0,cancellable=true,
            at=@At(value="INVOKE",remap=false,target="Lcom/Harbinger/Spore/ExtremelySusThings/Utilities;convertBlocks(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/entity/Entity;Lnet/minecraft/core/BlockPos;DLnet/minecraft/world/level/block/state/BlockState;)V"))
    private void mw$verifyConversion(CallbackInfo ci) {
        var source=(Entity)(Object)this;
        if (!NativeImpact.allows(source,source.getOnPos(),14) || !OrdnanceHooks.canConvert(this,14)) {
            ((Entity)(Object)this).discard();
            ci.cancel();
        }
    }
}
