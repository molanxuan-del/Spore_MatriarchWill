package dev.matriarchwill.hatch.mixin;

import dev.matriarchwill.hatch.HatchHooks;
import dev.matriarchwill.hatch.HatchHooks.Route;
import net.minecraft.world.level.Level;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.state.BlockState;

@Pseudo
@Mixin(targets = "com.Harbinger.Spore.Sentities.Matriarch.Matriarch", remap = false)
abstract class MatriarchMixin {
    @Unique private BlockPos mw$site;
    @Unique private boolean mw$shellPaid;
    @Unique private boolean mw$building;

    @Inject(method = "summonWombs(Lnet/minecraft/server/level/ServerLevel;)V", at = @At("HEAD"),
            cancellable = true, remap = false, require = 0)
    private void mw$startBuild(CallbackInfo ci) {
        mw$building = false;
        if (!HatchHooks.can(this,Route.WOMB,null)) { ci.cancel(); return; }
        mw$building = true;
        mw$shellPaid = false;
    }

    @Inject(method = "summonWombs(Lnet/minecraft/server/level/ServerLevel;)V", at = @At("RETURN"),
            remap = false, require = 0)
    private void mw$endBuild(CallbackInfo ci) { mw$building = false; }

    @Inject(method = "summonWomb(Ljava/util/List;Lnet/minecraft/core/BlockPos;Lnet/minecraft/core/BlockPos;I)V",
            at = @At("HEAD"), cancellable = true, remap = false, require = 0)
    private void mw$beforeWomb(CallbackInfo ci) {
        if (!HatchHooks.can(this,Route.WOMB,"spore:reconstructor")
                || mw$building && !mw$shellPaid && HatchHooks.managed(this)) ci.cancel();
    }

    @Inject(method = "summonCradle()V", at = @At("HEAD"), cancellable = true, remap = false, require = 0)
    private void mw$beforeCradle(CallbackInfo ci) {
        if (!HatchHooks.can(this,Route.CRADLE,"spore:cradle")) ci.cancel();
    }

    @Inject(method = {"spawnAndLearnStuff(Lnet/minecraft/world/entity/LivingEntity;)V",
            "spawnAndLearnStuff(Lnet/minecraft/world/entity/player/Player;)V"},
            at = @At("HEAD"), cancellable = true, remap = false, require = 0)
    private void mw$reinforcement(CallbackInfo ci) {
        if (!HatchHooks.can(this,null,null)) ci.cancel();
    }

    @Inject(method = "summonVerva(Ljava/lang/String;ILnet/minecraft/server/level/ServerLevel;IILnet/minecraft/core/BlockPos;)V",
            at = @At("HEAD"), cancellable = true, remap = false, require = 0)
    private void mw$beforeVerva(String species, int variant, ServerLevel level, int x, int z, BlockPos pos, CallbackInfo ci) {
        if (!HatchHooks.can(this,Route.VERVA,species)) ci.cancel();
    }

    @Inject(method = "summonOrganoid(Ljava/lang/String;ILnet/minecraft/server/level/ServerLevel;IILnet/minecraft/core/BlockPos;)V",
            at = @At("HEAD"), cancellable = true, remap = false, require = 0)
    private void mw$beforeOrganoid(String species, int variant, ServerLevel level, int x, int z, BlockPos pos, CallbackInfo ci) {
        mw$site = null;
        if (!HatchHooks.can(this,Route.ORGAN,species)) ci.cancel();
    }

    @ModifyVariable(method = "summonOrganoid(Ljava/lang/String;ILnet/minecraft/server/level/ServerLevel;IILnet/minecraft/core/BlockPos;)V",
            at = @At("STORE"), index = 9, remap = false, require = 0)
    private BlockPos mw$remember(BlockPos safe) {
        mw$site = safe;
        return safe;
    }

    @Inject(method = "generateProtectiveWomb(Lnet/minecraft/core/BlockPos;)V", at = @At("HEAD"),
            cancellable = true, remap = false, require = 0)
    private void mw$beforeShell(CallbackInfo ci) {
        mw$shellPaid = false;
        if (!HatchHooks.can(this,Route.WOMB,null)) ci.cancel();
    }

    @Redirect(method = "generateProtectiveWomb(Lnet/minecraft/core/BlockPos;)V", remap = false, require = 0,
            at = @At(value = "INVOKE", remap = false,
                    target = "Lnet/minecraft/world/level/Level;m_7731_(Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;I)Z"))
    private boolean mw$membrane0(Level level, BlockPos pos, BlockState state, int flags) {
        if (mw$shellPaid) return level.setBlock(pos,state,flags);
        mw$shellPaid = HatchHooks.shell(this,level,pos,state,flags);
        return mw$shellPaid;
    }

    @Redirect(method = "generateProtectiveWomb(Lnet/minecraft/core/BlockPos;)V", remap = false, require = 0,
            at = @At(value = "INVOKE", remap = false,
                    target = "Lnet/minecraft/world/level/Level;setBlock(Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;I)Z"))
    private boolean mw$membrane1(Level level, BlockPos pos, BlockState state, int flags) {
        if (mw$shellPaid) return level.setBlock(pos,state,flags);
        mw$shellPaid = HatchHooks.shell(this,level,pos,state,flags);
        return mw$shellPaid;
    }

    @Redirect(method = "summonVerva(Ljava/lang/String;ILnet/minecraft/server/level/ServerLevel;IILnet/minecraft/core/BlockPos;)V", remap = false, require = 0,
            at = @At(value = "INVOKE", remap = false,
                    target = "Lnet/minecraft/server/level/ServerLevel;m_7967_(Lnet/minecraft/world/entity/Entity;)Z"))
    private boolean mw$verva0(ServerLevel level, Entity child, String species,
            int variant, ServerLevel origin, int x, int z, BlockPos pos) {
        return HatchHooks.carrier(this,level,child,species,Route.VERVA);
    }

    @Redirect(method = "summonVerva(Ljava/lang/String;ILnet/minecraft/server/level/ServerLevel;IILnet/minecraft/core/BlockPos;)V", remap = false, require = 0,
            at = @At(value = "INVOKE", remap = false,
                    target = "Lnet/minecraft/server/level/ServerLevel;addFreshEntity(Lnet/minecraft/world/entity/Entity;)Z"))
    private boolean mw$verva1(ServerLevel level, Entity child, String species,
            int variant, ServerLevel origin, int x, int z, BlockPos pos) {
        return HatchHooks.carrier(this,level,child,species,Route.VERVA);
    }

    @Redirect(method = "summonOrganoid(Ljava/lang/String;ILnet/minecraft/server/level/ServerLevel;IILnet/minecraft/core/BlockPos;)V", remap = false, require = 0,
            at = @At(value = "INVOKE", remap = false,
                    target = "Lnet/minecraft/server/level/ServerLevel;m_7967_(Lnet/minecraft/world/entity/Entity;)Z"))
    private boolean mw$organ0(ServerLevel level, Entity child) {
        BlockPos site = mw$site;
        mw$site = null;
        if (site == null) return false;
        child.setPos(site.getX()+0.5,site.getY(),site.getZ()+0.5);
        return HatchHooks.carrier(this,level,child,null,Route.ORGAN);
    }

    @Redirect(method = "summonOrganoid(Ljava/lang/String;ILnet/minecraft/server/level/ServerLevel;IILnet/minecraft/core/BlockPos;)V", remap = false, require = 0,
            at = @At(value = "INVOKE", remap = false,
                    target = "Lnet/minecraft/server/level/ServerLevel;addFreshEntity(Lnet/minecraft/world/entity/Entity;)Z"))
    private boolean mw$organ1(ServerLevel level, Entity child) {
        BlockPos site = mw$site;
        mw$site = null;
        if (site == null) return false;
        child.setPos(site.getX()+0.5,site.getY(),site.getZ()+0.5);
        return HatchHooks.carrier(this,level,child,null,Route.ORGAN);
    }

    @Redirect(method = "summonCradle()V", remap = false, require = 0,
            at = @At(value = "INVOKE", remap = false,
                    target = "Lnet/minecraft/world/level/Level;m_7967_(Lnet/minecraft/world/entity/Entity;)Z"))
    private boolean mw$cradle0(Level level, Entity child) {
        return HatchHooks.carrier(this,level,child,null,Route.CRADLE);
    }

    @Redirect(method = "summonCradle()V", remap = false, require = 0,
            at = @At(value = "INVOKE", remap = false,
                    target = "Lnet/minecraft/world/level/Level;addFreshEntity(Lnet/minecraft/world/entity/Entity;)Z"))
    private boolean mw$cradle1(Level level, Entity child) {
        return HatchHooks.carrier(this,level,child,null,Route.CRADLE);
    }

    @Redirect(method = "summonWomb(Ljava/util/List;Lnet/minecraft/core/BlockPos;Lnet/minecraft/core/BlockPos;I)V", remap = false, require = 0,
            at = @At(value = "INVOKE", remap = false,
                    target = "Lnet/minecraft/world/level/Level;m_7967_(Lnet/minecraft/world/entity/Entity;)Z"))
    private boolean mw$womb0(Level level, Entity child) {
        return HatchHooks.carrier(this,level,child,null,Route.WOMB);
    }

    @Redirect(method = "summonWomb(Ljava/util/List;Lnet/minecraft/core/BlockPos;Lnet/minecraft/core/BlockPos;I)V", remap = false, require = 0,
            at = @At(value = "INVOKE", remap = false,
                    target = "Lnet/minecraft/world/level/Level;addFreshEntity(Lnet/minecraft/world/entity/Entity;)Z"))
    private boolean mw$womb1(Level level, Entity child) {
        return HatchHooks.carrier(this,level,child,null,Route.WOMB);
    }
}
