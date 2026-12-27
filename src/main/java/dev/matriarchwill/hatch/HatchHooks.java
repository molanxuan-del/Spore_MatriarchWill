package dev.matriarchwill.hatch;

import dev.matriarchwill.config.GovernanceSnapshot;
import dev.matriarchwill.core.OrganKind;
import dev.matriarchwill.economy.QueenLedger;
import dev.matriarchwill.natural.NativeAccounts;
import dev.matriarchwill.api.EconomyService.IncomeSource;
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
    public enum Route { VERVA, ORGAN, WOMB, CRADLE, HELPERS, CONSTRUCTOR, QUEEN, BLOB, PRODUCT }
    public interface Port {
        boolean managedQueen(Entity queen);
        String ref(Entity entity);
        String species(Entity entity);
        void audit(Entity source, Entity child, Route route, boolean added, int localCost);
        boolean heatFits(float delta);
        boolean heat(float delta);
        void nativeHeatUnresolved();
        long tick();
    }
    private static volatile HatchHooks active;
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
    public static void install(HatchHooks value) { active=value; }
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
    public static final String DIRECTED_WOMB = "matriarchwill:directed_calamity";
    /** The native Womb still performs its terrain, emergence, early-rupture and spawn lifecycle. */
    public static List<String> wombPool(Object source, List<String> original) {
        if (!(source instanceof Entity e) || e.level().isClientSide) return original;
        String target=e.getPersistentData().getString(DIRECTED_WOMB);
        if (target.isEmpty()) return original;
        return SporeCapabilityCatalog.classify(target).tier()==UnitTier.CALAMITY ? List.of(target) : List.of();
    }
    private static long energy(Route route, String species, GovernanceSnapshot g) {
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
            if (tier == dev.matriarchwill.core.UnitTier.CALAMITY) {
                int amount = catalog.calamityPrice(species,g);
                if (amount < g.costUnitCalamityMin() || amount > g.costUnitCalamityMax()) throw new IllegalArgumentException();
                return amount;
            }
            return DeploymentQuoter.unitPrice(tier,g);
        }
        OrganKind kind = OrganKind.fromId(species);
        if ((route == Route.WOMB) != (kind == OrganKind.RECONSTRUCTOR)) throw new IllegalArgumentException();
        return DeploymentQuoter.organPrice(kind,g);
    }
    private boolean funded(long biomass, long energy, GovernanceSnapshot g, java.util.function.BooleanSupplier action) {
        float delta = dev.matriarchwill.fire.QueenHeat.ordinary(g,energy);
        if (delta>0 && !port.heatFits(delta)) return false;
        return ledger.nativeAction(biomass,energy,() -> {
            if (!action.getAsBoolean()) return false;
            if (delta>0 && !port.heat(delta)) port.nativeHeatUnresolved();
            return true;
        });
    }
    public static boolean shell(Object source, Level level, BlockPos pos, BlockState state, int flags) {
        var hooks = owner(source);
        if (hooks == null) return level.setBlock(pos,state,flags);
        var g = hooks.config.current();
        return hooks.funded(toFixed(g.shellBaseB()),toFixed(g.shellBaseE()),g,() -> level.setBlock(pos,state,flags));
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
        boolean added = hooks.funded(toFixed(price),energy(route,actual,g),g,
                () -> level.addFreshEntity(child));
        try {
            if (added && (route == Route.WOMB || route == Route.VERVA)) {
                String ref = hooks.port.ref(child);
                if (ref != null) hooks.production.deliveries().register(ref,ref);
            } else if (added && OrganKind.recyclable(actual)) {
                String ref=hooks.port.ref(child);
                if (ref!=null) hooks.ledger.recycling().produced(ref,toFixed(price));
            }
            hooks.port.audit((Entity)source,child,route,added,0);
        } catch (RuntimeException | LinkageError unavailable) {
            // The native result is authoritative. An audit failure must not repeat it.
        }
        return added;
    }
    public static boolean product(Object source, Level level, Entity child) {
        return nativeAdd(source,level,child,Route.PRODUCT);
    }
    /** Proto, Cradle and mature products always make the original call exactly once. */
    public static boolean nativeAdd(Object source, Level level, Entity child, Route route) {
        boolean added = level.addFreshEntity(child);
        var hooks = active;
        if (hooks == null || level.isClientSide) return added;
        try {
            int charge = 0;
            Entity parent = (Entity)source;
            if (route == Route.CONSTRUCTOR && added) {
                int fee = hooks.config.current().chargeProtoConstructorBiomass();
                var sample = hooks.accounts.read(parent,IncomeSource.MIND);
                if (fee > 0 && sample != null && !sample.dormant() && sample.points()>=fee) {
                    String ref = sample.ref();
                    long old = hooks.accounts.balance(ref,sample.points());
                    if (hooks.accounts.commit(java.util.Map.of(ref,old),java.util.Map.of(ref,old-toFixed(fee)))) charge=fee;
                }
            }
            hooks.port.audit(parent,child,route,added,charge);
            if (route == Route.PRODUCT && added) {
                String carrier = hooks.port.ref(parent), product = hooks.port.ref(child);
                if (carrier!=null && product!=null)
                    hooks.production.recordProduct(carrier,product,hooks.port.species(child),hooks.port.tick());
            }
        } catch (RuntimeException | LinkageError unavailable) {
            // Never retry the native insertion or let optional auditing break self-defense.
        }
        return added;
    }
}
