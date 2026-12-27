package dev.matriarchwill.feedback;

import dev.matriarchwill.core.EchoMode;
import java.nio.file.Path;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.*;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.Level;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.registries.DeferredRegister;
import net.minecraftforge.registries.ForgeRegistries;
import net.minecraftforge.registries.RegistryObject;

public final class MycelialEchoItem extends Item {
    private static final DeferredRegister<Item> ITEMS = DeferredRegister.create(ForgeRegistries.ITEMS, "matriarchwill");
    public static final RegistryObject<Item> ECHO = ITEMS.register("mycelial_echo", MycelialEchoItem::new);
    public static void register(IEventBus bus, EchoMode startupMode) {
        if (startupMode == EchoMode.ITEM) ITEMS.register(bus);
    }
    public static EchoMode startupMode(Path file, EchoMode fallback) {
        return EchoStartup.read(file, fallback);
    }
    private MycelialEchoItem() { super(new Properties().stacksTo(1)); }
    static ItemStack create(String token) {
        ItemStack stack = new ItemStack(ECHO.get());
        var tag = stack.getOrCreateTag();
        tag.putInt("mw_ver", 1);
        tag.putString("mw_token", token);
        return stack;
    }
    private static String token(ItemStack stack) {
        var tag = stack.getTag();
        return tag != null && tag.size() == 2 && tag.contains("mw_ver", Tag.TAG_INT) && tag.getInt("mw_ver") == 1
                ? tag.getString("mw_token") : "";
    }

    @Override public InteractionResultHolder<ItemStack> use(Level level, Player player, InteractionHand hand) {
        ItemStack stack = player.getItemInHand(hand);
        if (level instanceof ServerLevel world) {
            var server = world.getServer();
            var text = EchoLedgerData.get(server).read(token(stack), EchoMode.ITEM, server.overworld().getGameTime());
            if (text.isEmpty()) return InteractionResultHolder.fail(stack);
            player.displayClientMessage(Component.literal(text.get()), false);
        }
        return InteractionResultHolder.sidedSuccess(stack, level.isClientSide);
    }

    @Override public InteractionResult useOn(UseOnContext context) {
        if (context.getPlayer() == null) return InteractionResult.FAIL;
        if (!(context.getLevel() instanceof ServerLevel world)) return InteractionResult.SUCCESS;
        var pos = context.getClickedPos().relative(context.getClickedFace());
        var stack = context.getItemInHand();
        if (!world.isInWorldBounds(pos) || !world.getChunkSource().hasChunk(pos.getX() >> 4, pos.getZ() >> 4)
                || !world.getWorldBorder().isWithinBounds(pos)
                || !world.mayInteract(context.getPlayer(), pos)
                || !EchoLedgerData.get(world.getServer()).place(token(stack), world, pos, world.getServer().overworld().getGameTime()))
            return InteractionResult.FAIL;
        stack.shrink(1);
        return InteractionResult.CONSUME;
    }
}
