package dev.matriarchwill.forge;

import com.mojang.brigadier.CommandDispatcher;
import dev.matriarchwill.feedback.PlayerCueDispatcher;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.chat.Component;
import static net.minecraft.commands.Commands.literal;

/** No entity selector, no arbitrary file access and no public debug output. */
public final class MatriarchCommands {
    private MatriarchCommands() {}

    private static boolean operator(CommandSourceStack source) {
        var player = source.getPlayer();
        if (player == null) return source.source == source.getServer() && source.hasPermission(2);
        return source.source == player && (source.hasPermission(2)
                || source.getServer().isSingleplayerOwner(player.getGameProfile()));
    }

    public static void register(CommandDispatcher<CommandSourceStack> dispatcher, ForgeRuntime runtime) {
        var root = literal("matriarchwill").then(PlayerCueDispatcher.personalCues());
        var setup = literal("setup").requires(MatriarchCommands::operator).executes(ctx -> run(ctx.getSource(), runtime, "setup", ""));
        for (String mode : new String[]{"standard", "hardcore", "safe_base"})
            setup.then(literal(mode).executes(ctx -> run(ctx.getSource(), runtime, "setup", mode)));
        root.then(setup);
        for (String action : new String[]{"status", "pause", "resume", "revoke"})
            root.then(literal(action).requires(MatriarchCommands::operator).executes(ctx -> run(ctx.getSource(), runtime, action, "")));
        PlayerCueDispatcher.registerEchoCommand(dispatcher);
        var debug = literal("debug").requires(source -> operator(source) && source.hasPermission(2))
                .executes(ctx -> run(ctx.getSource(),runtime,"debug","hooks"));
        for (String op : new String[]{"bridge", "ledger", "hooks"})
            debug.then(literal(op).executes(ctx -> run(ctx.getSource(), runtime, "debug", op)));
        dispatcher.register(root.then(debug));
    }

    private static int run(CommandSourceStack source, ForgeRuntime runtime, String action, String arg) {
        try {
            String reply = runtime.command(source.getServer(), action, arg);
            source.sendSuccess(() -> Component.literal(reply), false);
            return 1;
        } catch (IllegalArgumentException | IllegalStateException denied) {
            source.sendFailure(Component.literal("当前授权状态不允许此操作，请检查 /matriarchwill status。"));
            return 0;
        }
    }
}
