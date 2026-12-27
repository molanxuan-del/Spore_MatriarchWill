package dev.matriarchwill.feedback;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import dev.matriarchwill.api.FeedbackService.Cue;
import dev.matriarchwill.api.WorldBridgePort;
import dev.matriarchwill.core.EchoMode;
import dev.matriarchwill.feedback.FeedbackServiceImpl.*;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.core.particles.SimpleParticleType;
import net.minecraftforge.registries.ForgeRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundLevelParticlesPacket;
import net.minecraft.network.protocol.game.ClientboundSoundPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.EntityLeaveLevelEvent;
import net.minecraftforge.event.entity.living.LivingDropsEvent;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.SubscribeEvent;

import java.util.*;
import static net.minecraft.commands.Commands.literal;

/** Register once per server on the Forge bus. All handles stay on its game thread. */
public final class PlayerCueDispatcher implements FeedbackServiceImpl.Port {
    public record Proof(Key key, Evidence evidence, Entity source) {
        /** Legacy hard-coded guesses and caller-selected readers are not evidence. */
        public Proof(Key key, Guess ignored, Entity source, ServerPlayer reader) { this(key, null, source); }
    }
    public interface Authority {
        EchoMode mode();
        int budget();
        /** Only confirmed direct deaths, keyed by incarnation even across multiple drop callbacks. */
        Optional<Proof> death(LivingDropsEvent event);
        /** Only a committed experiment. No free-form text or model input. */
        Optional<Proof> settlement(String key, String ref, long now);
    }
    private static final String MUTED = "mw_cues_muted";
    private static final String RECORD = "mw_echo_record";
    private static final class Generation {
        final ServerPlayer player;
        final ServerGamePacketListenerImpl connection;
        Generation(ServerPlayer player) { this.player = player; connection = player.connection; }
    }
    private final MinecraftServer server;
    private final WorldBridgePort world;
    private final Authority authority;
    private final FeedbackGate<Entity, Generation> gate = new FeedbackGate<>();
    private final Map<ServerPlayer, Generation> sessions = new IdentityHashMap<>();
    private final Map<ItemEntity, String> drops = new IdentityHashMap<>();

    public PlayerCueDispatcher(MinecraftServer server, WorldBridgePort world, Authority authority) {
        this.server = server;
        this.world = world;
        this.authority = authority;
    }

    private static net.minecraft.nbt.CompoundTag preferences(ServerPlayer player) {
        var root = player.getPersistentData();
        if (!root.contains(Player.PERSISTED_NBT_TAG, 10)) root.put(Player.PERSISTED_NBT_TAG, new net.minecraft.nbt.CompoundTag());
        return root.getCompound(Player.PERSISTED_NBT_TAG);
    }
    public static void cues(ServerPlayer player, boolean on) { preferences(player).putBoolean(MUTED, !on); }

    /** Attach below a player-accessible root. Keep administrative permission checks on sibling branches. */
    public static LiteralArgumentBuilder<CommandSourceStack> personalCues() {
        var branch = literal("cues").requires(source -> source.getPlayer() != null && source.source == source.getPlayer());
        branch.executes(ctx -> {
            var player = ctx.getSource().getPlayerOrException();
            boolean enable = preferences(player).getBoolean(MUTED);
            cues(player,enable);
            player.sendSystemMessage(Component.literal(enable ? "已开启个人音粒提示。" : "已关闭个人音粒提示。"));
            return 1;
        });
        for (boolean enabled : new boolean[]{true, false}) {
            branch.then(literal(enabled ? "on" : "off").executes(ctx -> {
                var player = ctx.getSource().getPlayerOrException();
                cues(player, enabled);
                player.sendSystemMessage(Component.literal(enabled ? "已开启个人音粒提示。" : "已关闭个人音粒提示。"));
                return 1;
            }));
        }
        return branch;
    }

    /** Assembly installs this command independently of operator commands. */
    public static void registerEchoCommand(CommandDispatcher<CommandSourceStack> dispatcher) {
        dispatcher.register(literal("mwecho").requires(s -> s.getPlayer() != null && s.source == s.getPlayer()).executes(ctx -> {
            ServerPlayer player = ctx.getSource().getPlayerOrException();
            var server = ctx.getSource().getServer();
            var text = EchoLedgerData.get(server).read(preferences(player).getString(RECORD),
                    EchoMode.RECORD_ONLY, server.overworld().getGameTime());
            player.sendSystemMessage(Component.literal(text.orElse("没有可读的菌丝回声。")));
            return text.isPresent() ? 1 : 0;
        }));
    }

    private void clear(Player player) {
        Generation old = sessions.remove(player);
        if (old != null) gate.disconnect(old);
    }
    @SubscribeEvent public void start(PlayerEvent.StartTracking event) {
        if (!(event.getEntity() instanceof ServerPlayer p) || p.getServer() != server || p.connection == null
                || event.getTarget().level() != p.level()) return;
        var type = ForgeRegistries.ENTITY_TYPES.getKey(event.getTarget().getType());
        if (type == null || !"spore".equals(type.getNamespace())) return;
        Generation old = sessions.get(p);
        if (old != null && old.connection != p.connection) clear(p);
        gate.start(event.getTarget(), sessions.computeIfAbsent(p, Generation::new));
    }
    @SubscribeEvent public void stop(PlayerEvent.StopTracking event) {
        Generation gen = sessions.get(event.getEntity());
        if (gen != null) gate.stop(event.getTarget(), gen);
    }
    @SubscribeEvent public void logout(PlayerEvent.PlayerLoggedOutEvent event) { clear(event.getEntity()); }
    @SubscribeEvent public void changed(PlayerEvent.PlayerChangedDimensionEvent event) { clear(event.getEntity()); }
    @SubscribeEvent public void respawn(PlayerEvent.PlayerRespawnEvent event) { clear(event.getEntity()); }
    @SubscribeEvent public void left(EntityLeaveLevelEvent event) {
        if (event.getLevel().isClientSide() || event.getLevel().getServer() != server) return;
        if (event.getEntity().getRemovalReason()==Entity.RemovalReason.DISCARDED)
            recycling(event.getEntity(),server.overworld().getGameTime());
        else gate.unload(event.getEntity());
        if (event.getEntity() instanceof ServerPlayer p) clear(p);
    }

    @Override public void send(Cue cue, String ref, long tick) {
        world.requireMainThread();
        if (!(world.entity(ref).orElse(null) instanceof Entity node)) return;
        switch (cue) {
            case FIRST_RECEIPT -> {
                if ("spore:proto".equals(node.getEncodeId()))
                    emit(node, tick, ParticleTypes.ELECTRIC_SPARK, 3, SoundEvents.EXPERIENCE_ORB_PICKUP);
            }
            case RELAY_LOST -> emit(node, tick, ParticleTypes.POOF, 4, SoundEvents.IRON_TRAPDOOR_CLOSE);
            case TAKEOVER_STARTED -> emit(node, tick, ParticleTypes.CLOUD, 4, SoundEvents.FIRE_EXTINGUISH);
        }
    }
    public void recycling(Entity organ, long tick) {
        world.requireMainThread();
        // A confirmed discard only releases its tracking and cooldown. It never emits a packet.
        if (tick>=0 && organ.getRemovalReason()==Entity.RemovalReason.DISCARDED) gate.unload(organ);
    }
    public void vent(Entity queen, long tick) {
        world.requireMainThread();
        if ("spore:matriarch".equals(queen.getEncodeId()))
            emit(queen, tick, ParticleTypes.CAMPFIRE_COSY_SMOKE, 4, SoundEvents.FIRE_EXTINGUISH);
    }
    private void emit(Entity node, long tick, SimpleParticleType type, int count, SoundEvent sound) {
        if (node.getServer() != server || node.isRemoved()) return;
        double x = node.getX(), y = node.getY(0.65), z = node.getZ();
        for (Generation gen : gate.recipients(node, tick, g -> {
            var p = g.player;
            return sessions.get(p) == g && p.connection == g.connection && g.connection.isAcceptingMessages() && !p.isRemoved()
                    && p.level() == node.level() && p.distanceToSqr(node) <= 32 * 32 && !preferences(p).getBoolean(MUTED);
        }, authority.budget())) {
            try {
                gen.player.connection.send(new ClientboundLevelParticlesPacket(type, false, x, y, z, .22f, .18f, .22f, .02f, count));
                gen.player.connection.send(new ClientboundSoundPacket(ForgeRegistries.SOUND_EVENTS.getHolder(sound).orElseThrow(),
                        SoundSource.HOSTILE, x, y, z, .32f, 1f, tick));
            } catch (RuntimeException connectionClosed) {
                clear(gen.player); // Cosmetic failure must not roll back a committed transaction.
            }
        }
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public void dropped(LivingDropsEvent event) {
        if (event.getEntity().getServer() != server || !server.isSameThread() || !event.getEntity().isDeadOrDying()) return;
        authority.death(event).filter(p -> p.source == event.getEntity() && p.key.kind() == Kind.DIRECT_DEATH)
                .ifPresent(p -> create(p, event.getDrops()));
    }
    @Override public void issue(String key, String ref, long now) {
        world.requireMainThread();
        authority.settlement(key, ref, now).filter(p -> p.key.kind() == Kind.RESEARCH_SETTLED
                && world.entity(ref).orElse(null) == p.source).ifPresent(p -> create(p, null));
    }
    private void create(Proof proof, Collection<ItemEntity> eventDrops) {
        var source = proof.source;
        if (source.getServer() != server) return;
        var data = EchoLedgerData.get(server);
        long now = server.overworld().getGameTime();
        EchoMode mode = authority.mode();
        ServerPlayer reader = mode != EchoMode.RECORD_ONLY ? null : gate.nearest(source, g -> {
            ServerPlayer p = g.player;
            return sessions.get(p) == g && g.connection == p.connection && g.connection.isAcceptingMessages()
                    && !p.isRemoved() && p.isAlive() && !p.isSpectator() && p.level() == source.level()
                    && p.distanceToSqr(source) <= 32 * 32;
        }, g -> g.player.distanceToSqr(source)).map(g -> g.player).orElse(null);
        if (mode == EchoMode.RECORD_ONLY && reader == null) return;
        if (mode == EchoMode.ITEM && !MycelialEchoItem.ECHO.isPresent()) return;
        data.issue(proof.key, Guess.from(proof.evidence), mode, now).ifPresent(entry -> {
            if (mode == EchoMode.RECORD_ONLY) {
                preferences(reader).putString(RECORD, entry.token());
                reader.sendSystemMessage(Component.literal("菌丝回声可用，输入 /mwecho 阅读。"));
                return;
            }
            var drop = new ItemEntity(source.level(), source.getX(), source.getY(), source.getZ(),
                    MycelialEchoItem.create(entry.token()));
            drop.setDefaultPickUpDelay();
            if (eventDrops != null) {
                if (eventDrops.add(drop)) drops.put(drop, entry.token());
            } else if (source.level().addFreshEntity(drop)) data.spawned(entry.token(), now);
        });
    }
    // Drop confirmation must also run while optional audio/particle cues are disabled.
    @SubscribeEvent(priority = EventPriority.LOWEST)
    public void end(TickEvent.ServerTickEvent event) {
        if (event.getServer() == server && event.phase == TickEvent.Phase.END && !drops.isEmpty())
            finish(server.overworld().getGameTime());
    }
    @Override public void finish(long tick) {
        world.requireMainThread();
        long now = server.overworld().getGameTime();
        if (now % 200 == 0) EchoLedgerData.get(server).expire(now);
        drops.forEach((drop, token) -> {
            if (drop.isAddedToWorld() && !drop.isRemoved() && drop.getServer() == server)
                EchoLedgerData.get(server).spawned(token, server.overworld().getGameTime());
        });
        drops.clear();
    }
}
