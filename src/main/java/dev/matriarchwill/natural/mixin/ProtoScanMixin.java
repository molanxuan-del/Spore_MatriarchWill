package dev.matriarchwill.natural.mixin;

import dev.matriarchwill.natural.NaturalLink;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.*;
import java.util.Iterator;
import java.util.List;

@Pseudo
@Mixin(targets = "com.Harbinger.Spore.Sentities.Organoids.Proto", remap = false)
abstract class ProtoScanMixin {
    @Unique private NaturalLink.Scan mw$scan;

    @Inject(method = "scanForHosts()V", at = @At("HEAD"), remap = false, require = 0)
    private void mw$begin(CallbackInfo ci) {
        mw$scan = null;
        try { mw$scan = NaturalLink.begin(this); }
        catch (RuntimeException | LinkageError ignored) { }
    }

    @Inject(method = "scanForHosts()V", remap = false, require = 0, locals = LocalCapture.CAPTURE_FAILSOFT,
            at = @At(value = "FIELD", ordinal = 0, remap = false,
                    target = "Lcom/Harbinger/Spore/Core/SConfig;SERVER:Lcom/Harbinger/Spore/Core/SConfig$Server;"))
    private void mw$observe(CallbackInfo ci, List<?> candidates, Iterator<?> cursor, Entity candidate) {
        if (mw$scan != null) mw$scan.observe(candidate);
    }

    @Inject(method = "scanForHosts()V", at = @At("RETURN"), remap = false, require = 0)
    private void mw$finish(CallbackInfo ci) {
        NaturalLink.Scan scan = mw$scan;
        mw$scan = null;
        try { if (scan != null) scan.finish(); }
        catch (RuntimeException | LinkageError ignored) { }
    }
}
