package dev.matriarchwill.evolution.mixin;

import dev.matriarchwill.evolution.MutationDraw;
import java.util.List;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

/** Keep the native cooldown, branch selection, RNG and spawn code intact. */
@Pseudo
@Mixin(targets = "com.Harbinger.Spore.Sentities.BasicInfected.InfectedHuman", remap = false)
abstract class InfectedHumanMixin implements MutationDraw.Host {
    private MutationDraw.Slot matriarchwill$draw;

    @Override public MutationDraw.Slot mwG2Slot() {
        if (matriarchwill$draw == null) matriarchwill$draw = new MutationDraw.Slot();
        return matriarchwill$draw;
    }

    @ModifyArg(method = {"m_6075_()V", "baseTick()V"}, index = 1,
            at = @At(value = "INVOKE", target = "Lcom/Harbinger/Spore/Sentities/BasicInfected/InfectedHuman;"
                    + "tickEvolution(Lcom/Harbinger/Spore/Sentities/BaseEntities/Infected;Ljava/util/List;"
                    + "Lcom/Harbinger/Spore/Sentities/Variants/ScamperVariants;)V"),
            remap = false, require = 0, expect = 0, allow = 1)
    private List<String> mwG2HumanCandidates(List<String> original) {
        return matriarchwill$draw == null ? original : matriarchwill$draw.candidates(this, original);
    }
}
