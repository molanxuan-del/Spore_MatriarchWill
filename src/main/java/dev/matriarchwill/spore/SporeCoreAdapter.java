package dev.matriarchwill.spore;

import dev.matriarchwill.api.EvolutionService;
import dev.matriarchwill.api.WorldBridgePort;
import dev.matriarchwill.core.AimKind;
import dev.matriarchwill.core.OrganKind;
import dev.matriarchwill.core.Protocol.PublicError;
import dev.matriarchwill.evolution.EvolutionLab;
import dev.matriarchwill.evolution.MutationDraw;
import dev.matriarchwill.fire.FireSupport;
import dev.matriarchwill.hatch.HatchHooks;
import dev.matriarchwill.registry.*;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.*;
import net.minecraft.world.entity.monster.RangedAttackMob;
import net.minecraftforge.registries.ForgeRegistries;

import java.lang.reflect.Field;
import java.util.*;
import java.util.function.Consumer;
import java.util.function.IntSupplier;
import java.util.function.LongConsumer;
import java.util.function.LongSupplier;

/** Server-thread boundary for Spore 2.2.1b. No linked Spore types or speculative spawns. */
public final class SporeCoreAdapter implements ModAdapter {
    private static final String ROOT = "com.Harbinger.Spore.";
    private static final String ENTITIES = ROOT + "Sentities.";
    private static final String QUEEN = "spore:matriarch";

    /** Assembly supplies territory, paid producer and live HookCheck/impact authorization. */
    public interface Permissions {
        boolean protectedAt(ServerLevel level, BlockPos pos, Entity actor);
        boolean producer(Entity actor, OrganKind kind, SpawnParams params);
        boolean fire(Mob actor, FireSupport.Point point, BombardConfig config);
    }
    private final WorldBridgePort world;
    private final Permissions permissions;
    public SporeCoreAdapter(WorldBridgePort world, Permissions permissions) {
        this.world = Objects.requireNonNull(world);
        this.permissions = Objects.requireNonNull(permissions);
    }
    @Override public String adapterId() { return "spore_core"; }
    @Override public boolean isAvailable() {
        try {
            Class.forName(ENTITIES + "Matriarch.Matriarch", false, getClass().getClassLoader());
            return ForgeRegistries.ENTITY_TYPES.containsKey(ResourceLocation.parse(QUEEN));
        } catch (ClassNotFoundException | LinkageError unavailable) { return false; }
    }

    private static String id(Entity e) {
        var key = ForgeRegistries.ENTITY_TYPES.getKey(e.getType());
        return key == null ? "unknown" : key.toString();
    }
    @Override public SpeciesClassification classify(Object object) {
        if (!(object instanceof Entity e)) return SporeCapabilityCatalog.classify(null);
        if (e instanceof net.minecraftforge.entity.PartEntity<?>)
            return new SpeciesClassification("spore:multipart", dev.matriarchwill.core.UnitTier.UNKNOWN,
                    Set.of(), true, false, false, false);
        var type = SporeCapabilityCatalog.classify(id(e));
        if (!(e instanceof RangedAttackMob) || type.multipart() || type.tier() == dev.matriarchwill.core.UnitTier.UNKNOWN)
            return type;
        var caps = new HashSet<>(type.capabilities());
        caps.add(dev.matriarchwill.core.UnitCapability.HAS_RANGED);
        return new SpeciesClassification(type.species(), type.tier(), caps, false, false, type.organoid(), type.directEligible());
    }

    private static boolean live(Entity e) {
        return e.level() instanceof ServerLevel level && level.getServer().isSameThread()
                && e.isAlive() && e.isAddedToWorld() && level.getEntity(e.getId()) == e;
    }
    private static boolean queen(Object value) {
        return value instanceof LivingEntity e && live(e) && QUEEN.equals(id(e));
    }
    @Override public boolean isInMatriarchMentalDomain(Object body, Object target) {
        return body instanceof Entity q && queen(q) && target instanceof ServerPlayer p && live(p)
                && q.level() == p.level() && Math.abs(q.getX() - p.getX()) <= 256
                && Math.abs(q.getZ() - p.getZ()) <= 256 && Math.abs(q.getY() - p.getY()) <= 64;
    }

    private static Field field(Object owner, String name) throws ReflectiveOperationException {
        for (Class<?> c = owner.getClass(); c != null; c = c.getSuperclass()) {
            try {
                Field f = c.getDeclaredField(name);
                if (!f.trySetAccessible()) throw new IllegalAccessException(name);
                return f;
            } catch (NoSuchFieldException inherited) { /* check native superclass */ }
        }
        throw new NoSuchFieldException(name);
    }
    private static Object call(Object o, String name) throws ReflectiveOperationException {
        return o.getClass().getMethod(name).invoke(o);
    }
    private static Object call(Object o, String name, Class<?> type, Object arg) throws ReflectiveOperationException {
        return o.getClass().getMethod(name, type).invoke(o, arg);
    }
    @Override public boolean wearsMentalProtectionHelmet(Object target) {
        if (!(target instanceof ServerPlayer player) || !live(player)) return true;
        var head = player.getItemBySlot(EquipmentSlot.HEAD);
        if (head.isEmpty()) return false;
        var key = ForgeRegistries.ITEMS.getKey(head.getItem());
        if (key == null || "spore:inf_up_helmet".equals(key.toString())) return true;
        try {
            Object list = Class.forName(ROOT + "ExtremelySusThings.Utilities").getMethod("helmetMentalList").invoke(null);
            if (list instanceof Collection<?> masks) return masks.contains(head.getItem());
        } catch (ReflectiveOperationException | LinkageError unavailable) { /* consult config directly */ }
        try {
            var config = Class.forName(ROOT + "Core.SConfig").getField("SERVER").get(null);
            Object list = call(field(config, "mental_masks").get(config), "get");
            return !(list instanceof Collection<?> masks) || masks.contains(key.toString());
        } catch (ReflectiveOperationException | LinkageError unavailable) { return true; }
    }

    @Override public Optional<Float> readMatriarchHeat(Object q) {
        if (!queen(q)) return Optional.empty();
        try {
            float heat = (float) call(q, "getHeat");
            return Float.isFinite(heat) && heat >= 0 ? Optional.of(heat) : Optional.empty();
        } catch (ReflectiveOperationException | LinkageError unavailable) { return Optional.empty(); }
    }
    @Override public boolean tryAddMatriarchHeat(Object q, float delta) {
        if (!Float.isFinite(delta) || delta < 0 || readMatriarchHeat(q).orElse(100f) + delta >= 100) return false;
        try {
            // This native method writes HEAT on success. Only the paid commit may enter here.
            return delta == 0 || (boolean) call(q, "canUseAbility", float.class, delta);
        } catch (ReflectiveOperationException | LinkageError unavailable) { return false; }
    }
    public boolean removeHeat(Object q, float amount) {
        if (!queen(q) || !Float.isFinite(amount) || amount < 0) return false;
        try {
            call(q, "removeHeat", float.class, amount);
            return true;
        } catch (ReflectiveOperationException | LinkageError unavailable) { return false; }
    }
    public Optional<Boolean> heatOpening(Object q) {
        if (!queen(q)) return Optional.empty();
        try { return Optional.of((boolean) call(q, "getHeatOpening")); }
        catch (ReflectiveOperationException | LinkageError unavailable) { return Optional.empty(); }
    }
    public OptionalInt survivingTendrilGroups(Object q) {
        var groups = tendrils(q);
        return groups.size() != 4 ? OptionalInt.empty()
                : OptionalInt.of((int)groups.stream().filter(Boolean::booleanValue).count());
    }
    public List<Boolean> tendrils(Object q) {
        if (!queen(q)) return List.of();
        try {
            var tendrils = (Object[]) call(q, "getCoolingTendril");
            if (tendrils.length != 12) return List.of();
            var groups = new ArrayList<Boolean>(4);
            for (int i = 0; i < 4; i++) {
                // Native cooling tests the middle tendril of each triplet and segment HP >= 10.
                Object middle = field(q, "Tentacle" + (2 + 3 * i)).get(q);
                if (middle == null || !Arrays.asList(tendrils).contains(middle)) return List.of();
                groups.add(field(q, "segment" + (i + 1)).getFloat(q) >= 10 && (boolean) call(middle, "isFullSize"));
            }
            return List.copyOf(groups);
        } catch (ReflectiveOperationException | LinkageError unavailable) { return List.of(); }
    }
    public SporeCoolingController controller(Entity q, IntSupplier onlineNonDormantMinds, LongConsumer opened) {
        return new SporeCoolingController(new SporeCoolingController.Body() {
            public Optional<SporeCoolingController.Sample> sample() {
                var heat = readMatriarchHeat(q);
                var opening = heatOpening(q);
                var groups = survivingTendrilGroups(q);
                if (heat.isEmpty() || opening.isEmpty() || groups.isEmpty()) return Optional.empty();
                return Optional.of(new SporeCoolingController.Sample(heat.get(), opening.get(), groups.getAsInt(),
                        onlineNonDormantMinds.getAsInt()));
            }
            public boolean force(boolean enabled) {
                if (!(q instanceof SporeCoolingController.Vent vent)
                        || enabled && !dev.matriarchwill.forge.HookCheck.verified("vent")) return false;
                vent.matriarchwill$forceOpening(enabled);
                if (!enabled || heatOpening(q).orElse(false)) return true;
                vent.matriarchwill$forceOpening(false);
                return false;
            }
            public boolean remove(float amount) { return removeHeat(q, amount); }
            public void opened(long tick) { opened.accept(tick); }
        });
    }

    /** Native membership remains only one of the server-side authority checks. */
    public boolean linked(Entity unit) {
        if (!live(unit)) return false;
        try { return (boolean)call(unit,"getLinked"); }
        catch (ReflectiveOperationException | LinkageError missing) { return false; }
    }
    public boolean authorizedVigil(Entity unit, Entity node) {
        if (!live(unit) || node == null || !live(node) || !id(unit).equals("spore:vigil")) return false;
        try { return field(unit,"proto").get(unit) == node; }
        catch (ReflectiveOperationException | LinkageError missing) { return false; }
    }
    @SuppressWarnings("unchecked")
    public boolean nativeTarget(Mob actor, LivingEntity target) {
        if (!live(actor) || !live(target) || !actor.canAttack(target) || actor.isAlliedTo(target)) return false;
        try {
            Object filter = field(actor, "TARGET_SELECTOR").get(actor);
            return filter instanceof java.util.function.Predicate<?> p
                    && ((java.util.function.Predicate<LivingEntity>) p).test(target);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError missing) {
            return actor.getTarget() == target;
        }
    }

    /** Apply only the native per-block test and one physical contact, never a terrain search. */
    public Optional<Boolean> breakSurface(Mob actor, BlockPos at) {
        if (!live(actor) || !(actor.level() instanceof ServerLevel level) || denied(level,at,actor)
                || !classify(actor).capabilities().contains(dev.matriarchwill.core.UnitCapability.CAN_BREAK_BLOCK)
                || actor.distanceToSqr(at.getX()+.5,at.getY()+.5,at.getZ()+.5) > Math.pow(actor.getBbWidth()+3,2))
            return Optional.empty();
        var state = level.getBlockState(at);
        if (state.isAir() || state.getDestroySpeed(level,at) < 0) return Optional.empty();
        try {
            var permit = actor.getClass().getMethod("blockBreakingParameter",state.getClass(),BlockPos.class);
            if (!(boolean)permit.invoke(actor,state,at)) return Optional.of(false);
            return Optional.of((boolean)actor.getClass().getMethod("interactBlock",BlockPos.class,
                    net.minecraft.world.level.Level.class).invoke(actor,at,level));
        } catch (ReflectiveOperationException | LinkageError unavailable) { return Optional.empty(); }
    }

    public boolean swell(Mob actor,boolean start) {
        if (!live(actor) || !"spore:griefer".equals(id(actor))) return false;
        try {
            call(actor,"setSwellDir",int.class,start ? 1 : -1);
            return (int)call(actor,"getSwellDir") == (start ? 1 : -1);
        } catch (ReflectiveOperationException | LinkageError missing) { return false; }
    }

    private static int setting(String key) throws ReflectiveOperationException {
        var config = Class.forName(ROOT + "Core.SConfig").getField("SERVER").get(null);
        return (int)call(field(config,key).get(config),"get");
    }
    public OptionalInt impactRadius(Mob actor, boolean armed) {
        try {
            int radius = switch (id(actor)) {
                // Verified empty-point redirects give zero HP and armour, so the nuclear branch
                // cannot run. BASIC, BILE, ACID and FLAME have a maximum block radius of five.
                case "spore:howitzer" -> 5;
                case "spore:hindenburg" -> armed ? Math.max(setting("hinden_explosion"),10 + setting("hinden_explosion") / 2)
                        : setting("tumor_explosion");
                case "spore:griefer" -> Math.multiplyExact(2,setting("explosion"));
                default -> -1;
            };
            return radius >= 0 && radius <= 32 ? OptionalInt.of(radius) : OptionalInt.empty();
        } catch (ReflectiveOperationException | RuntimeException | LinkageError missing) { return OptionalInt.empty(); }
    }
    public boolean weaponHooks(Mob actor, boolean armed) {
        if ("spore:howitzer".equals(id(actor))) {
            try { Class.forName(ENTITIES+"Projectile.FleshBomb",false,actor.getClass().getClassLoader()); }
            catch (ClassNotFoundException | LinkageError unavailable) { return false; }
            return dev.matriarchwill.forge.HookCheck.verified("fire") && dev.matriarchwill.forge.HookCheck.verified("vector")
                    && dev.matriarchwill.forge.HookCheck.verified("guidance");
        }
        return "spore:hindenburg".equals(id(actor)) && dev.matriarchwill.forge.HookCheck.verified(armed ? "nuke" : "airship");
    }

    private boolean denied(ServerLevel level, BlockPos pos, Entity actor) {
        return !level.getServer().isSameThread() || !level.isInWorldBounds(pos) || !level.getChunkSource().hasChunk(pos.getX() >> 4, pos.getZ() >> 4)
                || !level.getWorldBorder().isWithinBounds(pos) || !world.mobGriefing(level)
                || actor != null && (actor.level() != level || !live(actor))
                || permissions.protectedAt(level, pos, actor);
    }
    private static BlockPos pos(WorldBridgePort.BlockPos p) { return new BlockPos(p.x(), p.y(), p.z()); }
    @Override public boolean isProtectedBlock(Object level, WorldBridgePort.BlockPos position, Object actor) {
        return !(level instanceof ServerLevel worldLevel) || position == null || actor != null && !(actor instanceof Entity)
                || denied(worldLevel, pos(position), (Entity) actor);
    }
    private static SpawnReceipt receipt(SpawnParams p, Boolean added, String ref, boolean shell, List<String> wombs) {
        return new SpawnReceipt(p.orderId(), p.line(), p.attempt(), added, ref, shell, wombs,
                added == null ? PublicError.PENDING_REVIEW : added ? null : PublicError.NOT_AVAILABLE);
    }
    @Override public SpawnReceipt spawnControlledOrgan(Object level, OrganKind kind, WorldBridgePort.BlockPos site, SpawnParams p) {
        world.requireMainThread();
        var rejected = receipt(p, false, null, false, List.of());
        if (!(level instanceof ServerLevel l) || !(world.entity(p.producerRef()).orElse(null) instanceof Entity actor)
                || isProtectedBlock(l, site, actor) || !permissions.producer(actor, kind, p)) return rejected;
        var type = ForgeRegistries.ENTITY_TYPES.getValue(ResourceLocation.parse(kind.id()));
        if (type == null) return rejected;
        BlockPos center = pos(site);
        return HatchHooks.controlled(actor, () -> {
            boolean started = false;
            try {
                if (kind == OrganKind.RECONSTRUCTOR && p.species()==null) {
                    if (!queen(actor) || !safeShell(l, center, actor)) return rejected;
                    return buildShell(l, actor, center, type, p);
                }
                if (p.count() != 1) return rejected;
                Entity child = type.create(l);
                if (child == null || !id(child).equals(kind.id())) return rejected;
                if (kind == OrganKind.RECONSTRUCTOR) {
                    if (!dev.matriarchwill.forge.HookCheck.verified("womb")
                            || SporeCapabilityCatalog.classify(p.species()).tier()!=dev.matriarchwill.core.UnitTier.CALAMITY
                            || !ForgeRegistries.ENTITY_TYPES.containsKey(ResourceLocation.parse(p.species()))) return rejected;
                    int threshold=setting("reconstructor_biomass");
                    if (threshold<=0) return rejected;
                    child.getPersistentData().putString(HatchHooks.DIRECTED_WOMB,p.species());
                    call(child,"setLocation",BlockPos.class,center);
                    call(child,"setBiomass",int.class,threshold);
                } else if (kind == OrganKind.VERVA) {
                    if (!dev.matriarchwill.forge.HookCheck.verified("product")
                            || SporeCapabilityCatalog.classify(p.species()).tier()==dev.matriarchwill.core.UnitTier.CALAMITY
                            || !SporeCapabilityCatalog.classify(p.species()).directEligible()
                            || !ForgeRegistries.ENTITY_TYPES.containsKey(ResourceLocation.parse(p.species()))) return rejected;
                    call(child, "setStoredMob", String.class, p.species());
                    call(child, "setStoredVar", int.class, variant(p));
                } else if (p.variant() != null) call(child, "setVariant", int.class, variant(p));
                call(child, "tickEmerging");
                if (!place(l, actor, child, center)) return rejected;
                started = true;
                if (!l.addFreshEntity(child)) return rejected;
                String ref = world.knownRef(child).orElse(null);
                return receipt(p, ref == null ? null : Boolean.TRUE, ref, false, List.of());
            } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
                return started ? receipt(p, null, null, false, List.of()) : rejected;
            }
        });
    }
    private static int variant(SpawnParams p) {
        if (p.variant() == null) return 0;
        int value = Integer.parseInt(p.variant());
        if (value < 0) throw new IllegalArgumentException("variant");
        return value;
    }
    private boolean place(ServerLevel level, Entity actor, Entity child, BlockPos site) {
        child.setPos(site.getX() + .5, site.getY(), site.getZ() + .5);
        var box = child.getBoundingBox();
        for (BlockPos p : BlockPos.betweenClosed(BlockPos.containing(box.minX, box.minY, box.minZ),
                BlockPos.containing(box.maxX, box.maxY, box.maxZ))) if (denied(level, p, actor)) return false;
        return level.noCollision(child, box);
    }

    // Native dome is a radius-12 floor plus the upper shell 10.5 < r < 13.5.
    private boolean safeShell(ServerLevel l, BlockPos site, Entity actor) {
        for (BlockPos p : BlockPos.betweenClosed(site.offset(-12, 0, -12), site.offset(12, 12, 12))) {
            double d = site.distSqr(p);
            if (!(p.getY() == site.getY() && d <= 144 || d > 110.25 && d < 182.25)) continue;
            if (denied(l, p, actor) || l.getBlockEntity(p) != null || !l.getBlockState(p).canBeReplaced()) return false;
        }
        return true;
    }
    private static boolean builtShell(ServerLevel level, BlockPos site) {
        for (BlockPos p : BlockPos.betweenClosed(site.offset(-12, 0, -12), site.offset(12, 12, 12))) {
            double d = site.distSqr(p);
            boolean floor = p.getY() == site.getY() && d <= 144;
            if (!floor && !(d > 110.25 && d < 182.25)) continue;
            String expected = floor ? "spore:rooted_biomass" : "spore:membrane_block";
            if (!level.getChunkSource().hasChunk(p.getX() >> 4, p.getZ() >> 4)
                    || !expected.equals(String.valueOf(ForgeRegistries.BLOCKS.getKey(level.getBlockState(p).getBlock())))) return false;
        }
        return true;
    }
    private SpawnReceipt buildShell(ServerLevel level, Entity actor, BlockPos center, EntityType<?> type, SpawnParams p) {
        List<String> refs = new ArrayList<>();
        boolean started = false, shell = false;
        try {
            for (int i = 0; i < p.count(); i++) {
                var child = type.create(level);
                if (child == null || !OrganKind.RECONSTRUCTOR.id().equals(id(child))) break;
                double angle = 2 * Math.PI * i / p.count();
                var spot = center.offset((int)Math.round(6 * Math.cos(angle)), 1, (int)Math.round(6 * Math.sin(angle)));
                call(child, "tickEmerging");
                call(child, "setState", int.class, call(call(actor, "terrain", BlockPos.class, center), "getValue"));
                call(child, "setLocation", BlockPos.class, center);
                if (!place(level, actor, child, spot)) continue;
                started = true;
                if (!level.addFreshEntity(child)) continue;
                refs.add(world.knownRef(child).orElseThrow());
                if (!shell) {
                    if (!safeShell(level, center, actor)) throw new IllegalStateException("site changed");
                    call(actor, "generateProtectiveWomb", BlockPos.class, center);
                    if (!builtShell(level, center)) throw new IllegalStateException("incomplete shell");
                    shell = true;
                }
            }
            return receipt(p, shell, null, shell, refs);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError uncertain) {
            return receipt(p, started ? null : Boolean.FALSE, null, shell, shell ? refs : List.of());
        }
    }

    public record WeaponState(boolean armed, boolean ready, double range) {}
    private record Window(Object goal, Field counter, boolean howitzer, boolean armed, int interval, double range) {}
    private record Release(String order, int round, FireSupport.Point point) {}
    private final Map<Mob, Release> releases = new WeakHashMap<>();
    private final Map<Mob, Long> lastPulse = new WeakHashMap<>();

    private Window window(Mob actor) throws ReflectiveOperationException {
        if (!live(actor) || !(actor instanceof FireSupport.Weapon)) return null;
        boolean how = id(actor).equals("spore:howitzer");
        if (how) {
            if (!(boolean) call(actor, "hasBothArms") || (boolean) call(actor, "isInMeleeRange")) return null;
        } else {
            if (!id(actor).equals("spore:hindenburg")) return null;
            for (String name : List.of("leftcannon", "rightcannon")) {
                if (!(field(actor, name).get(actor) instanceof Entity part) || part.isRemoved()) return null;
            }
        }
        boolean armed = !how && (boolean) call(actor, "isArmed");
        String expected = ENTITIES + "Calamities." + (how ? "Howitzer$3"
                : armed ? "Hinderburg$HindenNukeGoal" : "Hinderburg$HindenBombAndRamGoal");
        for (var wrapped : actor.goalSelector.getAvailableGoals()) {
            Object goal = wrapped.getGoal();
            if (!goal.getClass().getName().equals(expected)) continue;
            if (wrapped.isRunning()) return null; // Do not share a native attack already in progress.
            Field counter = field(goal, how ? "attackTime" : armed ? "bombTimer" : "clusterCooldown");
            if (armed) return new Window(goal, counter, false, true, 40, 0.5);
            int interval = how ? field(goal, "attackInterval").getInt(goal) : (boolean) call(actor, "isAdapted") ? 20 : 40;
            double range = how ? field(goal, "attackRadius").getFloat(goal) : Math.sqrt(field(goal, "attackRadiusSqr").getFloat(goal));
            return new Window(goal, counter, how, false, interval, range);
        }
        return null;
    }
    private static boolean inRange(Mob actor, FireSupport.Point point, Window w) {
        if (w.armed) return actor.getY() > point.y() && Math.hypot(actor.getX()-point.x(), actor.getZ()-point.z()) <= w.range;
        return actor.distanceToSqr(point.x(), point.y(), point.z()) <= w.range * w.range;
    }
    public Optional<WeaponState> inspect(Mob actor, FireSupport.Point point) {
        try {
            var w = window(actor);
            if (w == null || !inRange(actor, point, w)) return Optional.empty();
            int time = w.counter.getInt(w.goal);
            return Optional.of(new WeaponState(w.armed, w.armed ? time == 40 && releases.containsKey(actor) : time == 0, w.range));
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) { return Optional.empty(); }
    }

    /** Once per authorized active tick before D's inspection. Inactive native goals do not tick themselves. */
    public void tickWeapon(Mob actor, FireSupport.Point point, BombardConfig cfg) {
        world.requireMainThread();
        try {
            if (!live(actor)) return;
            long tick = actor.level().getGameTime();
            if (Objects.equals(lastPulse.put(actor, tick), tick)) return;
            var w = window(actor);
            if (w == null || !inRange(actor, point, w) || !permissions.fire(actor, point, cfg)) {
                releases.remove(actor);
                return;
            }
            int time = w.counter.getInt(w.goal);
            if (w.armed) {
                if (!cfg.armedNukePermitted()) { releases.remove(actor); return; }
                var next = new Release(cfg.orderId(), cfg.round(), point);
                if (!next.equals(releases.put(actor, next))) time = 0;
                w.counter.setInt(w.goal, Math.min(time + 1, 40));
            } else {
                releases.remove(actor);
                if (time < 0) w.counter.setInt(w.goal, w.interval);
                else if (time > 0) w.counter.setInt(w.goal, time - 1);
            }
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) { releases.remove(actor); }
    }
    @Override public BombardReceipt fireEmptyPoint(Object level, Object shooter, BombardAim aim, BombardConfig cfg) {
        world.requireMainThread();
        String ref = world.knownRef(shooter).orElse("unavailable");
        boolean armed = false, invoked = false;
        try {
            if (!(shooter instanceof Mob actor) || !(actor instanceof FireSupport.Weapon weapon)
                    || actor.level() != level || world.entity(ref).orElse(null) != actor || aim.kind() != AimKind.XYZ)
                return new BombardReceipt(cfg.orderId(), ref, cfg.round(), false, false, PublicError.NOT_AVAILABLE);
            var point = FireSupport.point(aim, 1, 1);
            var w = window(actor);
            if (w == null || !inRange(actor, point, w) || isProtectedBlock(level, point.block(), actor)
                    || !permissions.fire(actor, point, cfg))
                return new BombardReceipt(cfg.orderId(), ref, cfg.round(), false, false, PublicError.PROTECTED_TARGET);
            int time = w.counter.getInt(w.goal);
            armed = w.armed;
            Boolean fired = false;
            if (armed && cfg.armedNukePermitted() && time == 40 && actor instanceof FireSupport.ArmedWeapon nuke
                    && new Release(cfg.orderId(), cfg.round(), point).equals(releases.remove(actor))) {
                invoked = true;
                fired = nuke.matriarchwill$release(point, cfg, true);
            } else if (!armed && time == 0) {
                double distance = Math.sqrt(actor.distanceToSqr(point.x(), point.y(), point.z()));
                int delay = w.howitzer ? (int)Math.ceil(w.interval * (1 + distance / w.range)) : w.interval;
                w.counter.setInt(w.goal, delay);
                invoked = true;
                // Empty coordinates have no native living-target burnable score. Airship passes 1.
                fired = weapon.matriarchwill$fire(point, w.howitzer ? 0f : 1f);
            }
            return new BombardReceipt(cfg.orderId(), ref, cfg.round(), fired, armed,
                    fired == null ? PublicError.PENDING_REVIEW : fired ? null : PublicError.NOT_AVAILABLE);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
            return new BombardReceipt(cfg.orderId(), ref, cfg.round(), invoked ? null : Boolean.FALSE, armed,
                    invoked ? PublicError.PENDING_REVIEW : PublicError.NOT_AVAILABLE);
        }
    }

    public void bindMutation(Entity human, EvolutionLab lab, String source, String node, LongSupplier clock) {
        world.requireMainThread();
        if (human instanceof MutationDraw.Host host) {
            var slot = host.mwG2Slot();
            if (lab == null || !live(human) || world.entity(source).orElse(null) != human) slot.cancel();
            else slot.bind(lab, source, node, clock);
        }
    }

    // Install per reign on its server thread. Do not retain unloaded entities in a global table.
    private static final ThreadLocal<Migration> MIGRATION = new ThreadLocal<>();
    private static final class Migration {
        final WorldBridgePort world;
        final EvolutionService service;
        final Consumer<String> retireOrders;
        final LongSupplier clock;
        final Set<Entity> consumed = Collections.newSetFromMap(new WeakHashMap<>());
        Entity pending;
        Migration(WorldBridgePort world, EvolutionService service, LongSupplier clock, Consumer<String> retireOrders) {
            this.retireOrders = Objects.requireNonNull(retireOrders);
            this.world = world;
            this.service = service;
            this.clock = clock;
        }
    }
    /** Retire just this member from ongoing orders before D resolves its old ref to the heir. */
    public void installMigration(EvolutionService service, LongSupplier clock, Consumer<String> retireOrders) {
        world.requireMainThread();
        if (service == null) MIGRATION.remove();
        else MIGRATION.set(new Migration(world, service, clock, retireOrders));
    }

    private static boolean evolveCaller(String mapped, String srg) {
        return StackWalker.getInstance().walk(frames -> {
            var it = frames.limit(8).iterator();
            while (it.hasNext()) {
                var frame = it.next();
                if (!mapped.equals(frame.getMethodName()) && !srg.equals(frame.getMethodName())) continue;
                if (!it.hasNext()) return false;
                var caller = it.next();
                return caller.getClassName().equals(ENTITIES + "EvolvingInfected")
                        && caller.getMethodName().equals("Evolve")
                        && caller.getDescriptor().equals("(Lcom/Harbinger/Spore/Sentities/BaseEntities/Infected;Ljava/util/List;"
                        + "Lcom/Harbinger/Spore/Sentities/Variants/ScamperVariants;)V");
            }
            return false;
        });
    }
    public static void evolveAdded(Entity child, boolean added) {
        Migration m = MIGRATION.get();
        if (m == null || !(child instanceof LivingEntity) || !child.getClass().getName().startsWith(ENTITIES)) return;
        if (evolveCaller("addFreshEntity", "m_7967_")) m.pending = added ? child : null;
    }
    public static void evolveDiscard(Object source) {
        Migration m = MIGRATION.get();
        if (m == null || m.pending == null) return;
        var child = m.pending;
        m.pending = null;
        if (evolveCaller("discard", "m_146870_")) successor(source, child);
    }
    public static void successor(Object owner, Entity child) {
        Migration m = MIGRATION.get();
        if (m == null) return;
        try {
            Entity old = owner instanceof Entity entity ? entity : (Entity) field(owner, "worker").get(owner);
            if (child == null) child = (Entity) field(owner, "mergeTarget").get(owner);
            if (child == null || child == old || child.level() != old.level() || !live(child) || m.consumed.contains(old)
                    || !SporeCapabilityCatalog.classify(id(child)).directEligible()) return;
            // Claim the first actual addition even if reference publication has failed.
            m.consumed.add(old);
            String from = m.world.knownRef(old).orElse(null);
            String to = m.world.knownRef(child).orElse(null);
            if (from == null || to == null || from.equals(to) || m.world.entity(to).orElse(null) != child) return;
            m.retireOrders.accept(from);
            m.service.recordSuccessor(from, to, m.clock.getAsLong());
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            // A missing reference cannot turn a successful native addition into a failed one.
        }
    }
}
