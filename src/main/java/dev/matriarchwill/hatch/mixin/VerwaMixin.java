package dev.matriarchwill.hatch.mixin;

import dev.matriarchwill.hatch.HatchHooks;
import dev.matriarchwill.hatch.HatchHooks.Route;
import net.minecraft.world.level.Level;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;

@Pseudo
@Mixin(targets = {"com.Harbinger.Spore.Sentities.Organoids.Verwa",
        "com.Harbinger.Spore.Sentities.Fungoid.FungoidBlob"}, remap = false)
abstract class VerwaMixin {

    @Redirect(method = "SummonStoredEntity()V", remap = false, require = 0,
            at = @At(value = "INVOKE", remap = false,
                    target = "Lnet/minecraft/world/level/Level;m_7967_(Lnet/minecraft/world/entity/Entity;)Z"))
    private boolean mw$product0(Level level, Entity child) {
        return HatchHooks.product(this,level,child);
    }

    @Redirect(method = "SummonStoredEntity()V", remap = false, require = 0,
            at = @At(value = "INVOKE", remap = false,
                    target = "Lnet/minecraft/world/level/Level;addFreshEntity(Lnet/minecraft/world/entity/Entity;)Z"))
    private boolean mw$product1(Level level, Entity child) {
        return HatchHooks.product(this,level,child);
    }
    // The natural cradle offspring uses a distinct native call and never a paid carrier key.
    @Redirect(method="summonEntity(Ljava/lang/String;)V",remap=false,require=0,
            at=@At(value="INVOKE",remap=false,target="Lnet/minecraft/world/level/Level;m_7967_(Lnet/minecraft/world/entity/Entity;)Z"))
    private boolean mw$worker0(Level level,Entity child) { return HatchHooks.naturalChild(this,level,child); }

    @Redirect(method="summonEntity(Ljava/lang/String;)V",remap=false,require=0,
            at=@At(value="INVOKE",remap=false,target="Lnet/minecraft/world/level/Level;addFreshEntity(Lnet/minecraft/world/entity/Entity;)Z"))
    private boolean mw$worker1(Level level,Entity child) { return HatchHooks.naturalChild(this,level,child); }
}
