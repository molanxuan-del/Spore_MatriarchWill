package dev.matriarchwill.natural;

import dev.matriarchwill.api.EconomyService.IncomeSource;
import dev.matriarchwill.mind.MindNetworkManager;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import java.util.*;
import java.util.function.*;
import static dev.matriarchwill.core.Protocol.*;
import static dev.matriarchwill.config.GovernanceSnapshot.toFixed;

/** Spore's stores use whole ints. Persist the fractional carry with each incarnation. */
public final class NativeAccounts implements MindNetworkManager.Accounts, ProtoIncome.Access {
    private final Function<String,Entity> resolve;
    private final Function<Entity,String> authorized;
    private final LongSupplier tick;
    private final Map<String,Long> fractional = new HashMap<>();
    private final Set<String> frozen = new HashSet<>();
    public record ConstructorReceipt(String route,String source,String carrier,long tick,Long beforeB,Long afterB,
                                     Long debitedB,String status) {}
    public record Audit(Set<String> frozen,List<ConstructorReceipt> constructors) {
        public Audit { frozen=Set.copyOf(frozen); constructors=List.copyOf(constructors); }
    }
    private final Map<String,ConstructorReceipt> constructors=new LinkedHashMap<>();
    public Audit audit() { return new Audit(frozen,List.copyOf(constructors.values())); }
    @Override public boolean frozen(String ref) { return frozen.contains(ref); }
    @Override public com.google.gson.JsonObject auditState() {
        return new com.google.gson.Gson().toJsonTree(audit()).getAsJsonObject();
    }
    @Override public void restoreAudit(com.google.gson.JsonObject state) {
        if (state.size()==0) return;
        var saved=new com.google.gson.Gson().fromJson(state,Audit.class);
        saved.frozen.forEach(ref->frozen.add(id(ref)));
        saved.constructors.forEach(row->constructors.putIfAbsent(row.carrier,row));
    }
    public ConstructorReceipt constructor(Object parent,String source,String carrier,int fee,boolean added) {
        require(source!=null && carrier!=null && fee>=0);
        var prior=constructors.get(carrier);
        if (prior!=null) return prior;
        return settleConstructor(source,carrier,fee,added,read(parent,IncomeSource.MIND),this);
    }
    ConstructorReceipt settleConstructor(String source,String carrier,int fee,boolean added,
                                          ProtoIncome.Observation sample,MindNetworkManager.Accounts store) {
        require(source!=null && carrier!=null && fee>=0);
        var existing=constructors.get(carrier);
        if (existing!=null) return existing;
        Long before=sample==null?null:balance(sample.ref(),sample.points());
        Long after=before,paid=0L;
        String status;
        if (!added) status="not_added";
        else if (frozen.contains(source)) status="frozen";
        else if (sample==null || !source.equals(sample.ref()) || sample.dormant()) status="not_available";
        else if (sample.points()<fee) status="insufficient";
        else {
            long requested=toFixed(fee);
            try {
                if (fee==0 || store.commit(Map.of(source,before),Map.of(source,before-requested))) {
                    after=before-requested;
                    paid=requested;
                    status="paid";
                } else status="not_debited";
            } catch (RuntimeException | LinkageError uncertain) {
                frozen.add(source);
                after=null;
                paid=null;
                status="pending_review";
            }
        }
        var row=new ConstructorReceipt("proto_constructor",source,carrier,tick.getAsLong(),before,after,paid,status);
        constructors.put(carrier,row);
        return row;
    }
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
            int actual=points(e);
            if (actual!=expected && actual!=expected-1) frozen.add(sample.ref());
            return actual==expected-1;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) { frozen.add(sample.ref()); return false; }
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
        } catch (ReflectiveOperationException | RuntimeException | LinkageError failed) {
            for (var ref : touched) {
                Entity e = entities.get(ref);
                try {
                    int original = (int)(before.get(ref)/FIXED_SCALE);
                    change(e,original-points(e),IncomeSource.MIND);
                    if (points(e)!=original) frozen.add(ref);
                } catch (ReflectiveOperationException | RuntimeException | LinkageError uncertain) { frozen.add(ref); }
            }
            if (!Collections.disjoint(frozen,touched)) throw new ProtocolException(PublicError.PENDING_REVIEW);
            return false;
        }
    }
}
