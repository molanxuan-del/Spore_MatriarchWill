package dev.matriarchwill.perception;

import com.google.gson.JsonObject;
import dev.matriarchwill.api.WorldBridgePort;
import dev.matriarchwill.api.LegionService;
import dev.matriarchwill.api.MindNetworkService;
import dev.matriarchwill.registry.ModAdapter;
import dev.matriarchwill.core.ContactOutcome;
import dev.matriarchwill.core.SensoryChannel;
import dev.matriarchwill.registry.AdapterRegistry;
import java.util.ArrayList;
import java.util.List;
import java.util.function.LongSupplier;
import net.minecraftforge.registries.ForgeRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.DamageTypeTags;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.damagesource.DamageTypes;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.entity.ProjectileImpactEvent;
import net.minecraftforge.event.entity.living.LivingDamageEvent;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.SubscribeEvent;

/** Server-thread Forge boundary. Install and close on the owning server thread at reign transitions. */
public final class OwnDamageCapture implements AutoCloseable {
    public static final NetHurtTracker HURTS = new NetHurtTracker();
    private static final ThreadLocal<OwnDamageCapture> ACTIVE = new ThreadLocal<>();
    private final PerceptionEngine engine;
    private final WorldBridgePort world;
    private final AdapterRegistry adapters;
    private final LongSupplier clock;
    public final ContactFeedbackTracker contacts;

    public OwnDamageCapture(PerceptionEngine engine, WorldBridgePort world, AdapterRegistry adapters, LongSupplier clock) {
        this.engine = engine;
        this.world = world;
        this.adapters = adapters;
        this.clock = clock;
        this.contacts = new ContactFeedbackTracker(engine);
    }

    public void install() {
        world.requireMainThread();
        if (ACTIVE.get() != null) throw new IllegalStateException("perception already installed");
        MinecraftForge.EVENT_BUS.register(this);
        ACTIVE.set(this);
    }

    @Override public void close() {
        world.requireMainThread();
        if (ACTIVE.get() != this) return;
        ACTIVE.remove();
        HURTS.clear();
        MinecraftForge.EVENT_BUS.unregister(this);
    }

    public static boolean active() { return ACTIVE.get() != null; }

    /** Loaded allies supplied by the owner of the short-ref directory. No global entity search. */
    public record Ally(String ref, long incarnation, String dimension, String region, String team, String order,
                       boolean linked, boolean witnessed, boolean orderedObservation) {}

    public void refresh(Iterable<Ally> allies, ModAdapter adapter, LegionService legion,
                        MindNetworkService minds, boolean truncated) {
        world.requireMainThread();
        List<PerceptionEngine.Unit> rows = new ArrayList<>();
        if (adapter.isAvailable()) for (Ally ally : allies) {
            if (!(world.entity(ally.ref()).orElse(null) instanceof LivingEntity mob) || !mob.isAlive()
                    || world.level(ally.dimension()).orElse(null) != mob.level()
                    || !world.knownRef(mob).filter(ally.ref()::equals).isPresent()) continue;
            var type = adapter.classify(mob);
            if (type.projectile() || type.multipart() || type.tier() == dev.matriarchwill.core.UnitTier.UNKNOWN) continue;
            var pos = mob.blockPosition();
            boolean covered = minds.covers(ally.dimension(), new WorldBridgePort.BlockPos(pos.getX(), pos.getY(), pos.getZ()));
            rows.add(new PerceptionEngine.Unit(ally.ref(), ally.incarnation(), type, ally.region(),
                    legion.isDirect(ally.ref()), legion.isElite(ally.ref()), ally.team(), ally.order(),
                    ally.linked() || covered, ally.witnessed() || covered, ally.orderedObservation(),
                    mob.getX(), mob.getY(), mob.getZ(), mob.getHealth(), mob.getMaxHealth()));
        }
        engine.refresh(rows, clock.getAsLong(), truncated);
    }

    /** Resolve the same loaded incarnation at admission, frame completion and read. */
    public java.util.Optional<dev.matriarchwill.vision.VisionDesk.Eye> eye(String ref, String dimension) {
        world.requireMainThread();
        if (!engine.authorized(ref, SensoryChannel.EYE_VIEW)) return java.util.Optional.empty();
        return world.entity(ref).filter(LivingEntity.class::isInstance).map(LivingEntity.class::cast)
                .filter(entity -> entity.isAlive() && entity.level() instanceof ServerLevel
                        && world.level(dimension).orElse(null) == entity.level())
                .map(entity -> new dev.matriarchwill.vision.VisionDesk.Eye(entity.getId(),
                        dimension, entity.getUUID()));
    }

    private static String kind(DamageSource source) {
        if (source.is(DamageTypeTags.IS_EXPLOSION)) return "explosion";
        if (source.is(DamageTypeTags.IS_PROJECTILE)) return "projectile";
        if (source.is(DamageTypeTags.IS_FIRE)) return "fire";
        if (source.is(DamageTypeTags.IS_FALL)) return "fall";
        if (source.is(DamageTypeTags.IS_DROWNING)) return "drowning";
        if (source.is(DamageTypeTags.IS_FREEZING)) return "freezing";
        if (source.is(DamageTypes.MAGIC) || source.is(DamageTypes.INDIRECT_MAGIC)) return "magic";
        if (source.is(DamageTypes.MOB_ATTACK) || source.is(DamageTypes.PLAYER_ATTACK)) return "melee";
        return "other";
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public void damage(LivingDamageEvent event) {
        LivingEntity victim = event.getEntity();
        if (ACTIVE.get() != this || !(victim.level() instanceof ServerLevel)) return;
        String ref = world.knownRef(victim).orElse(null);
        if (ref == null) return;
        engine.sight.interrupt(ref);
        if (!engine.authorized(ref, SensoryChannel.SELF_DAMAGE_EVENT)) return;
        long now = clock.getAsLong();
        String kind = kind(event.getSource());
        HURTS.observe(victim, event.getSource(), victim.getHealth(), victim.getMaxHealth(), event::isCanceled, reading -> {
            JsonObject data = new JsonObject();
            data.addProperty("hp_at_event", reading.hpAtEvent());
            data.addProperty("hp_max", reading.hpMax());
            data.addProperty("damage_kind", kind);
            if (reading.netHpLoss() != null) data.addProperty("net_hp_loss", reading.netHpLoss());
            engine.record(ref, "damage", now, data, () -> !event.isCanceled() && world.entity(ref).orElse(null) == victim);
        });
    }

    public static void vibration(LivingEntity receiver, float distance) {
        OwnDamageCapture capture = ACTIVE.get();
        if (capture == null || !(receiver.level() instanceof ServerLevel)) return;
        capture.world.knownRef(receiver).ifPresent(ref ->
                VibrationRelay.receive(capture.engine, ref, distance, capture.clock.getAsLong()));
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public void impact(ProjectileImpactEvent event) {
        if (ACTIVE.get() != this || !(event.getRayTraceResult() instanceof BlockHitResult hit)
                || hit.getType() != HitResult.Type.BLOCK) return;
        var shot = event.getProjectile();
        if (!(shot.level() instanceof ServerLevel level) || !(shot.getOwner() instanceof LivingEntity owner)
                || owner.level() != level) return;
        String ref = world.knownRef(owner).orElse(null);
        var pos = hit.getBlockPos();
        var block = new WorldBridgePort.BlockPos(pos.getX(), pos.getY(), pos.getZ());
        if (ref == null || !engine.authorized(ref, SensoryChannel.BLOCK_CONTACT) || !world.isLoaded(level, block)) return;
        net.minecraft.world.level.BlockGetter blocks = level;
        var state = blocks.getBlockState(pos);
        if (state.isAir()) return;
        float strength = state.getDestroySpeed(blocks, pos);
        if (!Float.isFinite(strength)) return;
        boolean protectedBlock = adapters.isProtectedBlock(level, block, owner);
        var projectileType = ForgeRegistries.ENTITY_TYPES.getKey(shot.getType());
        if (projectileType == null) return;
        contacts.projectile(shot, ref, projectileType.toString(),
                block, hit.getDirection().getName(), strength, clock.getAsLong(),
                () -> !event.isCanceled() && world.entity(ref).orElse(null) == owner && world.isLoaded(level, block)
                        && event.getImpactResult() != ProjectileImpactEvent.ImpactResult.STOP_AT_CURRENT_NO_DAMAGE,
                () -> protectedBlock ? ContactOutcome.PROTECTED : blocks.getBlockState(pos).isAir()
                        ? ContactOutcome.BROKEN : ContactOutcome.RESISTED);
    }

    /** Flush native evidence before QueenCore performs the sole perception delivery pass. */
    public void tickEnd() {
        HURTS.tickEnd();
        contacts.tickEnd();
    }

    /** Call for permitted observer-target pairs every server tick, including failed sightings. */
    public void sampleSight(String observer, String target) {
        world.requireMainThread();
        boolean seen = engine.authorized(observer, SensoryChannel.SEE_THROUGH)
                && SIGHT.visible(world.entity(observer).orElse(null), world.entity(target).orElse(null));
        engine.sight.sample(observer, target, clock.getAsLong(), seen);
    }

    private static String item(ItemStack stack) { return String.valueOf(ForgeRegistries.ITEMS.getKey(stack.getItem())); }

    public static MentalDomainScanner.Sample inventory(Object entity) {
        if (!(entity instanceof ServerPlayer player) || !player.isAlive() || player.isSpectator()) return null;
        if ("spore:inf_up_helmet".equals(item(player.getItemBySlot(net.minecraft.world.entity.EquipmentSlot.HEAD)))) {
            return null;
        }
        List<MentalDomainScanner.Item> items = new ArrayList<>();
        var inventory = player.getInventory();
        for (int slot = 0; slot < inventory.getContainerSize(); slot++) {
            var stack = inventory.getItem(slot);
            if (!stack.isEmpty()) items.add(new MentalDomainScanner.Item(item(stack), stack.getCount()));
        }
        return new MentalDomainScanner.Sample(player.getX(), player.getY(), player.getZ(), items);
    }

    public static final SeeThroughEvaluator.Sight SIGHT = new SeeThroughEvaluator.Sight() {
        @Override public boolean visible(Object observer, Object target) {
            if (!(observer instanceof LivingEntity eye) || !(target instanceof ServerPlayer player)
                    || eye.level() != player.level() || !eye.isAlive() || eye.hurtTime > 0
                    || !player.isAlive() || player.isSpectator() || player.isInvisible() || eye.distanceToSqr(player)>64*64) return false;
            var offset = player.getEyePosition().subtract(eye.getEyePosition());
            return eye.getViewVector(1).dot(offset.normalize()) > 0.5 && eye.hasLineOfSight(player);
        }

        private SeeThroughEvaluator.Gear gear(ItemStack stack) {
            return new SeeThroughEvaluator.Gear(item(stack), stack.isEnchanted());
        }

        @Override public SeeThroughEvaluator.Visible equipment(Object target) {
            if (!(target instanceof ServerPlayer player)) return null;
            var armor = new ArrayList<SeeThroughEvaluator.Gear>();
            player.getArmorSlots().forEach(stack -> armor.add(gear(stack)));
            var buffs = player.getActiveEffects().stream()
                    .map(effect -> String.valueOf(ForgeRegistries.MOB_EFFECTS.getKey(effect.getEffect()))).toList();
            return new SeeThroughEvaluator.Visible(player.getGameProfile().getName(), player.getHealth(),
                    player.getMaxHealth(), buffs, gear(player.getMainHandItem()), gear(player.getOffhandItem()), armor);
        }
    };
}
