package dev.matriarchwill.natural;

import dev.matriarchwill.api.EconomyService.IncomeSource;
import dev.matriarchwill.mind.MindNetworkManager;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import java.util.*;
import java.util.function.*;
import static dev.matriarchwill.core.Protocol.*;

/** Spore's stores use whole ints. Persist the fractional carry with each incarnation. */
public final class NativeAccounts implements MindNetworkManager.Accounts, ProtoIncome.Access {
    private final Function<String,Entity> resolve;
    private final Function<Entity,String> authorized;
    private final LongSupplier tick;
    private final Map<String,Long> fractional = new HashMap<>();
    private final Set<String> frozen = new HashSet<>();
    public NativeAccounts(Function<String,Entity> resolve, Function<Entity,String> authorized, LongSupplier tick) {
        this.resolve=resolve; this.authorized=authorized; this.tick=tick;
    }
    public Map<String,Long> carry() { return Map.copyOf(fractional); }
    /** Never carry fractional deposits from a confirmed-dead incarnation. */
    public void lost(String ref) { fractional.remove(ref); frozen.add(ref); }
    public void restore(Map<String,Long> saved) {
        require(fractional.isEmpty());
        saved.forEach((ref,b) -> { id(ref); require(b>=0 && b<FIXED_SCALE); });
        fractional.putAll(saved);
    }
    private static int points(Entity e) throws ReflectiveOperationException {
        return (int)e.getClass().getMethod("getBiomass").invoke(e);
    }
    private static boolean awake(Entity e) throws ReflectiveOperationException {
        return !(boolean)e.getClass().getMethod("getDormant").invoke(e);
    }
    private static void change(Entity e, int delta, IncomeSource kind) throws ReflectiveOperationException {
        if (delta == 0) return;
        String method = delta > 0 ? "addBiomass" : kind == IncomeSource.MIND ? "eatBiomass" : "removeBiomass";
        e.getClass().getMethod(method,int.class).invoke(e,Math.abs(delta));
    }
    private static boolean server(Entity e) {
        return e != null && e.level() instanceof ServerLevel level && level.getServer().isSameThread() && e.isAlive();
    }
    @Override public ProtoIncome.Observation read(Object source, IncomeSource kind) {
        if (!(source instanceof Entity e) || !server(e)) return null;
        String ref = authorized.apply(e);
        if (ref == null || frozen.contains(ref)) return null;
        try {
            return new ProtoIncome.Observation(ref,tick.getAsLong(),points(e),kind == IncomeSource.MIND && !awake(e));
        } catch (ReflectiveOperationException unavailable) { return null; }
    }
    @Override public boolean takePoint(Object source, IncomeSource kind, int expected) {
        var sample = read(source,kind);
        if (sample == null || sample.dormant() || expected <= 0 || sample.points()!=expected) return false;
        Entity e = (Entity)source;
        try {
            change(e,-1,kind);
            return points(e)==expected-1;
        } catch (ReflectiveOperationException failure) { frozen.add(sample.ref()); return false; }
    }
    public long balance(String ref, int points) {
        require(points >= 0);
        return points*FIXED_SCALE+fractional.getOrDefault(ref,0L);
    }
    @Override public boolean commit(Map<String,Long> before, Map<String,Long> after) {
        if (!before.keySet().equals(after.keySet())) return false;
        Map<String,Entity> entities = new LinkedHashMap<>();
        for (var ref : after.keySet()) {
            Entity e = resolve.apply(ref);
            var obs = read(e,IncomeSource.MIND);
            if (obs == null || !ref.equals(obs.ref()) || obs.dormant() || obs.points()<0
                    || balance(ref,obs.points())!=before.get(ref) || after.get(ref)<0
                    || after.get(ref)/FIXED_SCALE > Integer.MAX_VALUE) return false;
            entities.put(ref,e);
        }
        List<String> touched = new ArrayList<>();
        try {
            for (var ref : entities.keySet()) {
                Entity e = entities.get(ref);
                int target = (int)(after.get(ref)/FIXED_SCALE);
                touched.add(ref);
                change(e,target-(int)(before.get(ref)/FIXED_SCALE),IncomeSource.MIND);
                if (points(e)!=target) throw new IllegalStateException();
            }
            after.forEach((ref,b) -> fractional.put(ref,b%FIXED_SCALE));
            return true;
        } catch (ReflectiveOperationException | RuntimeException failed) {
            for (var ref : touched) {
                Entity e = entities.get(ref);
                try {
                    int original = (int)(before.get(ref)/FIXED_SCALE);
                    change(e,original-points(e),IncomeSource.MIND);
                    if (points(e)!=original) frozen.add(ref);
                } catch (ReflectiveOperationException | RuntimeException uncertain) { frozen.add(ref); }
            }
            if (!Collections.disjoint(frozen,touched)) throw new ProtocolException(PublicError.PENDING_REVIEW);
            return false;
        }
    }
}
