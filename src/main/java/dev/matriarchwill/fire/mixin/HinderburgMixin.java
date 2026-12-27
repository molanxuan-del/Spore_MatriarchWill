package dev.matriarchwill.fire.mixin;

import dev.matriarchwill.fire.FireSupport;
import dev.matriarchwill.forge.OrdnanceHooks;
import dev.matriarchwill.registry.BombardConfig;
import org.spongepowered.asm.mixin.Shadow;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.monster.RangedAttackMob;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

@Pseudo
@Mixin(targets = "com.Harbinger.Spore.Sentities.Calamities.Hinderburg", remap = false)
abstract class HinderburgMixin implements FireSupport.ArmedWeapon {
    @Shadow(remap = false) public abstract boolean isArmed();
    @Shadow(remap = false) public abstract void SummonNuke();

    @Override public Boolean matriarchwill$release(FireSupport.Point point, BombardConfig cfg, boolean releasePhase) {
        LivingEntity actor = (LivingEntity)(Object)this;
        if (!releasePhase || !cfg.armedNukePermitted() || !isArmed() || actor.level().isClientSide
                || !actor.isAlive() || point.y() >= actor.getY()
                || Math.hypot(actor.getX() - point.x(),actor.getZ() - point.z()) > 0.5) return false;
        return FireSupport.invoke(this,point,this::SummonNuke);
    }

    @Redirect(method = "SummonNuke()V",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/Level;m_7967_(Lnet/minecraft/world/entity/Entity;)Z"),
            remap = false, require = 0, allow = 1)
    private boolean matriarchwill$nuke(Level level, Entity bomb) {
        var shot = FireSupport.begin(this,null,0);
        return FireSupport.after(shot,OrdnanceHooks.add(shot,level,bomb));
    }

    @Override public Boolean matriarchwill$fire(FireSupport.Point point, float nativePower) {
        LivingEntity actor = (LivingEntity)(Object)this;
        if (!(actor instanceof net.minecraft.world.entity.Mob mob)
                || !dev.matriarchwill.behavior.MatriarchTacticalGoal.rangedAllowed(mob)
                || isArmed() || actor.level().isClientSide || !actor.isAlive() || !(actor instanceof RangedAttackMob weapon)) return false;
        return FireSupport.invoke(this, point, () -> weapon.performRangedAttack(null, nativePower));
    }


    @Redirect(method = "m_6504_(Lnet/minecraft/world/entity/LivingEntity;F)V",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/LivingEntity;m_20185_()D"),
            remap = false, require = 0)
    private double matriarchwill$X(LivingEntity target) {
        return target == null ? FireSupport.emptyPoint(this).x() : target.getX();
    }

    @Redirect(method = "m_6504_(Lnet/minecraft/world/entity/LivingEntity;F)V",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/LivingEntity;m_20186_()D"),
            remap = false, require = 0)
    private double matriarchwill$Y(LivingEntity target) {
        return target == null ? FireSupport.emptyPoint(this).y() : target.getY();
    }

    @Redirect(method = "m_6504_(Lnet/minecraft/world/entity/LivingEntity;F)V",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/LivingEntity;m_20189_()D"),
            remap = false, require = 0)
    private double matriarchwill$Z(LivingEntity target) {
        return target == null ? FireSupport.emptyPoint(this).z() : target.getZ();
    }

    @Redirect(method = "m_6504_(Lnet/minecraft/world/entity/LivingEntity;F)V",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/LivingEntity;m_20192_()F"),
            remap = false, require = 0)
    private float matriarchwill$height(LivingEntity target) {
        return target == null ? 1.5f : target.getEyeHeight();
    }

    @Redirect(method = "m_6504_(Lnet/minecraft/world/entity/LivingEntity;F)V",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/Level;m_7967_(Lnet/minecraft/world/entity/Entity;)Z"),
            remap = false, require = 0, allow = 1)
    private boolean matriarchwill$tumor(Level level, Entity projectile, LivingEntity target, float nativePower) {
        var shot = FireSupport.begin(this, target, 0);
        return FireSupport.after(shot, OrdnanceHooks.add(shot,level,projectile));
    }
}
