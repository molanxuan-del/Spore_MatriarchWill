package dev.matriarchwill.fire.mixin;

import dev.matriarchwill.fire.FireSupport;
import dev.matriarchwill.forge.OrdnanceHooks;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.projectile.Projectile;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.monster.RangedAttackMob;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import java.util.List;
import java.util.function.Predicate;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Coerce;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.LocalCapture;

@Pseudo
@Mixin(targets = "com.Harbinger.Spore.Sentities.Calamities.Howitzer", remap = false)
abstract class HowitzerMixin implements FireSupport.Weapon {
    @Override public Boolean matriarchwill$fire(FireSupport.Point point, float nativePower) {
        LivingEntity actor = (LivingEntity)(Object)this;
        if (!(actor instanceof net.minecraft.world.entity.Mob mob)
                || !dev.matriarchwill.behavior.MatriarchTacticalGoal.rangedAllowed(mob)
                || actor.level().isClientSide || !actor.isAlive() || !(actor instanceof RangedAttackMob weapon)) return false;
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

    // No entity data at an empty coordinate. In particular, do not scan nearby hidden mobs
    // or consume the native anti-armour nuclear reserve on a fabricated target.
    @Redirect(method = "compareEntity(Lnet/minecraft/world/entity/LivingEntity;I)Lcom/Harbinger/Spore/Sentities/Projectile/FleshBomb$BombType;",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/Level;m_6249_(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/phys/AABB;Ljava/util/function/Predicate;)Ljava/util/List;"),
            remap = false, require = 0)
    private List<Entity> matriarchwill$nearby(Level level, Entity target, AABB box, Predicate<? super Entity> filter) {
        return target == null ? List.of() : level.getEntities(target,box,filter);
    }

    @Redirect(method = "compareEntity(Lnet/minecraft/world/entity/LivingEntity;I)Lcom/Harbinger/Spore/Sentities/Projectile/FleshBomb$BombType;",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/LivingEntity;m_20191_()Lnet/minecraft/world/phys/AABB;"),
            remap = false, require = 0)
    private AABB matriarchwill$box(LivingEntity target) {
        return target == null ? new AABB(0,0,0,0,0,0) : target.getBoundingBox();
    }

    @Redirect(method = "compareEntity(Lnet/minecraft/world/entity/LivingEntity;I)Lcom/Harbinger/Spore/Sentities/Projectile/FleshBomb$BombType;",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/LivingEntity;m_21230_()I"),
            remap = false, require = 0)
    private int matriarchwill$armor(LivingEntity target) {
        return target == null ? 0 : target.getArmorValue();
    }

    @Redirect(method = "compareEntity(Lnet/minecraft/world/entity/LivingEntity;I)Lcom/Harbinger/Spore/Sentities/Projectile/FleshBomb$BombType;",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/LivingEntity;m_21233_()F"),
            remap = false, require = 0)
    private float matriarchwill$health(LivingEntity target) {
        return target == null ? 0 : target.getMaxHealth();
    }

    @Redirect(method = "compareEntity(Lnet/minecraft/world/entity/LivingEntity;I)Lcom/Harbinger/Spore/Sentities/Projectile/FleshBomb$BombType;",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/LivingEntity;m_20078_()Ljava/lang/String;"),
            remap = false, require = 0)
    private String matriarchwill$kind(LivingEntity target) {
        return target == null ? "" : target.getEncodeId();
    }

    // Slot 9 feeds the native positive-height term only.
    @ModifyVariable(method = "m_6504_(Lnet/minecraft/world/entity/LivingEntity;F)V",
            at = @At("STORE"), index = 9, remap = false, require = 0)
    private double matriarchwill$height(double original, LivingEntity target, float nativeValue) {
        FireSupport.Shot shot = FireSupport.begin(this, target, original);
        return shot == null ? original : shot.dy(((Entity)(Object)this).getY());
    }

    @Inject(method = "m_6504_(Lnet/minecraft/world/entity/LivingEntity;F)V",
            at = @At(value = "INVOKE", shift = At.Shift.AFTER,
                    target = "Lcom/Harbinger/Spore/Sentities/Projectile/FleshBomb;m_6027_(DDD)V"),
            locals = LocalCapture.CAPTURE_FAILSOFT, remap = false, require = 0)
    private void matriarchwill$capture(LivingEntity target, float nativeValue, CallbackInfo ci,
            float damage, @Coerce Object bomb) {
        var shot = FireSupport.begin(this, target, 0);
        if (shot != null) FireSupport.capture(shot, bomb);
    }

    // Avoid Mixin's generated Args class. Forward the original receiver exactly once, even on refusal.
    @Redirect(method = "m_6504_(Lnet/minecraft/world/entity/LivingEntity;F)V",
            at = @At(value = "INVOKE",
                    target = "Lcom/Harbinger/Spore/Sentities/Projectile/FleshBomb;m_6686_(DDDFF)V"),
            remap = false, require = 0, allow = 1)
    private void matriarchwill$vector(@Coerce Projectile bomb, double x, double y, double z,
            float speed, float spread, LivingEntity target, float nativeValue) {
        var shot = FireSupport.begin(this, target, 0);
        if (shot != null) {
            FireSupport.Point next = FireSupport.redirectPoint(shot, this, target,
                    bomb, new FireSupport.Point(x, y, z), speed, spread);
            if (next != null) {
                x = next.x();
                y = next.y();
                z = next.z();
            }
        }
        bomb.shoot(x, y, z, speed, spread);
    }

    @Redirect(method = "m_6504_(Lnet/minecraft/world/entity/LivingEntity;F)V",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/Level;m_7967_(Lnet/minecraft/world/entity/Entity;)Z"),
            remap = false, require = 0, allow = 1)
    private boolean matriarchwill$joined(Level level, Entity bomb, LivingEntity target, float nativeValue) {
        var shot = FireSupport.begin(this, target, 0);
        return FireSupport.after(shot, FireSupport.permitLaunch(shot, bomb, true) && OrdnanceHooks.add(shot,level,bomb));
    }
}
