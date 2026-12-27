package dev.matriarchwill.hatch;

import dev.matriarchwill.config.GovernanceSnapshot;
import dev.matriarchwill.hatch.HatchOrders.ShellBatch;
import dev.matriarchwill.hatch.HatchOrders.ShellReceipt;
import dev.matriarchwill.core.OrganKind;
import dev.matriarchwill.economy.QueenLedger;
import dev.matriarchwill.natural.NativeAccounts;
import java.util.LinkedHashMap;
import java.util.function.BooleanSupplier;
import dev.matriarchwill.registry.GovernanceProvider;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import java.util.List;
import java.util.function.Supplier;
import dev.matriarchwill.core.UnitTier;
import dev.matriarchwill.spore.SporeCapabilityCatalog;
import static dev.matriarchwill.config.GovernanceSnapshot.toFixed;

/** Optional Forge boundary. No installed owner means all native calls pass through. */
public final class HatchHooks {
    public enum Route { VERVA, ORGAN, WOMB, CRADLE, HELPERS, CONSTRUCTOR, QUEEN, BLOB, PRODUCT, WORKER }
    public interface Port {
        boolean managedQueen(Entity queen);
        default boolean ownedCradle(Entity cradle) { return false; }
        /** Includes territory, protected blocks and loaded chunks. Missing permission is a veto. */
        default boolean shellAllowed(Entity queen,Level level,BlockPos pos) { return false; }
        void shellReceipt(Entity queen,ShellReceipt receipt);
        void salvaged(String unit);
        /** Verify the final site, blast footprint and authority using the same policy as controlled placement. */
        default boolean prepareSinker(Entity queen,Level level,Entity mine,String order) { return false; }
        default boolean confirmSinker(Entity mine,String order,boolean paid) { return false; }
        boolean detonationAllowed(Entity mine);
        String ref(Entity entity);
        String species(Entity entity);
        void audit(Entity source, Entity child, Route route, boolean added, int localCost);
        boolean heatFits(float delta);
        boolean heat(float delta);
        void nativeHeatUnresolved();
        long tick();
    }
    private static volatile HatchHooks active,observer;
    private static final ThreadLocal<Object> controlled = new ThreadLocal<>();
    private final Port port;
    private final QueenLedger ledger;
    private final GovernanceProvider config;
    private final DeploymentQuoter.Catalog catalog;
    private final NativeAccounts accounts;
    private final ProductionManager production;

    public HatchHooks(Port port, QueenLedger ledger, GovernanceProvider config, DeploymentQuoter.Catalog catalog,
                      NativeAccounts accounts, ProductionManager production) {
        this.port=port; this.ledger=ledger; this.config=config; this.catalog=catalog;
        this.accounts=accounts; this.production=production;
    }
    public static void install(HatchHooks value) { active=value; observer=value; }
    /** Install for the current paused assembly only. Clear with install(null) on teardown. */
    public static void observe(HatchHooks value) {
        if (value!=null) value.production.pause();
        active=null;
        observer=value;
    }
    /** Use only around an adapter dispatch whose order already owns a paid reservation. */
    public static <T> T controlled(Object queen, Supplier<T> dispatch) {
        Object old = controlled.get();
        controlled.set(queen);
        try { return dispatch.get(); }
        finally { if (old == null) controlled.remove(); else controlled.set(old); }
    }
    private static HatchHooks owner(Object source) {
        var hooks = active;
        return hooks != null && controlled.get()!=source && source instanceof Entity e && !e.level().isClientSide
                && hooks.port.managedQueen(e) ? hooks : null;
    }
    public static boolean managed(Object source) { return owner(source) != null; }
    public static final String SHELL_CONFIRMED="matriarchwill:confirmed_shell";
    public static final String DIRECTED_WOMB = "matriarchwill:directed_calamity";
    /** The native Womb still performs its terrain, emergence, early-rupture and spawn lifecycle. */
    public static List<String> wombPool(Object source, List<String> original) {
        if (!(source instanceof Entity e) || e.level().isClientSide) return original;
        String target=e.getPersistentData().getString(DIRECTED_WOMB);
        if (target.isEmpty()) return original;
        return SporeCapabilityCatalog.classify(target).tier()==UnitTier.CALAMITY ? List.of(target) : List.of();
    }
    private static long energy(Route route, String species, GovernanceSnapshot g) {
        if (OrganKind.SINKER.id().equals(species)) return toFixed(g.costOrganSinkerE());
        if (route==Route.WOMB) return toFixed(g.wombUnitE());
        if (route==Route.CRADLE || route==Route.ORGAN && OrganKind.CRADLE.id().equals(species))
            return toFixed(g.costOrganCradleE());
        return 0;
    }
    public static boolean can(Object source, Route route, String species) {
        var hooks = owner(source);
        if (hooks == null) return true;
        var g = hooks.config.current();
        if (route == null) return hooks.ledger.availableB() > 0;
        if (route == Route.WOMB && species == null)
            return hooks.ledger.availableB() >= toFixed((double)g.shellBaseB()+g.wombUnitB())
                    && hooks.ledger.availableE() >= toFixed((double)g.shellBaseE()+g.wombUnitE());
        try {
            return hooks.ledger.availableB() >= toFixed(hooks.price(route,species,g))
                    && hooks.ledger.availableE() >= energy(route,species,g);
        } catch (IllegalArgumentException unsupported) { return false; }
    }
    private int price(Route route, String species, GovernanceSnapshot g) {
        if (route == Route.VERVA) {
            var tier = catalog.tier(species);
            if (tier==UnitTier.CALAMITY) throw new IllegalArgumentException("Verwa cannot carry calamities");
            return DeploymentQuoter.unitPrice(tier,g);
        }
        OrganKind kind = OrganKind.fromId(species);
        if ((route == Route.WOMB) != (kind == OrganKind.RECONSTRUCTOR)) throw new IllegalArgumentException();
        return DeploymentQuoter.organPrice(kind,g);
    }
    private record Funding(boolean added,boolean confirmed) {}
    private Funding funded(long biomass, long energy, GovernanceSnapshot g, java.util.function.BooleanSupplier action) {
        float delta = dev.matriarchwill.fire.QueenHeat.ordinary(g,energy);
        if (delta>0 && !port.heatFits(delta)) return new Funding(false,false);
        boolean[] posted={false};
        boolean added=ledger.nativeAction(biomass,energy,() -> {
            if (!action.getAsBoolean()) return false;
            posted[0]=delta==0 || port.heat(delta);
            if (!posted[0]) port.nativeHeatUnresolved();
            return true;
        });
        return new Funding(added,added && posted[0]);
    }
    private record BlockWrite(Level level,BlockState state,int flags) {}
    private final LinkedHashMap<BlockPos,BlockWrite> blocks=new LinkedHashMap<>();
    private ShellBatch batch;
    public static void beginShell(Object source) {
        var hooks=owner(source);
        if (hooks==null) return;
        hooks.blocks.clear();
        hooks.batch=new ShellBatch(hooks.config.current());
    }
    public static void endShell(Object source) {
        var hooks=active;
        if (hooks==null || hooks.batch==null || !(source instanceof Entity queen) || !hooks.port.managedQueen(queen)) return;
        var receipt=hooks.batch.receipt(hooks.blocks.size());
        hooks.batch=null;
        hooks.blocks.clear();
        hooks.production.deliveries().shell(receipt);
        try { hooks.port.shellReceipt(queen,receipt); }
        catch (RuntimeException | LinkageError unavailable) { /* The local receipt is already persisted with production. */ }
    }
    /** Collect the native dome and floor first. Only the first funded Womb may flush them. */
    public static boolean shell(Object source, Level level, BlockPos pos, BlockState state, int flags) {
        var hooks = owner(source);
        if (hooks == null) return level.setBlock(pos,state,flags);
        if (hooks.batch==null || hooks.batch.stopped || hooks.blocks.size()>=10000) return false;
        hooks.blocks.put(pos.immutable(),new BlockWrite(level,state,flags));
        return true;
    }
    private boolean womb(Entity source,Level level,Entity child) {
        ShellBatch order=batch;
        if (order==null || order.stopped || blocks.isEmpty()) return false;
        if (!order.affordable(ledger,port::heatFits)) { order.status="budget_or_heat"; return false; }
        var writes=new java.util.ArrayList<BooleanSupplier>();
        if (order.wombs==0) blocks.forEach((pos,write)->writes.add(()->level.setBlock(pos,write.state,write.flags)
                && level.getBlockState(pos).equals(write.state)));
        return funded(order.costB(),order.costE(),order.g,()->order.place(blocks.size(),
                ()->blocks.entrySet().stream().allMatch(e->e.getValue().level==level
                        && level.getChunkSource().hasChunk(e.getKey().getX()>>4,e.getKey().getZ()>>4) && port.shellAllowed(source,level,e.getKey())
                        && level.getBlockEntity(e.getKey())==null && level.getBlockState(e.getKey()).canBeReplaced()),
                writes,()->level.addFreshEntity(child))).added();
    }
    public static boolean carrier(Object source, Level level, Entity child, String species, Route route) {
        HatchHooks hooks = owner(source);
        if (hooks == null) return level.addFreshEntity(child);
        var g = hooks.config.current();
        int price;
        String actual = hooks.port.species(child);
        try {
            if (route == Route.VERVA && !OrganKind.VERVA.id().equals(actual)) return false;
            price = hooks.price(route,route == Route.VERVA ? species : actual,g);
        } catch (IllegalArgumentException unsupported) { return false; }
        if (route == Route.VERVA && price <= 0) return false;
        boolean mine=OrganKind.SINKER.id().equals(actual);
        String mineOrder=mine ? "native-"+child.getUUID() : null;
        if (mine) {
            try {
                if (route!=Route.ORGAN || child.level()!=level
                        || !hooks.port.prepareSinker((Entity)source,level,child,mineOrder)
                        || !child.getPersistentData().getBoolean(MINE_PENDING)
                        || child.getPersistentData().getString(MINE_OWNER).isBlank()
                        || !mineOrder.equals(child.getPersistentData().getString(MINE_ORDER))) return false;
            } catch (RuntimeException | LinkageError denied) { return false; }
        }
        var payment = route==Route.WOMB ? new Funding(hooks.womb((Entity)source,level,child),false)
                : hooks.funded(toFixed(price),energy(route,actual,g),g,
                () -> level.addFreshEntity(child));
        boolean added=payment.added();
        try {
            String ref=null;
            if (added && (route == Route.WOMB || route == Route.VERVA)) {
                ref = hooks.port.ref(child);
                if (ref != null) hooks.production.deliveries().register(ref,ref);
            } else if (added && OrganKind.recyclable(actual)) {
                ref=hooks.port.ref(child);
                if (ref!=null) hooks.ledger.recycling().produced(ref,toFixed(price));
            }
            hooks.port.audit((Entity)source,child,route,added,0);
            if (mine && payment.confirmed() && ref!=null && hooks==active) hooks.port.confirmSinker(child,mineOrder,true);
        } catch (RuntimeException | LinkageError unavailable) {
            // The native result is authoritative. An audit failure must not repeat it.
        }
        return added;
    }
    public static void recordCarrierFailed(String carrierRef,String reason) {
        if (observer!=null) observer.production.recordCarrierFailed(carrierRef,reason);
    }
    public static void recordCarrierLost(String carrierRef,boolean killed) {
        if (observer!=null) observer.production.recordCarrierLost(carrierRef,killed);
    }
    public static void recordCarrierOffline(String carrierRef) {
        if (observer!=null) observer.production.recordCarrierOffline(carrierRef);
    }
    public static void recordNaturalLost(String blobRef,boolean killed) {
        if (observer!=null) observer.production.deliveries().naturalLost(blobRef,killed,observer.port.tick());
    }
    /** Only an actual native consume call may retire a live soldier without combat evidence. */
    public static void salvage(Object owner,Entity unit) {
        if (owner instanceof Entity consumer && consumer.level()==unit.level()) salvage(unit);
        else unit.discard();
    }
    /** The tentacle is not an Entity. Its single consume site supplies the actual infected passenger. */
    public static void salvage(Entity unit) {
        var hooks=observer;
        String ref=null;
        if (hooks!=null && !unit.level().isClientSide && unit.isAlive() && !unit.isRemoved()) try {
            ref=hooks.port.ref(unit);
        } catch (RuntimeException | LinkageError unavailable) { /* Preserve native removal. */ }
        unit.discard();
        if (ref!=null && unit.isRemoved() && unit.getRemovalReason()==Entity.RemovalReason.DISCARDED)
            hooks.port.salvaged(ref);
    }
    public static final String MINE_OWNER="matriarchwill:sinker_reign";
    public static final String MINE_PENDING="matriarchwill:sinker_pending";
    private static final String MINE_ORDER="matriarchwill:sinker_order";
    private static final String MINE_ACTIVE="matriarchwill:sinker_active";
    public static boolean mayDetonate(Object source) {
        if (!(source instanceof Entity mine)) return true;
        var data=mine.getPersistentData();
        if (!data.contains(MINE_OWNER) && !data.contains(MINE_PENDING)
                && !data.contains(MINE_ORDER) && !data.contains(MINE_ACTIVE)) return true;
        if (!data.contains(MINE_PENDING,net.minecraft.nbt.Tag.TAG_BYTE)
                || data.getBoolean(MINE_PENDING) || !data.getBoolean(MINE_ACTIVE)
                || data.getString(MINE_ORDER).isBlank() || data.getString(MINE_OWNER).isBlank()) return false;
        var hooks=active;
        try { return hooks!=null && !mine.level().isClientSide && hooks.port.detonationAllowed(mine); }
        catch (RuntimeException | LinkageError denied) { return false; }
    }
    public static boolean naturalChild(Object source,Level level,Entity child) {
        var hooks=observer;
        if (hooks==null || level.isClientSide || !(source instanceof Entity blob)) return level.addFreshEntity(child);
        String ref=hooks.port.ref(blob);
        var orders=hooks.production.deliveries();
        if (orders.natural(ref).isEmpty()) ref=blob.getUUID().toString();
        if (orders.natural(ref).isEmpty()) return level.addFreshEntity(child);
        String worker=null,species=null;
        Boolean added=null;
        try {
            added=level.addFreshEntity(child);
            if (added) {
                species=hooks.port.species(child);
                worker=hooks.port.ref(child);
            }
        } catch (RuntimeException | LinkageError unavailable) {
            if (added==null) throw unavailable;
        } finally {
            if (added==null || added && species==null) orders.naturalReview(ref,hooks.port.tick());
            else orders.naturalResult(ref,added && worker==null ? child.getUUID().toString() : worker,
                    species,added,hooks.port.tick());
        }
        if (Boolean.TRUE.equals(added) && worker!=null && hooks==observer) {
            try { hooks.port.audit(blob,child,Route.WORKER,true,0); }
            catch (RuntimeException | LinkageError unavailable) { /* The addition is already final. */ }
        }
        return added;
    }
    public static final String CUSTOM_PRODUCT="matriarchwill:custom_product";
    public static boolean product(Object source, Level level, Entity child) {
        if (!(source instanceof Entity parent) || level.isClientSide) return level.addFreshEntity(child);
        var hooks=observer;
        boolean custom=parent.getPersistentData().getBoolean(CUSTOM_PRODUCT);
        if (hooks==null) return !custom && level.addFreshEntity(child);
        String carrier=hooks.port.ref(parent);
        String species=hooks.port.species(child), uuid=child.getUUID().toString();
        if (carrier==null ? custom : !hooks.production.beforeProduct(carrier,species,custom)) return false;
        Boolean added=null;
        try {
            added=level.addFreshEntity(child);
            if (carrier!=null) {
                if (added) hooks.production.recordProduct(carrier,uuid,hooks.port.ref(child),species,hooks.port.tick());
                else hooks.production.recordCarrierFailed(carrier,"addition_cancelled");
            }
            if (hooks==observer) hooks.port.audit(parent,child,Route.PRODUCT,added,0);
        } catch (RuntimeException | LinkageError unavailable) {
            if (carrier!=null && !Boolean.FALSE.equals(added)) hooks.production.recordCarrierReview(carrier,uuid,species);
            if (added==null) throw unavailable;
        }
        return added;
    }
    /** Proto, Cradle and mature products always make the original call exactly once. */
    public static boolean nativeAdd(Object source, Level level, Entity child, Route route) {
        if (route==Route.PRODUCT) return product(source,level,child);
        boolean added = level.addFreshEntity(child);
        var hooks = active;
        if (hooks == null || level.isClientSide) return added;
        try {
            int charge = 0;
            Entity parent = (Entity)source;
            String carrier=hooks.port.ref(parent), product=added?hooks.port.ref(child):null;
            if (route==Route.CONSTRUCTOR && carrier!=null) {
                var row=hooks.accounts.constructor(parent,carrier,product==null?child.getUUID().toString():product,
                        hooks.config.current().chargeProtoConstructorBiomass(),added);
                if (row.debitedB()!=null) charge=(int)(row.debitedB()/dev.matriarchwill.core.Protocol.FIXED_SCALE);
            }
            if (route==Route.BLOB && carrier!=null && hooks.port.ownedCradle(parent))
                hooks.production.deliveries().naturalBlob(carrier,product==null?child.getUUID().toString():product,added,hooks.port.tick());
            hooks.port.audit(parent,child,route,added,charge);
        } catch (RuntimeException | LinkageError unavailable) {
            // Never retry the native insertion or let optional auditing break self-defense.
        }
        return added;
    }
}
