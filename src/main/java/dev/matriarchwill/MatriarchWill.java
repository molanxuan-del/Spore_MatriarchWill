package dev.matriarchwill;

import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.DistExecutor;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.loading.FMLEnvironment;

/** Forge entry. Common code must remain loadable on a dedicated server. */
@Mod(MatriarchWill.MOD_ID)
public final class MatriarchWill {
    public static final String MOD_ID = "matriarchwill";

    public MatriarchWill() {
        // Wave 3 / I wires governance, domain services, registries and server lifecycle here.
        if (FMLEnvironment.dist == Dist.CLIENT) {
            DistExecutor.unsafeRunWhenOn(Dist.CLIENT, () -> MatriarchWill::installClient);
        }
    }

    private static void installClient() {
        // I binds C's client.vision.ClientVisionBridge here, after the physical-side check.
    }
}
