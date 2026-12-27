package dev.matriarchwill;

import dev.matriarchwill.config.GovernanceConfig;
import dev.matriarchwill.feedback.MycelialEchoItem;
import dev.matriarchwill.forge.ForgeRuntime;
import dev.matriarchwill.vision.VisionDesk;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.DistExecutor;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.loading.FMLEnvironment;

/** Forge entry. Common code must remain loadable on a dedicated server. */
@Mod(MatriarchWill.MOD_ID)
public final class MatriarchWill {
    public static final String MOD_ID = "matriarchwill";

    public MatriarchWill(FMLJavaModLoadingContext context) {
        var bus = context.getModEventBus();
        var config = new GovernanceConfig();
        config.register(bus,context);
        var file=net.minecraftforge.fml.loading.FMLPaths.CONFIGDIR.get().resolve(GovernanceConfig.FILE);
        var mode=MycelialEchoItem.startupMode(file,config.current().mycelialEchoMode());
        MycelialEchoItem.register(bus,mode);
        if (FMLEnvironment.dist == Dist.CLIENT)
            DistExecutor.unsafeRunWhenOn(Dist.CLIENT, () -> () -> installClient(config));
        else install(config, null);
    }

    private static void installClient(GovernanceConfig config) {
        install(config, dev.matriarchwill.client.vision.ClientVisionBridge.installClient());
    }

    private static void install(GovernanceConfig config, VisionDesk.Renderer local) {
        MinecraftForge.EVENT_BUS.register(new ForgeRuntime(config, local));
    }
}
